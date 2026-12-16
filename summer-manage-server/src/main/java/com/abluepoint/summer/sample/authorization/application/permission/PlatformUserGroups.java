package com.abluepoint.summer.sample.authorization.application.permission;

import com.abluepoint.summer.sample.persistence.TenantDirectory;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.authorization.domain.permission.PermissionReturnCode;
import java.util.*;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class PlatformUserGroups {
  public record Role(String roleId) {}
  public record Edit(String operation, String name, String description, Boolean defaultGroup, List<Role> roles) {}
  public record Group(String id, String name, String description,
      @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
      Boolean defaultGroup, List<String> roles) {}

  // Retired V200 membership records never enter the runtime grant relation.
  private static final String DEFAULT_PERSONAL_ROLES = """
      (select distinct r.role_id from summer_personal_group_role r
       join summer_personal_user_group g on g.id=r.group_id
       join summer_personal_role pr on pr.role_id=r.role_id where g.default_group=true)
      """;
  // domain_key selects the customer. role_domain_key identifies where the role is maintained.
  static final String EFFECTIVE_ROLES = """
      (select domain_key,username,role_id,domain_key as role_domain_key from summer_permission_user_role
       union select 'PLATFORM:platform',a.username,r.role_id,'PLATFORM:platform'
       from summer_platform_group_administrator a join summer_platform_group_role r on r.group_id=a.group_id
       union select dr.domain_key,m.subject,dr.role_id,dr.domain_key
       from summer_enterprise_group_member gm
       join summer_tenant_member m on m.tenant_id=gm.tenant_id and m.member_id=gm.member_id and m.status='ACTIVE'
       join summer_enterprise_user_group g on g.id=gm.group_id and g.tenant_id=m.tenant_id
       join summer_enterprise_group_role gr on gr.group_id=g.id
       join summer_permission_role dr on dr.role_id=gr.role_id and dr.domain_key=concat('TENANT:',g.tenant_id)
       union all select 'PLATFORM:platform',u.username,defaults.role_id,'PLATFORM:platform'
       from summer_auth_user u cross join %s defaults where u.active=true
       union all select concat('TENANT:',e.tenant_id),u.username,defaults.role_id,'PLATFORM:platform'
       from summer_auth_user u join %s e on e.personal_account_id=u.id
       cross join %s defaults where u.active=true and e.status='ACTIVE')
      """.formatted(DEFAULT_PERSONAL_ROLES, TenantDirectory.SOURCE, DEFAULT_PERSONAL_ROLES);

  public enum Kind {
    PLATFORM("summer_platform_user_group", "summer_platform_group_role"),
    PERSONAL("summer_personal_user_group", "summer_personal_group_role");

    final String groups;
    final String bindings;
    Kind(String groups, String bindings) {
      this.groups = groups;
      this.bindings = bindings;
    }

    String roles() {
      return ROLES + (this == PERSONAL ? " and exists" : " and not exists")
          + " (select 1 from summer_personal_role p where p.role_id=r.role_id)";
    }
  }

  private final JpaQueries db;
  private final PlatformDirectoryService directory;

  public PlatformUserGroups(JpaQueries db, PlatformDirectoryService directory) {
    this.db = db;
    this.directory = directory;
  }

  private static final String ROLES = """
      select r.role_id,r.name,r.status from summer_authorization_role r join summer_permission_role d
      on d.role_id=r.role_id where d.domain_key='PLATFORM:platform'
      """;

  public Map<String,Object> list(Kind kind, Authentication actor) {
    long version = directory.authorize(actor, null, false);
    var groups = new LinkedHashMap<String,Group>();
    String fields = kind == Kind.PERSONAL ? "id,name,description,default_group" : "id,name,description";
    db.query("select " + fields + " from " + kind.groups + " order by name,id", rs -> {
      String id = rs.getString(1);
      groups.put(id, new Group(id, rs.getString(2), rs.getString(3),
          kind == Kind.PERSONAL ? rs.getBoolean(4) : null, new ArrayList<>()));
    });
    db.query("select group_id,role_id from " + kind.bindings + " order by role_id",
        rs -> { groups.get(rs.getString(1)).roles().add(rs.getString(2)); });
    return Map.of("version", version, "groups", groups.values(),
        "roles", db.query(kind.roles() + " order by r.name,r.role_id", (rs,i) ->
            Map.of("id",rs.getString(1),"name",rs.getString(2),"active","ACTIVE".equals(rs.getString(3)))));
  }

  public String save(Kind kind, Authentication actor, String condition, String id, Edit input) {
    long version = directory.authorize(actor, condition, true);
    if (input.defaultGroup() != null && kind != Kind.PERSONAL)
      throw invalid("仅个人用户组支持默认设置");
    boolean create = id == null;
    if (create) id = UUID.randomUUID().toString();
    else requireGroup(kind, id);

    // Older clients submit group details and roles together.
    String operation = input.operation();
    String event;
    if (operation == null) {
      saveDetails(kind, id, create, input);
      replaceRoles(kind, id, input.roles());
      event = create ? "GROUP_CREATED" : "GROUP_UPDATED";
    } else {
      if (create) throw invalid("绑定操作需要已存在的用户组");
      event = switch (operation) {
        case "DETAILS" -> {
          if (input.roles() != null) throw invalid("编辑用户组仅接受名称和说明");
          saveDetails(kind, id, false, input);
          yield "GROUP_UPDATED";
        }
        case "ROLES" -> {
          if (input.name() != null || input.description() != null || input.defaultGroup() != null)
            throw invalid("绑定角色仅接受角色列表");
          replaceRoles(kind, id, input.roles());
          yield "GROUP_ROLES_UPDATED";
        }
        default -> throw invalid("未知的用户组操作");
      };
    }
    if (input.defaultGroup() != null)
      db.update("update summer_personal_user_group set default_group=? where id=?", input.defaultGroup(), id);
    directory.changed(actor, id, kind.name() + "_" + event, version);
    return id;
  }

  private void saveDetails(Kind kind, String id, boolean create, Edit input) {
    if (input.name() == null || input.name().isBlank()) throw invalid("请输入用户组名称");
    String name = input.name().strip();
    String description = input.description() == null ? null : input.description().strip();
    if (db.queryForObject("select count(*) from " + kind.groups + " where name=? and id<>?",
        Integer.class, name, id) > 0) throw invalid("用户组名称已存在");
    if (create) {
      db.update("insert into " + kind.groups + "(id,name,description) values (?,?,?)",
          id, name, description == null ? "" : description);
    } else {
      db.update("update " + kind.groups + " set name=?,description=coalesce(?,description) where id=?",
          name, description, id);
    }
  }

  private void replaceRoles(Kind kind, String id, List<Role> selected) {
    List<Role> roles = selected == null ? List.of() : selected;
    var eligibleRoles = new HashSet<>(db.query(kind.roles() + " and (r.status='ACTIVE' or exists (select 1 from " + kind.bindings + " g where g.group_id=? and g.role_id=r.role_id))",
        (rs,i) -> rs.getString(1), id));
    if (!roles.stream().allMatch(r -> eligibleRoles.contains(r.roleId()))) throw invalid("请选择有效的同类角色");
    db.update("delete from " + kind.bindings + " where group_id=?", id);
    for (Role role : new LinkedHashSet<>(roles))
      db.update("insert into " + kind.bindings + "(group_id,role_id) values (?,?)", id, role.roleId());
  }

  public void delete(Kind kind, Authentication actor, String condition, String id) {
    long version = directory.authorize(actor,condition,true);
    requireGroup(kind, id);
    if (kind == Kind.PLATFORM) db.update("delete from summer_platform_group_administrator where group_id=?", id);
    db.update("delete from " + kind.bindings + " where group_id=?", id);
    db.update("delete from " + kind.groups + " where id=?",id);
    directory.changed(actor,id,kind.name() + "_GROUP_DELETED",version);
  }

  private void requireGroup(Kind kind, String id) {
    if (db.queryForObject("select count(*) from " + kind.groups + " where id=?",Integer.class,id) == 0)
      throw SummerException.withMessage(PermissionReturnCode.NOT_FOUND,"用户组不存在");
  }

  private static SummerException invalid(String message) {
    return SummerException.withMessage(PermissionReturnCode.INVALID,message);
  }
}
