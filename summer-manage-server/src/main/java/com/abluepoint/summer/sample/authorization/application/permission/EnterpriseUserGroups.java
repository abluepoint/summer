package com.abluepoint.summer.sample.authorization.application.permission;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import com.abluepoint.summer.sample.authorization.AuthorizationAuditStore;
import com.abluepoint.summer.sample.authorization.AuthorizationChangeEventService;
import com.abluepoint.summer.sample.authorization.domain.permission.PermissionReturnCode;
import com.abluepoint.summer.sample.error.SampleTransportReturnCode;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.util.*;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class EnterpriseUserGroups {
  public record Group(String id, String name, String description, List<String> roles) {}
  public record Details(String name, String description) {}
  public record Role(String roleId) {}
  public record GroupId(String groupId) {}
  public record RoleSelection(List<Role> roles) {}
  public record GroupSelection(List<GroupId> groups) {}

  private final JpaQueries db;
  private final ManagedPermissionAccess access;
  private final AuthorizationAuditStore audit;
  private final AuthorizationChangeEventService events;
  private final RequestIdAccessor requests;

  public EnterpriseUserGroups(JpaQueries db, ManagedPermissionAccess access, AuthorizationAuditStore audit,
                              AuthorizationChangeEventService events, RequestIdAccessor requests) {
    this.db = db;
    this.access = access;
    this.audit = audit;
    this.events = events;
    this.requests = requests;
  }

  private long authorize(Domain domain, Authentication actor, boolean write, String condition) {
    var revisions = db.queryForList("select revision from summer_authorization_domain where domain_key=? and engine_mode='MANAGED'"
        + (write ? " for update" : ""), Long.class, domain.key());
    if (revisions.isEmpty()) throw new AccessDeniedException("需要有效的企业授权域");
    access.requireManagement(domain, actor, write);
    long version = revisions.getFirst();
    if (write && condition == null)
      throw SummerException.withMessage(SampleTransportReturnCode.PERMISSION_CONDITION_REQUIRED, "缺少用户组版本");
    if (write && !("\"" + version + "\"").equals(condition))
      throw SummerException.withMessage(SampleTransportReturnCode.PERMISSION_STALE, "用户组或授权已变更，请刷新后重试");
    return version;
  }

  private void changed(Domain domain, Authentication actor, String id, String event, long version) {
    String requestId = requests.currentRequestId();
    audit.mutation(domain.key(), id, event, requestId, actor.getName());
    events.enqueue(domain, "ROLE", id, event, version + 1, requestId);
  }

  private static SummerException invalid(String message) {
    return SummerException.withMessage(PermissionReturnCode.INVALID, message);
  }

  @Transactional(readOnly = true)
  public Object catalog(Domain d, Authentication actor) {
    long version = authorize(d, actor, false, null);
    var groups = new LinkedHashMap<String, Group>();
    db.query("""
        select g.id,g.name,g.description,r.role_id from summer_enterprise_user_group g
        left join summer_enterprise_group_role r on r.group_id=g.id
        where g.enterprise_id=? order by g.name,g.id,r.role_id
        """, rs -> {
          String id = rs.getString(1);
          var group = groups.get(id);
          if (group == null) {
            group = new Group(id, rs.getString(2), rs.getString(3), new ArrayList<>());
            groups.put(id, group);
          }
          if (rs.getString(4) != null) group.roles().add(rs.getString(4));
        }, d.id());
    var roles = db.query("""
        select r.role_id,r.name,r.status from summer_permission_role dr join summer_authorization_role r on r.role_id=dr.role_id
        where dr.domain_key=? order by r.name,r.role_id
        """, (rs,i) -> Map.of("id", rs.getString(1), "name", rs.getString(2), "active", "ACTIVE".equals(rs.getString(3))), d.key());
    return Map.of("version", version, "groups", groups.values(), "roles", roles);
  }

  private void requireGroup(Domain d, String id) {
    if (db.queryForObject("select count(*) from summer_enterprise_user_group where enterprise_id=? and id=?", Integer.class, d.id(), id) != 1)
      throw SummerException.withMessage(PermissionReturnCode.NOT_FOUND, "企业用户组不存在");
  }

  public Object details(Domain d, Authentication actor, String condition, String id, Details input) {
    long version = authorize(d, actor, true, condition);
    boolean create = id == null;
    if (create) id = UUID.randomUUID().toString();
    else requireGroup(d, id);
    if (input.name() == null || input.name().isBlank()) throw invalid("请输入用户组名称");
    String name = input.name().strip();
    if (db.queryForObject("select count(*) from summer_enterprise_user_group where enterprise_id=? and name=? and id<>?",
        Integer.class, d.id(), name, id) > 0) throw invalid("用户组名称已存在");
    if (create)
      db.update("insert into summer_enterprise_user_group(id,enterprise_id,name,description) values (?,?,?,?)",
          id, d.id(), name, Objects.toString(input.description(), "").strip());
    else
      db.update("update summer_enterprise_user_group set name=?,description=coalesce(?,description) where enterprise_id=? and id=?",
          name, input.description() == null ? null : input.description().strip(), d.id(), id);
    changed(d, actor, id, create ? "ENTERPRISE_GROUP_CREATED" : "ENTERPRISE_GROUP_UPDATED", version);
    return Map.of("id", id);
  }

  public Object roles(Domain d, Authentication actor, String condition, String id, RoleSelection input) {
    long version = authorize(d, actor, true, condition);
    requireGroup(d, id);
    var roles = input.roles() == null ? Set.<Role>of() : new LinkedHashSet<>(input.roles());
    var eligible = new HashSet<>(db.queryForList("""
        select r.role_id from summer_permission_role dr join summer_authorization_role r on r.role_id=dr.role_id
        where dr.domain_key=? and (r.status='ACTIVE' or exists
        (select 1 from summer_enterprise_group_role gr where gr.group_id=? and gr.role_id=r.role_id))
        """, String.class, d.key(), id));
    if (!roles.stream().allMatch(r -> eligible.contains(r.roleId()))) throw invalid("请选择本企业的有效角色");
    db.update("delete from summer_enterprise_group_role where group_id=?", id);
    for (var role : roles) db.update("insert into summer_enterprise_group_role(group_id,role_id) values (?,?)", id, role.roleId());
    changed(d, actor, id, "ENTERPRISE_GROUP_ROLES_UPDATED", version);
    return Map.of("id", id);
  }

  public Object delete(Domain d, Authentication actor, String condition, String id) {
    long version = authorize(d, actor, true, condition);
    requireGroup(d, id);
    db.update("delete from summer_enterprise_group_member where group_id=?", id);
    db.update("delete from summer_enterprise_group_role where group_id=?", id);
    db.update("delete from summer_enterprise_user_group where enterprise_id=? and id=?", d.id(), id);
    changed(d, actor, id, "ENTERPRISE_GROUP_DELETED", version);
    return Map.of("deleted", true);
  }

  private String memberStatus(Domain d, String memberId, boolean lock) {
    var rows = db.queryForList("select status from summer_enterprise_member where enterprise_id=? and member_id=?"
        + (lock ? " for update" : ""), String.class, d.id(), memberId);
    if (rows.isEmpty()) throw SummerException.withMessage(PermissionReturnCode.NOT_FOUND, "企业成员不存在");
    return rows.getFirst();
  }

  @Transactional(readOnly = true)
  public Object member(Domain d, Authentication actor, String memberId) {
    long version = authorize(d, actor, false, null);
    memberStatus(d, memberId, false);
    var groups = db.query("""
        select g.id,g.name,m.member_id from summer_enterprise_user_group g left join summer_enterprise_group_member m
        on m.enterprise_id=g.enterprise_id and m.group_id=g.id and m.member_id=?
        where g.enterprise_id=? order by g.name,g.id
        """, (rs,i) -> Map.of("id",rs.getString(1),"name",rs.getString(2),"selected",rs.getString(3) != null), memberId, d.id());
    return Map.of("version", version, "groups", groups);
  }

  public Object replaceRoster(Domain d, Authentication actor, String condition, String id,
                              PlatformDirectoryService.GroupAdministrators input) {
    long version = authorize(d, actor, true, condition);
    requireGroup(d,id);
    var selected = new LinkedHashSet<String>();
    if (input.administrators()!=null) input.administrators().forEach(ref -> selected.add(ref.username()));
    var eligible = new HashMap<String,String>();
    db.query("""
        select m.subject,m.member_id from summer_enterprise_member m where m.enterprise_id=?
        and (m.status='ACTIVE' or (m.status='DISABLED' and exists(select 1 from summer_enterprise_group_member gm
        where gm.enterprise_id=m.enterprise_id and gm.member_id=m.member_id and gm.group_id=?)))
        """, rs -> {eligible.put(rs.getString(1),rs.getString(2));},d.id(),id);
    if (!eligible.keySet().containsAll(selected)) throw invalid("请选择本企业可分配的用户");
    db.update("delete from summer_enterprise_group_member where enterprise_id=? and group_id=?",d.id(),id);
    for(String username:selected) db.update("insert into summer_enterprise_group_member(enterprise_id,group_id,member_id) values(?,?,?)",
        d.id(),id,eligible.get(username));
    changed(d,actor,id,"ENTERPRISE_GROUP_MEMBERS_UPDATED",version);
    return Map.of("saved",true);
  }

  public Object assign(Domain d, Authentication actor, String condition, String memberId, GroupSelection input) {
    long version = authorize(d, actor, true, condition);
    var groups = input.groups() == null ? Set.<GroupId>of() : new LinkedHashSet<>(input.groups());
    if (!"ACTIVE".equals(memberStatus(d, memberId, true)) && !groups.isEmpty()) throw invalid("仅可为在职启用成员分配用户组");
    var eligible = new HashSet<>(db.queryForList("select id from summer_enterprise_user_group where enterprise_id=?", String.class, d.id()));
    if (!groups.stream().allMatch(g -> eligible.contains(g.groupId()))) throw invalid("请选择本企业的用户组");
    db.update("delete from summer_enterprise_group_member where enterprise_id=? and member_id=?", d.id(), memberId);
    for (var g : groups) db.update("insert into summer_enterprise_group_member(enterprise_id,group_id,member_id) values (?,?,?)",
        d.id(), g.groupId(), memberId);
    changed(d, actor, memberId, "ENTERPRISE_MEMBER_GROUPS_UPDATED", version);
    return Map.of("memberId", memberId);
  }
}
