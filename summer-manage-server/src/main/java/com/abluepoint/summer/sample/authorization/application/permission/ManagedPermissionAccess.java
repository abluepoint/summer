package com.abluepoint.summer.sample.authorization.application.permission;

import com.abluepoint.summer.sample.enterprise.CustomerTenant;
import com.abluepoint.summer.sample.persistence.TenantDirectory;

import com.abluepoint.summer.sample.authorization.domain.permission.ManagementConsumerMenus;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.util.*;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;

/** Persistent role facts shared by request authorization and permission management. */
@Service
@org.springframework.modulith.NamedInterface("management")
public class ManagedPermissionAccess {
  public static final String RESOURCE_ATTRIBUTE = "summer.managed.resource";
  private final JpaQueries db;
  private final com.abluepoint.summer.sample.authorization.AuthorizationDomainVersions versions;

  public ManagedPermissionAccess(JpaQueries db,
      com.abluepoint.summer.sample.authorization.AuthorizationDomainVersions versions) {
    this.db = db;
    this.versions = versions;
  }

  public boolean managed(Domain d) {
    return versions.managed(d);
  }

  public boolean authenticated(Authentication a) {
    return a != null && a.isAuthenticated() && !(a instanceof AnonymousAuthenticationToken);
  }

  public boolean active(Domain d, Authentication a) {
    if (!authenticated(a)) return false;
    if (d.kind().equals("TENANT"))
      return db.queryForObject("""
          select count(*) from summer_tenant_member m
          join %s e on e.tenant_id=m.tenant_id
          join summer_auth_user u on u.username=m.subject
          where m.tenant_id=? and m.subject=? and m.status='ACTIVE' and e.status='ACTIVE'
          and u.active=true and (e.personal_account_id is null or e.personal_account_id=u.id)
          """.formatted(TenantDirectory.SOURCE), Integer.class, d.id(), a.getName()) == 1;
    var users =
        db.queryForList(
            "select active from summer_auth_user where username=?", Boolean.class, a.getName());
    return users.size() == 1 && Boolean.TRUE.equals(users.getFirst());
  }

  public CustomerTenant.Type customerType(Domain domain) {
    if (!domain.kind().equals("TENANT")) return null;
    return db.queryForList("""
        select c.customer_type from summer_tenant t join summer_customer c on c.customer_id=t.customer_id
        where t.tenant_id=?
        """, String.class, domain.id()).stream().findFirst().map(CustomerTenant.Type::valueOf).orElse(null);
  }

  public List<Map<String, Object>> permissions(Domain d, Authentication a) {
    if (!active(d, a)) return List.of();
    return db.queryForList(
        "select p.*,r.role_id,r.name as role_name from " + PlatformUserGroups.EFFECTIVE_ROLES + " u join"
            + " summer_permission_role dr on dr.domain_key=u.role_domain_key and dr.role_id=u.role_id"
            + " join summer_authorization_role r on r.role_id=dr.role_id join "
            + RolePermissionGrants.RELATION + " rp on rp.domain_key=dr.domain_key and rp.role_id=dr.role_id"
            + " join summer_permission p on p.domain_key=rp.permission_domain_key and"
            + " p.permission_id=rp.permission_id where u.domain_key=? and u.username=? and"
            + " r.status='ACTIVE' and p.status='ACTIVE' order by p.permission_id,r.role_id",
        d.key(),
        a.getName());
  }

  public boolean applies(Domain d, Authentication a, Map<String, Object> p) {
    if (!"ACTIVE".equals(p.get("status"))) return false;
    if (!Domain.platform().equals(d) && "PLATFORM:platform".equals(p.get("domain_key"))
        && !managed(Domain.platform())) return false;
    if (authenticated(a) && !active(d, a)) return false;
    return switch (p.get("access_mode").toString()) {
      case "PUBLIC" -> true;
      case "AUTHENTICATED" -> active(d, a);
      case "AUTHORIZED" ->
          permissions(d, a).stream()
              .anyMatch(x -> x.get("permission_id").equals(p.get("permission_id"))
                  && x.get("domain_key").equals(p.get("domain_key")));
      default -> false;
    };
  }

  /** The roster and its navigation reuse the current roster-maintenance or role-assignment grant. */
  public boolean rosterAccess(Authentication a) {
    return routeGrant(a, "PUT", "/api/v1/platform/administrators/user-groups/{id}")
        || routeGrant(a, "POST", "/api/v1/platform/administrators")
        || routeGrant(a, "DELETE", "/api/v1/platform/administrators/{username}")
        || routeGrant(a, "PUT", "/api/v1/platform/users/{username}/roles");
  }

  public boolean routeGrant(Authentication a, String method, String path) {
    return db.queryForList("""
        select resource_id from summer_interface_resource where active=true and configurable=true
        and source='MVC' and application_id='application' and domain_kind='PLATFORM' and http_method=? and normalized_path=?
        """, String.class,method,path).stream().anyMatch(id->directRoleGrant(Domain.platform(),a,id));
  }

  private boolean rosterResource(String resource) {
    return db.queryForObject("""
        select count(*) from summer_interface_resource where resource_id=? and active=true and configurable=true
        and application_id='application' and source='MVC' and domain_kind='PLATFORM'
        and http_method='GET' and normalized_path='/api/v1/platform/administrators'
        and handler_provenance like 'com.abluepoint.summer.sample.authorization.api.permission.PlatformDirectoryController@%'
        """,Integer.class,resource)==1;
  }

  record Grant(String domain, String id) {}
  record Grants(Set<Grant> entries) {
    Grants { entries = Set.copyOf(entries); }
  }

  // Recreated domains may start at the same revision. Include the live assignment identity,
  // including group/default-group roles and disabled roles, in addition to both revisions.
  String roleFingerprint(Domain domain, Authentication principal) {
    var roleIds = db.queryForList(
        "select distinct r.role_id from " + PlatformUserGroups.EFFECTIVE_ROLES + " u join"
            + " summer_permission_role dr on dr.domain_key=u.role_domain_key and dr.role_id=u.role_id"
            + " join summer_authorization_role r on r.role_id=dr.role_id"
            + " where u.domain_key=? and u.username=? and r.status='ACTIVE' order by r.role_id",
        String.class, domain.key(), principal.getName());
    return com.abluepoint.summer.cache.CacheScope.digest(roleIds.toArray(String[]::new));
  }

  Grants grants(Domain domain, Authentication principal) {
    var ids = new HashSet<Grant>();
    for (var row : permissions(domain, principal))
      ids.add(new Grant(row.get("domain_key").toString(),row.get("permission_id").toString()));
    return new Grants(ids);
  }

  public boolean allows(Domain d, Authentication a, String type, String resource) {
    return allows(d, a, type, resource, null);
  }

  boolean allows(Domain d, Authentication a, String type, String resource,
                 java.util.function.Supplier<Grants> currentGrants) {
    if (!authenticated(a) && d.kind().equals("TENANT") && customerType(d) != CustomerTenant.Type.ENTERPRISE) return false;
    if ("MENU".equals(type) && "platform/administrators".equals(resource))
      return Domain.platform().equals(d) && active(d,a) && rosterAccess(a);
    if (Domain.platform().equals(d) && "INTERFACE".equals(type) && rosterResource(resource))
      return active(d,a) && rosterAccess(a);
    if ("MENU".equals(type) && ManagementConsumerMenus.PLATFORM_DICTIONARY_PAGES.contains(resource)
        && !Domain.platform().equals(d)) return false;
    return db
        .queryForList(
            "select p.* from summer_permission_resource x join summer_permission p on"
                + " p.domain_key=x.domain_key and p.permission_id=x.permission_id where"
                + " x.domain_key in (?, 'PLATFORM:platform') and x.resource_type=? and x.resource_id=? and p.type<>'DATA'",
            d.key(),
            type,
            resource)
        .stream()
        .anyMatch(p -> {
          if (currentGrants == null || !"AUTHORIZED".equals(p.get("access_mode"))) return applies(d,a,p);
          if (!"ACTIVE".equals(p.get("status")) || !active(d,a)) return false;
          String owner = p.get("domain_key").toString();
          if (!Domain.platform().equals(d) && "PLATFORM:platform".equals(owner) && !managed(Domain.platform())) return false;
          return currentGrants.get().entries().contains(new Grant(owner,p.get("permission_id").toString()));
        });
  }

  public void requireManagement(Domain d, Authentication a, boolean write) {
    // An explicit persisted management resource; no old capability/claim business grant.
    var context =
        org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
    String resource =
        context instanceof org.springframework.web.context.request.ServletRequestAttributes attrs
            ? (String) attrs.getRequest().getAttribute(RESOURCE_ATTRIBUTE)
            : null;
    if (!active(d, a)
        || resource == null
        || !roleAllows(d, a, resource)) throw new AccessDeniedException("Current role management permission required");
    if (!delegated(d, a, write))
      throw new AccessDeniedException("Delegated management scope required");
  }

  /** Current role grant for a management resource, independent of PUBLIC access mode. */
  public boolean roleAllows(Domain d, Authentication a, String resource) {
    if (Domain.platform().equals(d) && rosterResource(resource)) return active(d,a) && rosterAccess(a);
    return directRoleGrant(d,a,resource);
  }

  boolean roleGrantsMenu(Domain d, Authentication a, String menu) {
    return roleGrant(d, a, "MENU", menu);
  }

  private boolean directRoleGrant(Domain d, Authentication a, String resource) {
    return roleGrant(d, a, "INTERFACE", resource);
  }

  private boolean roleGrant(Domain d, Authentication a, String type, String resource) {
    if (!active(d, a)) return false;
    return db.queryForObject(
                "select count(*) from " + PlatformUserGroups.EFFECTIVE_ROLES + " u join summer_authorization_role"
                    + " r on r.role_id=u.role_id join " + RolePermissionGrants.RELATION + " rp on"
                    + " rp.domain_key=u.role_domain_key and rp.role_id=u.role_id join summer_permission"
                    + " p on p.domain_key=rp.permission_domain_key and p.permission_id=rp.permission_id join"
                    + " summer_permission_resource x on x.domain_key=p.domain_key and"
                    + " x.permission_id=p.permission_id where u.domain_key=? and u.username=? and"
                    + " r.status='ACTIVE' and p.status='ACTIVE' and (p.domain_key=u.domain_key or exists"
                    + " (select 1 from summer_authorization_domain c where c.domain_key=p.domain_key and c.engine_mode='MANAGED'))"
                    + " and x.resource_type=? and x.resource_id=?",
                Integer.class,
                d.key(),
                a.getName(),
                type,
                resource)
             > 0;
  }

  /** OAuth scopes cap client delegation; they never create a business grant. */
  public boolean delegated(Domain d, Authentication a, boolean write) {
    if (!(a instanceof JwtAuthenticationToken jwt)
        || "local-console-session".equals(jwt.getToken().getTokenValue())) return true;
    String scope =
        (d.kind().equals("PLATFORM") ? "platform.capabilities." : "enterprise.roles.")
            + (write ? "write" : "read");
    Object raw = jwt.getToken().getClaims().get("scope");
    return raw instanceof Collection<?> values
        ? values.contains(scope)
        : raw instanceof String text && Arrays.asList(text.split(" ")).contains(scope);
  }
}
