package com.abluepoint.summer.sample.authorization.application.permission;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.authorization.AuthorizationAuditStore;
import com.abluepoint.summer.sample.authorization.AuthorizationChangeEventService;
import com.abluepoint.summer.sample.authorization.domain.permission.PermissionReturnCode;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.util.*;
import com.abluepoint.summer.sample.authorization.application.permission.PlatformUserGroups.Kind;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Role writes share the permission domain lock and persistent receipt protocol. */
@Service
public class ManagedRoleService {
  private final JpaQueries db;
  private final ObjectMapper json;
  private final AuthorizationAuditStore audit;
  private final AuthorizationChangeEventService events;

  public ManagedRoleService(
      JpaQueries db,
      ObjectMapper json,
      AuthorizationAuditStore audit,
      AuthorizationChangeEventService events) {
    this.db = db;
    this.json = json;
    this.audit = audit;
    this.events = events;
  }

  private static SummerException fail(PermissionReturnCode c, String m) {
    return SummerException.withMessage(c, m);
  }

  @Transactional(readOnly = true)
  public Map<String, Object> list(Domain d, Map<String, String> query) {
    return list(d, query, Kind.PLATFORM);
  }

  @Transactional(readOnly = true)
  public Map<String, Object> list(Domain d, Map<String, String> query, Kind kind) {
    if (!Set.of("page", "size").containsAll(query.keySet()))
      throw fail(PermissionReturnCode.INVALID, "Unsupported role query");
    int page = pageNumber(query.getOrDefault("page", "1")),
        size = pageNumber(query.getOrDefault("size", "20"));
    if (page < 1 || size < 1 || size > 200)
      throw fail(PermissionReturnCode.INVALID, "Invalid page or size");
    String selection = " from summer_permission_role p where p.domain_key=?" + kind.filter("p");
    long total =
        db.queryForObject(
            "select count(*)" + selection, Long.class, d.key());
    var items =
        db
            .queryForList(
                "select p.role_id" + selection + " order by p.role_id limit ? offset"
                    + " ?",
                d.key(),
                size,
                (long) (page - 1) * size)
            .stream()
            .map(row -> role(d, row.get("role_id").toString(), kind))
            .toList();
    return Map.of("items", items, "total", total, "page", page, "size", size);
  }

  private static int pageNumber(String value) {
    try {
      if (!value.matches("[0-9]{1,10}")) throw new NumberFormatException();
      return Integer.parseInt(value);
    } catch (NumberFormatException invalid) {
      throw fail(PermissionReturnCode.INVALID, "Invalid page or size");
    }
  }

  public Map<String, Object> role(Domain d, String id) {
    return role(d, id, Kind.PLATFORM);
  }

  public Map<String, Object> role(Domain d, String id, Kind kind) {
    var rows =
        db.queryForList(
            "select r.* from summer_authorization_role r join summer_permission_role p on"
                + " p.role_id=r.role_id where p.domain_key=? and r.role_id=?" + kind.filter("p"),
            d.key(),
            id);
    if (rows.isEmpty()) throw fail(PermissionReturnCode.NOT_FOUND, "Role not found");
    var r = rows.getFirst();
    var out = new LinkedHashMap<String, Object>();
    out.put("roleId", id);
    out.put("name", r.get("name"));
    out.put("code", r.get("code").toString().substring((kind == Kind.PLATFORM ? d.kind() : kind.name()).length() + 1));
    out.put("status", r.get("status"));
    out.put("builtIn", r.get("built_in"));
    if (kind == Kind.PLATFORM && Domain.platform().equals(d))
      out.put("defaultPlatformAdministrator", "PLATFORM:permission-administrator".equals(r.get("code")));
    out.put("version", r.get("version"));
    out.put(
        "permissionIds",
        db.queryForList(
            "select permission_id from " + RolePermissionGrants.RELATION + " g where domain_key=? and role_id=?"
                + " order by permission_id",
            String.class,
            d.key(),
            id));
    if (!Domain.platform().equals(d))
      out.put("legacyPermissions", db.queryForList(
          "select p.permission_id as permissionId,p.name from summer_role_permission x join"
              + " summer_permission p on p.domain_key=x.domain_key and p.permission_id=x.permission_id"
              + " where x.domain_key=? and x.role_id=? order by p.permission_id", d.key(), id)
          .stream().map(p -> Map.of("permissionId", p.get("permissionId"), "name", p.get("name"))).toList());
    return out;
  }

  public Map<String, Object> user(Domain d, String username) {
    var v =
        db.queryForList(
            "select version from summer_permission_user where domain_key=? and username=?",
            Long.class,
            d.key(),
            username);
    var roles =
        db.queryForList(
            "select role_id from summer_permission_user_role where domain_key=? and username=?"
                + " order by role_id",
            String.class,
            d.key(),
            username);
    var sources =
        db.queryForList(
            "select p.permission_id as permissionId,p.name as permissionName,r.role_id as"
                + " roleId,r.name as roleName from " + PlatformUserGroups.EFFECTIVE_ROLES + " u join"
                + " summer_authorization_role r on r.role_id=u.role_id join " + RolePermissionGrants.RELATION
                + " x on x.domain_key=u.role_domain_key and x.role_id=u.role_id join summer_permission p"
                + " on p.domain_key=x.permission_domain_key and p.permission_id=x.permission_id where"
                + " u.domain_key=? and u.username=? and r.status='ACTIVE' and p.status='ACTIVE'"
                + " order by p.permission_id,r.role_id",
            d.key(),
            username);
    return Map.of(
        "username",
        username,
        "roleIds",
        roles,
        "sources",
        sources,
        "version",
        v.isEmpty() ? 0L : v.getFirst());
  }

  private static List<String> ids(Object value) {
    if (!(value instanceof List<?> list)
        || list.size() > 10000
        || list.stream().anyMatch(x -> !(x instanceof String s) || s.isBlank() || s.length() > 128))
      throw fail(PermissionReturnCode.INVALID, "An explicit ID list is required");
    return list.stream().map(Object::toString).distinct().sorted().toList();
  }

  private static String text(Object value, int max) {
    if (!(value instanceof String s) || s.isBlank() || s.length() > max)
      throw fail(PermissionReturnCode.INVALID, "Invalid role text");
    return s.trim();
  }

  private static void condition(String h, long v) {
    if (h == null)
      throw SummerException.withMessage(
          com.abluepoint.summer.sample.error.SampleTransportReturnCode.PERMISSION_CONDITION_REQUIRED,
          "If-Match is required");
    if (!h.matches("\"[0-9]+\"")) throw fail(PermissionReturnCode.INVALID, "Invalid If-Match");
    if (!h.equals("\"" + v + "\""))
      throw SummerException.withMessage(
          com.abluepoint.summer.sample.error.SampleTransportReturnCode.PERMISSION_STALE,
          "The resource has changed");
  }

  @Transactional
  public PermissionService.Result mutate(
      Domain d,
      String actor,
      String target,
      String id,
      String method,
      Map<String, Object> body,
      String etag,
      String key,
      String requestId) {
    return mutate(d, actor, target, id, method, body, etag, key, requestId, Kind.PLATFORM);
  }

  @Transactional
  public PermissionService.Result mutate(
      Domain d, String actor, String target, String id, String method, Map<String, Object> body,
      String etag, String key, String requestId, Kind kind) {
    if (kind != Kind.PLATFORM && (!Domain.platform().equals(d) || target.equals("user")))
      throw fail(PermissionReturnCode.INVALID, "Default roles are managed through platform groups");
    PermissionMutation.requireKey(key);
    // Lock the catalog before the tenant role, matching definition and data-operation writers.
    if (!Domain.platform().equals(d))
      db.queryForList("select revision from summer_authorization_domain where domain_key='PLATFORM:platform' for update");
    var locked =
        db.queryForList(
            "select engine_mode from summer_authorization_domain where domain_key=? for update",
            d.key());
    if (locked.isEmpty() || !"MANAGED".equals(locked.getFirst().get("engine_mode")))
      throw fail(PermissionReturnCode.CONFLICT, "Managed domain required");
    String operation = (kind == Kind.PLATFORM ? "roles:" : kind.name().toLowerCase(Locale.ROOT) + "-roles:") + target + ":" + method + ":" + (id == null ? "collection" : id);
    var mutation = PermissionMutation.request(db, json, d.key(), actor, operation, key,
        Arrays.asList(method, id, new TreeMap<>(body), etag));
    var replay = mutation.replay("Idempotency key reused");
    if (replay != null) return replay;
    boolean create = method.equals("POST");
    long version;
    Map<String, Object> result;
    try {
      if (target.equals("user")) {
        if (!body.keySet().equals(Set.of("roleIds")))
          throw fail(PermissionReturnCode.INVALID, "Only roleIds accepted");
        if (db.queryForObject(
                "select count(*) from summer_auth_user where username=? and active=true",
                Integer.class,
                id)
            == 0) throw fail(PermissionReturnCode.INVALID, "Active login identity required");
        var values = ids(body.get("roleIds"));
        if (Domain.platform().equals(d) && db.queryForObject(
            "select count(*) from summer_platform_administrator where username=?", Integer.class, id) == 0)
          throw fail(PermissionReturnCode.INVALID, "请先将个人用户加入平台管理员名单");
        if (d.kind().equals("TENANT")
            && db.queryForObject(
                    "select count(*) from summer_tenant_member where tenant_id=? and"
                        + " subject=?" + (values.isEmpty() ? "" : " and status='ACTIVE'"),
                    Integer.class,
                    d.id(),
                    id)
                == 0) throw fail(PermissionReturnCode.INVALID, "Active target membership required");
        var old = user(d, id);
        version = ((Number) old.get("version")).longValue();
        condition(etag, version);
        for (String role : values)
          if (!"ACTIVE".equals(role(d, role).get("status")))
            throw fail(PermissionReturnCode.INVALID, "Inactive role");
        db.update(
            "insert into summer_permission_user values (?,?,?) on duplicate key update"
                + " version=values(version)",
            d.key(),
            id,
            ++version);
        db.update(
            "delete from summer_permission_user_role where domain_key=? and username=?",
            d.key(),
            id);
        for (String role : values)
          db.update("insert into summer_permission_user_role values (?,?,?)", d.key(), id, role);
        result = user(d, id);
      } else if (method.equals("DELETE") && target.equals("role")) {
        var old = role(d, id, kind);
        version = ((Number) old.get("version")).longValue();
        condition(etag, version);
        if (Boolean.TRUE.equals(old.get("defaultPlatformAdministrator")))
          throw fail(PermissionReturnCode.CONFLICT, "默认平台管理员角色不能删除");
        if (!Domain.platform().equals(d) && "permission-administrator".equals(old.get("code")))
          throw fail(PermissionReturnCode.CONFLICT, "默认租户管理员角色不能删除");
        db.update(
            "update summer_permission_user set version=version+1 where domain_key=? and username in"
                + " (select username from summer_permission_user_role where domain_key=? and role_id=?)",
            d.key(), d.key(), id);
        db.update("delete from summer_permission_user_role where domain_key=? and role_id=?", d.key(), id);
        if (kind != Kind.PLATFORM) {
          db.update("delete from " + kind.bindings + " where role_id=?", id);
          db.update("delete from " + kind.marker + " where role_id=?", id);
        } else if (Domain.platform().equals(d)) db.update("delete from summer_platform_group_role where role_id=?", id);
        else db.update("delete from summer_enterprise_group_role where role_id=?", id);
        db.update("delete from summer_authorization_role_capability where role_id=?", id);
        db.update("delete from summer_role_permission where domain_key=? and role_id=?", d.key(), id);
        if (!Domain.platform().equals(d))
          db.update("delete from summer_role_platform_permission where domain_key=? and role_id=?", d.key(), id);
        db.update("delete from summer_permission_role where domain_key=? and role_id=?", d.key(), id);
        db.update("delete from summer_authorization_role where role_id=?", id);
        version++;
        result = Map.of("roleId", id, "version", version);
      } else {
        Set<String> allowed =
            target.equals("permissions")
                ? Set.of("permissionIds")
                : create ? Set.of("name", "code", "permissionIds") : Set.of("name", "status");
        if (!allowed.containsAll(body.keySet())
            || target.equals("permissions") && !body.keySet().equals(Set.of("permissionIds"))
            || !create && body.isEmpty())
          throw fail(PermissionReturnCode.INVALID, "Explicit supported role fields required");
        if (create) {
          id = UUID.randomUUID().toString();
          version = 1;
          db.update(
              "insert into"
                  + " summer_authorization_role(role_id,tenant_id,name,code,built_in,status,version,created_at,updated_at)"
                  + " values"
                  + " (?,?,?,?,false,'ACTIVE',1,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6))",
              id,
              d.id(),
              text(body.get("name"), 200),
              (kind == Kind.PLATFORM ? d.kind() : kind.name()) + ":" + text(body.get("code"), 96));
          db.update("insert into summer_permission_role values (?,?)", d.key(), id);
          if (kind != Kind.PLATFORM) db.update("insert into " + kind.marker + "(role_id) values (?)", id);
        } else {
          var old = role(d, id, kind);
          version = ((Number) old.get("version")).longValue();
          condition(etag, version);
          String status =
              body.containsKey("status")
                  ? text(body.get("status"), 16)
                  : old.get("status").toString();
          if (!Set.of("ACTIVE", "DISABLED").contains(status))
            throw fail(PermissionReturnCode.INVALID, "Invalid role status");
          db.update(
              "update summer_authorization_role set"
                  + " name=?,status=?,version=?,updated_at=CURRENT_TIMESTAMP(6) where role_id=?",
              body.containsKey("name") ? text(body.get("name"), 200) : old.get("name"),
              status,
              ++version,
              id);
        }
        if (create || target.equals("permissions")) {
          var values = ids(body.getOrDefault("permissionIds", List.of()));
          var retained = new HashSet<>(db.queryForList(
              "select permission_id from summer_role_permission where domain_key=? and role_id=?",
              String.class, d.key(), id));
          var catalog = new HashSet<String>();
          for (String permission : values) {
            // Existing local grants may be kept or removed, never added to another tenant role.
            if (!Domain.platform().equals(d) && retained.contains(permission)) continue;
            if (db.queryForObject(
                    "select count(*) from summer_permission where domain_key='PLATFORM:platform' and permission_id=?",
                    Integer.class, permission) == 0)
              throw fail(PermissionReturnCode.INVALID, "Select a permission from the platform catalog");
            if (!Domain.platform().equals(d) && db.queryForObject(
                "select count(*) from summer_authorization_domain where domain_key='PLATFORM:platform' and engine_mode='MANAGED'",
                Integer.class) != 1)
              throw fail(PermissionReturnCode.CONFLICT, "Managed platform catalog required");
            catalog.add(permission);
          }
          db.update("delete from summer_role_permission where domain_key=? and role_id=?", d.key(), id);
          db.update("delete from summer_role_platform_permission where domain_key=? and role_id=?", d.key(), id);
          for (String permission : values) {
            if (Domain.platform().equals(d) || !catalog.contains(permission))
              db.update("insert into summer_role_permission values (?,?,?)", d.key(), id, permission);
            else
              db.update("insert into summer_role_platform_permission(domain_key,role_id,permission_id,catalog_domain_key)"
                  + " values (?,?,?,'PLATFORM:platform')", d.key(), id, permission);
          }
        }
        result = role(d, id, kind);
      }
    } catch (org.springframework.dao.DataIntegrityViolationException conflict) {
      throw fail(PermissionReturnCode.CONFLICT, "Persistent role conflict");
    }
    audit.mutation(d.key(), id, "ROLE_" + target + "_" + method, requestId, actor);
    events.enqueue(d, "ROLE", id, "ROLE_CHANGED", version, requestId);
    int status = create ? 201 : 200;
    return mutation.save(new PermissionService.Result(result, status, version));
  }
}
