package com.abluepoint.summer.sample.authorization.application.data;

import com.abluepoint.summer.sample.persistence.TenantDirectory;
import com.abluepoint.summer.plugin.api.PluginDataResource;
import com.abluepoint.summer.plugin.api.PluginInvocation;

import com.abluepoint.summer.sample.authorization.application.permission.ManagedPermissionAccess;
import com.abluepoint.summer.sample.authorization.application.permission.ManagedConsumerAccess;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.util.*;
import java.util.function.Function;
import org.springframework.data.jpa.domain.Specification;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

/** An immutable range is consumed within the same fresh read as its authority revision. */
@Service
@org.springframework.modulith.NamedInterface("management")
public class DataReadService {
  private final JpaQueries db;
  private final ManagedPermissionAccess access;
  private final DataResourceRegistry registry;
  private final TransactionTemplate fresh;

  public DataReadService(
      JpaQueries db,
      ManagedPermissionAccess access,
      DataResourceRegistry registry,
      PlatformTransactionManager tm) {
    this.db = db;
    this.access = access;
    this.registry = registry;
    fresh = new TransactionTemplate(tm);
    fresh.setReadOnly(true);
    fresh.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    fresh.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
  }

  public record Scope(
      Domain domain,
      DataResourceRegistry.Resource resource,
      long revision,
      boolean all,
      boolean self,
      String subject,
      Set<String> departmentIds) {
    public Scope {
      departmentIds = Collections.unmodifiableSet(new TreeSet<>(departmentIds));
    }

    public Scope(
        Domain d,
        DataResourceRegistry.Resource r,
        long revision,
        boolean all,
        boolean self,
        String subject) {
      this(d, r, revision, all, self, subject, Set.of());
    }

    public String predicate() {
      return "domain_key=:scopeDomain and "
          + resource.tenantColumn()
          + "=:scopeTenant and "
          + resource.upperBoundColumn()
          + "=true and "
          + (all
              ? "1=1"
              : "("
                  + (self ? resource.selfColumn() + "=:scopeSubject" : "1=0")
                  + (departmentIds.isEmpty()
                      ? ""
                      : " or " + resource.departmentColumn() + " in (:scopeDepartments)")
                  + ")");
    }

    public Map<String, Object> bindings() {
      var b = new HashMap<String, Object>();
      b.put("scopeTenant", domain.id());
      b.put("scopeDomain", domain.key());
      if (self && !all) b.put("scopeSubject", subject);
      if (!all && !departmentIds.isEmpty()) b.put("scopeDepartments", List.copyOf(departmentIds));
      return b;
    }

    public <T> Specification<T> specification() {
      return (root, q, cb) ->
          cb.and(
              cb.equal(root.get("domainKey"), domain.key()),
              cb.equal(root.get(resource.tenantAttribute()), domain.id()),
              cb.isTrue(root.get(resource.upperBoundAttribute())),
              all
                  ? cb.conjunction()
                  : cb.or(
                      self
                          ? cb.equal(root.get(resource.selfAttribute()), subject)
                          : cb.disjunction(),
                      departmentIds.isEmpty()
                          ? cb.disjunction()
                          : root.get(resource.departmentAttribute()).in(departmentIds)));
    }
  }

  public <T> T read(
      Domain d, String resource, String action, Authentication a, Function<Scope, T> query) {
    return read(d, registry.require(resource, action), action, a, query);
  }

  public PluginInvocation.Records plugin(Domain domain, Authentication actor, String installId,
      PluginDataResource table, String action) {
    var registration = registry.plugin(installId, table);
    if (!"TENANT".equals(domain.kind()) || !registration.actions().contains(action)
        || !access.authenticated(actor)) throw new AccessDeniedException("Tenant plugin operation required");
    return read(domain, registration, action, actor, scope -> new PluginInvocation.Records(
        scope.revision(), scope.all(), scope.self(), scope.subject(), scope.departmentIds(),
        "create".equals(action) ? currentDepartment(domain, actor) : null));
  }

  private String currentDepartment(Domain domain, Authentication actor) {
    var rows = db.queryForList("""
        select distinct o.organization_id, c.organization_id as selected
        from summer_organization_membership o
        join summer_tenant_member m on m.tenant_id=o.tenant_id and m.member_id=o.member_id
        join summer_organization_unit u on u.tenant_id=o.tenant_id and u.unit_id=o.organization_id
        left join summer_organization_context c on c.tenant_id=m.tenant_id and c.subject=m.subject
        where m.tenant_id=? and m.subject=? and m.status='ACTIVE' and u.status='ACTIVE'
        """, domain.id(), actor.getName());
    if (rows.size() == 1) return (String) rows.getFirst().get("organization_id");
    return rows.stream().filter(row -> row.get("organization_id").equals(row.get("selected")))
        .map(row -> (String) row.get("organization_id")).findFirst().orElse(null);
  }

  private <T> T read(Domain d, DataResourceRegistry.Resource registration, String action,
      Authentication a, Function<Scope, T> query) {
    String resource = registration.key();
    try {
      for (int attempt = 0; attempt < 2; attempt++) {
        T result =
            fresh.execute(
                tx -> {
                  var before = state(d);
                  if (!"MANAGED".equals(before.get("engine_mode")))
                    throw new AccessDeniedException("Managed data domain required");
                  if (d.kind().equals("TENANT")
                      && db.queryForObject(
                              "select count(*) from " + TenantDirectory.SOURCE + " e"
                                  + " where tenant_id=? and"
                                  + " status='ACTIVE'",
                              Integer.class,
                              d.id())
                          == 0) throw new AccessDeniedException("Active enterprise required");
                  if (access.authenticated(a) && !access.active(d, a))
                    throw new AccessDeniedException("Active identity required");
                  boolean all = false, self = false;
                  Set<String> departments = new TreeSet<>();
                  for (var p : matchingPermissions(d, resource, action, a)) {
                    if (!access.applies(d, a, p)) continue;
                    if ("TENANT_ALL".equals(p.get("scope_preset"))) all = true;
                    else if ("SELF".equals(p.get("scope_preset")) && access.active(d, a))
                      self = true;
                    else if (d.kind().equals("TENANT"))
                      departments.addAll(departments(d, a, p));
                  }
                  T value =
                      query.apply(
                          new Scope(
                              d,
                              registration,
                              ((Number) before.get("revision")).longValue(),
                              all,
                              self,
                              a == null ? null : a.getName(),
                              departments));
                  return before.equals(state(d)) ? value : null;
                });
        if (result != null) return result;
      }
      throw new AccessDeniedException("Data authorization changed during read");
    } catch (org.springframework.dao.DataAccessException
        | org.springframework.transaction.TransactionException e) {
      throw com.abluepoint.summer.common.error.SummerException.withMessage(
          com.abluepoint.summer.sample.error.SampleTransportReturnCode.DEPENDENCY_UNAVAILABLE,
          "Current data authorization unavailable");
    }
  }

  private List<Map<String, Object>> matchingPermissions(Domain domain, String resource, String action, Authentication actor) {
    String scopeRows = "select p.*,s.scope_preset from summer_permission p join summer_permission_data_scope s"
        + " on s.domain_key=p.domain_key and s.permission_id=p.permission_id ";
    var matches = db.queryForList(scopeRows + "where p.domain_key in (?, 'PLATFORM:platform') and p.type='DATA'"
        + " and s.data_resource_key=? and s.action=?", domain.key(), resource, action);
    String source = com.abluepoint.summer.sample.authorization.application.permission.PluginConfigurationAuthorization
        .source(domain,actor,resource,action);
    if (source != null) {
      matches.addAll(linkedPermissions(domain,actor,source));
      return matches;
    }
    var attributes = RequestContextHolder.getRequestAttributes();
    if (!(attributes instanceof ServletRequestAttributes servlet)) return matches;
    var request = servlet.getRequest();
    if (!domain.equals(request.getAttribute(ManagedConsumerAccess.DOMAIN_ATTRIBUTE))
        || !(request.getAttribute(ManagedPermissionAccess.RESOURCE_ATTRIBUTE) instanceof String matchedId)) return matches;

    matches.addAll(linkedPermissions(domain, actor, matchedId));
    return matches;
  }

  private List<Map<String,Object>> linkedPermissions(Domain domain, Authentication actor, String matchedId) {
    List<Map<String,Object>> matches = new ArrayList<>();
    var linked = db.queryForList("""
        select p.*, s.scope_preset, i.permission_id as target_id, i.status as target_status,
               i.access_mode as target_mode
        from summer_permission_data_interface link
        join summer_permission_data_scope s on s.domain_key=link.domain_key and s.permission_id=link.permission_id
        join summer_permission p on p.domain_key=s.domain_key and p.permission_id=s.permission_id
        join summer_permission i on i.domain_key=link.domain_key and i.permission_id=link.interface_permission_id
        join summer_permission_resource r on r.domain_key=i.domain_key and r.permission_id=i.permission_id
        where link.domain_key in (?, 'PLATFORM:platform') and s.data_resource_key is null
          and p.type='DATA' and i.type<>'DATA' and r.resource_type='INTERFACE' and r.resource_id=?
        """, domain.key(), matchedId);
    for (var row : linked) {
      if (access.applies(domain, actor, Map.of("permission_id", row.get("target_id"),
          "domain_key", row.get("domain_key"), "access_mode", row.get("target_mode"), "status", row.get("target_status"))))
        matches.add(row);
    }
    return matches;
  }

  /** Empty optional means this interface has no linked data policy. */
  public record DepartmentRange(boolean all, Set<String> ids) {}

  public Optional<DepartmentRange> departmentLimit(Domain domain, Authentication actor, String resourceId) {
    var policies = linkedPermissions(domain,actor,resourceId);
    if (policies.isEmpty()) return Optional.empty();
    Set<String> allowed = new HashSet<>();
    for (var row : policies) {
      if (!access.applies(domain,actor,row)) continue;
      if ("TENANT_ALL".equals(row.get("scope_preset"))) return Optional.of(new DepartmentRange(true, Set.of()));
      allowed.addAll(departments(domain,actor,row));
    }
    return Optional.of(new DepartmentRange(false, Set.copyOf(allowed)));
  }

  private Set<String> departments(Domain d, Authentication a, Map<String, Object> permission) {
    String preset = String.valueOf(permission.get("scope_preset"));
    if (!Set.of("DEPARTMENT", "DEPARTMENT_AND_DESCENDANTS", "SPECIFIED_DEPARTMENTS")
        .contains(preset)) return Set.of();
    var links =
        db.queryForList(
            "select unit_id,parent_id from summer_organization_unit where tenant_id=? and"
                + " status='ACTIVE'",
            d.id());
    Set<String> active = new HashSet<>();
    for (var link : links) active.add((String) link.get("unit_id"));
    Set<String> result = new TreeSet<>();
    if (preset.equals("SPECIFIED_DEPARTMENTS")) {
      result.addAll(
          db.queryForList(
              "select department_id from summer_permission_selected_department where domain_key=?"
                  + " and permission_id=?",
              String.class,
              permission.get("domain_key"),
              permission.get("permission_id")));
      result.retainAll(active);
      return result;
    }
    if (!access.active(d, a)) return Set.of();
    result.addAll(
        db.queryForList(
            "select m.organization_id from summer_organization_membership m join"
                + " summer_tenant_member e on e.tenant_id=m.tenant_id and"
                + " e.member_id=m.member_id where m.tenant_id=? and e.subject=? and"
                + " e.status='ACTIVE'",
            String.class,
            d.id(),
            a.getName()));
    result.retainAll(active);
    if (preset.equals("DEPARTMENT_AND_DESCENDANTS")) {
      boolean changed;
      do {
        changed = false;
        for (var link : links)
          if (link.get("parent_id") != null && result.contains(link.get("parent_id")))
            changed |= result.add((String) link.get("unit_id"));
      } while (changed);
    }
    return result;
  }

  private Map<String, Object> state(Domain d) {
    var rows =
        db.queryForList(
            "select engine_mode,revision from summer_authorization_domain where" + " domain_key=?",
            d.key());
    if (rows.size() != 1 || !(rows.getFirst().get("revision") instanceof Number revision)
        || revision.longValue() < 0)
      throw new AccessDeniedException("Unconfirmed authorization domain state");
    var state = new HashMap<String, Object>();
    state.put("engine_mode", rows.getFirst().get("engine_mode"));
    state.put("revision", rows.getFirst().get("revision"));
    if (!Domain.platform().equals(d)) {
      var catalog = db.queryForList("select engine_mode,revision from summer_authorization_domain where domain_key='PLATFORM:platform'");
      state.put("catalog", catalog);
    }
    return state;
  }
}
