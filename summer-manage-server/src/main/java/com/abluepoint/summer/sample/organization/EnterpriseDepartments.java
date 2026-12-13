package com.abluepoint.summer.sample.organization;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import com.abluepoint.summer.sample.authorization.application.data.DataReadService;
import com.abluepoint.summer.sample.authorization.application.permission.InterfaceOperationService;
import com.abluepoint.summer.sample.authorization.application.permission.PlatformDirectoryService.*;
import com.abluepoint.summer.sample.authorization.domain.data.OrganizationAuthorizationChange;
import com.abluepoint.summer.sample.enterprise.EnterpriseRegistry;
import com.abluepoint.summer.sample.error.SampleTransportReturnCode;
import com.abluepoint.summer.sample.member.MemberDirectory;
import com.abluepoint.summer.sample.resource.ManagedConsumerAuthorization;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.util.*;
import org.springframework.context.ApplicationEventPublisher;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
class EnterpriseDepartments {
  private static final String PATH = "/api/v1/enterprises/{enterpriseId}/departments";

  private record Endpoint(String verb, String path) {}

  private static final Map<String, Endpoint> ENDPOINTS =
      Map.of(
          "read",
          new Endpoint("GET", PATH),
          "create",
          new Endpoint("POST", PATH),
          "edit",
          new Endpoint("PUT", PATH + "/{id}"),
          "delete",
          new Endpoint("DELETE", PATH + "/{id}"),
          "staff",
          new Endpoint("PUT", PATH + "/{id}/members/{username}"));

  record Range(boolean all, Set<String> ids) {
    boolean includes(String id) {
      return all || id != null && ids.contains(id);
    }

    void require(String id) {
      if (!includes(id)) throw new AccessDeniedException("部门超出授权范围");
    }
  }

  record Department(String id, String parentId, String name, int sortOrder, boolean enabled) {}

  private final JpaQueries db;
  private final OrganizationDirectoryService units;
  private final MemberDirectory members;
  private final EnterpriseRegistry enterprises;
  private final ManagedConsumerAuthorization access;
  private final InterfaceOperationService operations;
  private final DataReadService policies;
  private final RequestIdAccessor requests;
  private final ApplicationEventPublisher events;

  EnterpriseDepartments(
      JpaQueries db,
      OrganizationDirectoryService units,
      MemberDirectory members,
      EnterpriseRegistry enterprises,
      ManagedConsumerAuthorization access,
      InterfaceOperationService operations,
      DataReadService policies,
      RequestIdAccessor requests,
      ApplicationEventPublisher events) {
    this.db = db;
    this.units = units;
    this.members = members;
    this.enterprises = enterprises;
    this.access = access;
    this.operations = operations;
    this.policies = policies;
    this.requests = requests;
    this.events = events;
  }

  private Optional<Range> configuredRange(Domain d, Authentication actor, String action) {
    var endpoint = ENDPOINTS.get(action);
    var resource =
        db.queryForObject(
            """
select resource_id from summer_interface_resource where source='MVC' and application_id='application'
and active=true and configurable=true and domain_kind='ENTERPRISE' and normalized_path=? and http_method=?
and handler_provenance like 'com.abluepoint.summer.sample.organization.EnterpriseDepartmentController@%'
""",
            String.class, endpoint.path(), endpoint.verb());
    return policies.departmentLimit(d, actor, resource).map(r -> new Range(r.all(), r.ids()));
  }

  private Range range(Domain d, Authentication actor, String action) {
    return configuredRange(d, actor, action).orElseGet(() -> new Range(true, Set.of()));
  }

  private long version(Domain d) {
    return db.queryForObject(
        "select revision from summer_authorization_domain where domain_key=?", Long.class, d.key());
  }

  private Range write(Domain d, Authentication actor, String condition, String action) {
    members.lockForAuthorization(d.id());
    enterprises.lock(d.id());
    access.require(d, actor, "enterprise.organization.write", "enterprise.organizations.write");
    if (!("\"" + version(d) + "\"").equals(condition))
      throw SummerException.withMessage(
          SampleTransportReturnCode.PRECONDITION_FAILED, "部门或成员已变化，请刷新后重试");
    return range(d, actor, action);
  }

  private static SummerException invalid(String message) {
    return SummerException.withMessage(OrganizationReturnCode.CONFLICT, message);
  }

  @Transactional(readOnly = true)
  Map<String, Object> directory(Domain d, Authentication actor) {
    access.require(d, actor, "enterprise.organization.read", "enterprise.organizations.read");
    Map<String, Range> writable = new LinkedHashMap<>();
    var grants =
        operations.qualify(
            d,
            actor,
            List.of(
                "departments.create",
                "departments.edit",
                "departments.delete",
                "departments.staff"),
            requests.currentRequestId());
    for (var action : List.of("create", "edit", "delete", "staff"))
      if (grants.get("departments." + action)) writable.put(action, range(d, actor, action));
    var configured = configuredRange(d, actor, "read");
    var visible = configured.orElseGet(() -> new Range(true, Set.of()));
    if (configured.isEmpty()
        && writable.values().stream().noneMatch(Range::all)
        && (!writable.isEmpty() || !units.managesOrganizations(d.id(), actor))) {
      var own =
          new HashSet<>(
              db.queryForList(
                  """
select a.organization_id from summer_organization_membership a join summer_enterprise_member m
on m.enterprise_id=a.enterprise_id and m.member_id=a.member_id join summer_organization_unit u
on u.enterprise_id=a.enterprise_id and u.unit_id=a.organization_id and u.status='ACTIVE'
where a.enterprise_id=? and m.subject=? and m.status='ACTIVE'
""",
                  String.class,
                  d.id(),
                  actor.getName()));
      writable.values().forEach(range -> own.addAll(range.ids()));
      visible = new Range(false, own);
    }
    final var view = visible;
    var departments =
        db
            .query(
                """
select unit_id,parent_id,name,sort_order,status from summer_organization_unit where enterprise_id=? order by sort_order,name,unit_id
""",
                (r, i) ->
                    new Department(
                        r.getString(1),
                        r.getString(2),
                        r.getString(3),
                        r.getInt(4),
                        "ACTIVE".equals(r.getString(5))),
                d.id())
            .stream()
            .filter(n -> view.includes(n.id()))
            .toList();
    var links =
        db
            .query(
                """
select m.subject,a.organization_id,a.primary_organization,u.leader_member_id,a.member_id from summer_organization_membership a
join summer_enterprise_member m on m.enterprise_id=a.enterprise_id and m.member_id=a.member_id and m.status<>'RESIGNED'
join summer_organization_unit u on u.enterprise_id=a.enterprise_id and u.unit_id=a.organization_id
where a.enterprise_id=? order by m.subject,a.organization_id
""",
                (r, i) ->
                    new Affiliation(
                        r.getString(1),
                        r.getString(2),
                        r.getBoolean(3),
                        r.getString(5).equals(r.getString(4))),
                d.id())
            .stream()
            .filter(m -> view.includes(m.departmentId()))
            .toList();
    var names = new HashSet<String>();
    links.forEach(m -> names.add(m.username()));
    var people =
        members.list(d.id()).stream()
            .filter(
                m -> !"RESIGNED".equals(m.status()) && (view.all() || names.contains(m.subject())))
            .map(m -> new Person(m.subject(), m.displayName(), "ACTIVE".equals(m.status())))
            .sorted(Comparator.comparing(Person::displayName).thenComparing(Person::username))
            .toList();
    return Map.of(
        "version",
        version(d),
        "departments",
        departments,
        "people",
        people,
        "memberships",
        links,
        "all",
        view.all(),
        "writable",
        writable);
  }

  List<Person> candidates(Domain d, Authentication actor, String term, String id) {
    access.require(d, actor, "enterprise.organization.write", "enterprise.organizations.write");
    range(d, actor, "staff").require(id);
    if (term.isBlank()) return List.of();
    return db.query(
        """
select subject,display_name from summer_enterprise_member where enterprise_id=? and status='ACTIVE'
and (locate(lower(?),lower(subject))>0 or locate(lower(?),lower(display_name))>0) order by display_name,subject limit 50
""",
        (r, i) -> new Person(r.getString(1), r.getString(2), true),
        d.id(),
        term,
        term);
  }

  void saveDepartment(
      Domain d, Authentication actor, String version, String id, DepartmentEdit edit) {
    var scope = write(d, actor, version, id == null ? "create" : "edit");
    if (id != null) scope.require(id);
    var old = id == null ? null : department(d, id);
    if (old == null
        || !Objects.equals(old.parentId(), edit.parentId())
        || edit.sortOrder() != old.sortOrder()) {
      scope.require(edit.parentId());
      if (old != null) scope.require(old.parentId());
    }
    var body =
        OrganizationUnitRequest.department(
            edit.name(),
            edit.parentId(),
            id == null ? "dept-" + UUID.randomUUID() : null,
            edit.sortOrder(),
            edit.enabled());
    var key = UUID.randomUUID().toString();
    if (id == null) units.create(d.id(), body, key, requests.currentRequestId(), actor);
    else
      units.update(
          d.id(),
          id,
          body,
          units.persistedUnitEtag(d.id(), id),
          key,
          requests.currentRequestId(),
          actor);
  }

  private Department department(Domain d, String id) {
    var rows =
        db.query(
            "select unit_id,parent_id,name,sort_order,status from summer_organization_unit where"
                + " enterprise_id=? and unit_id=?",
            (r, i) ->
                new Department(
                    r.getString(1),
                    r.getString(2),
                    r.getString(3),
                    r.getInt(4),
                    "ACTIVE".equals(r.getString(5))),
            d.id(),
            id);
    if (rows.isEmpty()) throw invalid("部门不存在");
    return rows.getFirst();
  }

  Map<String, Object> impact(Domain d, Authentication actor, String id) {
    access.require(d, actor, "enterprise.organization.write", "enterprise.organizations.write");
    range(d, actor, "delete").require(id);
    department(d, id);
    return Map.of(
        "version",
        version(d),
        "permissions",
        db.queryForList(
            """
select p.name from summer_permission_selected_department s join summer_permission p on p.domain_key=s.domain_key
and p.permission_id=s.permission_id where s.domain_key=? and s.department_id=? order by p.name
""",
            String.class,
            d.key(),
            id));
  }

  void delete(Domain d, Authentication actor, String version, String id) {
    write(d, actor, version, "delete").require(id);
    units.delete(
        d.id(),
        id,
        units.persistedUnitEtag(d.id(), id),
        UUID.randomUUID().toString(),
        requests.currentRequestId(),
        actor);
    db.update(
        """
update summer_permission set version=version+1 where domain_key=? and permission_id in
(select permission_id from summer_permission_selected_department where domain_key=? and department_id=?)
""",
        d.key(),
        d.key(),
        id);
    db.update(
        "delete from summer_permission_selected_department where domain_key=? and department_id=?",
        d.key(),
        id);
  }

  void member(
      Domain d, Authentication actor, String version, String id, String user, MemberEdit edit) {
    var scope = write(d, actor, version, "staff");
    scope.require(id);
    var unit = department(d, id);
    var person =
        members
            .forSubject(d.id(), user)
            .filter(m -> !"RESIGNED".equals(m.status()))
            .orElseThrow(() -> invalid("企业用户不存在"));
    String memberId = person.memberId(), next = edit.newPrimaryId();
    var existing =
        db.queryForList(
            "select organization_id from summer_organization_membership where enterprise_id=? and"
                + " member_id=? order by primary_organization desc,organization_id",
            String.class,
            d.id(),
            memberId);
    if (!edit.action().equals("JOIN") && !existing.contains(id)) throw invalid("该成员不属于此部门");
    switch (edit.action()) {
      case "JOIN" -> {
        if (!unit.enabled() || existing.contains(id) || !"ACTIVE".equals(person.status()))
          throw invalid("请选择可加入此部门的企业用户");
        join(d, memberId, id, existing.isEmpty());
      }
      case "PRIMARY" -> {
        scope.require(existing.getFirst());
        primary(d, memberId, id);
      }
      case "LEADER" ->
          db.update(
              "update summer_organization_unit set leader_member_id=?,version=version+1 where"
                  + " enterprise_id=? and unit_id=?",
              memberId,
              d.id(),
              id);
      case "CLEAR_LEADER" -> clearLeader(d, memberId, id);
      case "TRANSFER", "LEAVE" -> {
        if ("TRANSFER".equals(edit.action())) {
          scope.require(next);
          if (id.equals(next) || !department(d, next).enabled()) throw invalid("请选择启用的其他部门");
          if (!existing.contains(next)) join(d, memberId, next, false);
        } else if (id.equals(existing.getFirst()) && existing.size() > 1) {
          if (existing.size() == 2) next = existing.get(1);
          if (next == null || id.equals(next) || !existing.contains(next))
            throw invalid("请从剩余归属中选择新主部门");
          scope.require(next);
        } else next = null;
        db.update(
            "delete from summer_organization_membership where enterprise_id=? and member_id=? and"
                + " organization_id=?",
            d.id(),
            memberId,
            id);
        clearLeader(d, memberId, id);
        if (id.equals(existing.getFirst()) && next != null) primary(d, memberId, next);
      }
      default -> throw invalid("未知人员调配操作");
    }
    events.publishEvent(
        new OrganizationAuthorizationChange(
            d.id(), id, "ENTERPRISE_MEMBER_" + edit.action(), requests.currentRequestId(), false));
  }

  private void primary(Domain d, String memberId, String id) {
    db.update(
        "update summer_organization_membership set"
            + " primary_organization=(organization_id=?),updated_at=current_timestamp where"
            + " enterprise_id=? and member_id=?",
        id,
        d.id(),
        memberId);
  }

  private void join(Domain d, String memberId, String id, boolean primary) {
    db.update(
        """
insert into summer_organization_membership(enterprise_id,member_id,organization_id,primary_organization,created_at,updated_at)
values(?,?,?,?,current_timestamp,current_timestamp)
""",
        d.id(),
        memberId,
        id,
        primary);
  }

  private void clearLeader(Domain d, String memberId, String id) {
    db.update(
        "update summer_organization_unit set leader_member_id=null,version=version+1 where"
            + " enterprise_id=? and unit_id=? and leader_member_id=?",
        d.id(),
        id,
        memberId);
  }
}
