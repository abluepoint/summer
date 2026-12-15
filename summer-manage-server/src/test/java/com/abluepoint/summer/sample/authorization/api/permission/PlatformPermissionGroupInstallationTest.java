package com.abluepoint.summer.sample.authorization.api.permission;

import static org.assertj.core.api.Assertions.assertThat;

import com.abluepoint.summer.sample.authorization.application.permission.ManagedPermissionAccess;
import com.abluepoint.summer.sample.authorization.application.permission.MenuCatalogService;
import com.abluepoint.summer.sample.authorization.application.permission.MenuPublicationState;
import com.abluepoint.summer.sample.authorization.application.permission.PermissionResourceAssociations;
import com.abluepoint.summer.sample.authorization.application.permission.PermissionService;
import com.abluepoint.summer.sample.authorization.infrastructure.permission.ManagedInterfaceResources;
import com.abluepoint.summer.sample.authorization.infrastructure.permission.PlatformDirectoryInstallation;
import com.abluepoint.summer.sample.authorization.infrastructure.permission.PlatformPermissionGroupInstallation;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {
    "spring.application.name=permission-directory-test",
    "summer.sample.authorization.managed-bootstrap-domains=PLATFORM:platform,ENTERPRISE:ent-acme"
})
@Import(RolePermissionHttpTest.Schema.class)
@Transactional
class PlatformPermissionGroupInstallationTest {
  @Autowired JdbcTemplate db;
  @Autowired PermissionService permissions;
  @Autowired ManagedPermissionAccess access;
  @Autowired ObjectMapper json;
  private PlatformPermissionGroupInstallation installation;

  @BeforeEach
  void setup(@Autowired JpaQueries queries, @Autowired MenuCatalogService menus,
             @Autowired MenuPublicationState publication, @Autowired ManagedInterfaceResources resources,
             @Autowired PermissionResourceAssociations associations) {
    db.execute("create table if not exists summer_platform_directory_install(id int primary key)");
    var directory = new PlatformDirectoryInstallation(queries, resources, associations, publication);
    installation = new PlatformPermissionGroupInstallation(queries, menus, publication, directory);
  }

  private void install() {
    installation.install(new AvailabilityChangeEvent<>(this, ReadinessState.ACCEPTING_TRAFFIC));
  }

  @Test
  void preservesGrantsRevocationsCustomGroupsAndTenantHistoryAndRunsOnlyOnce() {
    String platform = Domain.platform().key();
    db.update("insert into summer_permission_group values (?, 'custom',null,'自定义',17,1)", platform);
    db.update("update summer_permission set group_id='custom' where domain_key=? and code='management-navigation-auth-users'", platform);
    db.update("update summer_permission set name='自定名称' where domain_key=? and code='management-navigation-connection-servers'", platform);
    db.update("""
        insert into summer_permission_resource(domain_key,permission_id,resource_type,resource_id)
        select domain_key,permission_id,'MENU','enterprise/users' from summer_permission
        where domain_key=? and code='management-navigation-organization'
        """, platform);
    assertThat(db.update("""
        delete from summer_role_permission where domain_key=? and permission_id in (
        select permission_id from summer_permission where domain_key=? and code='management-navigation-permissions')
        """, platform, platform)).isOne();
    var grants = db.queryForList("select * from summer_role_permission order by domain_key,role_id,permission_id");
    var bindings = db.queryForList("select * from summer_permission_resource order by domain_key,permission_id,resource_id");
    var tenant = db.queryForList("select * from summer_permission where domain_key='ENTERPRISE:ent-acme' order by code");
    var revision = db.queryForObject("select revision from summer_authorization_domain where domain_key=?", Long.class, platform);

    install();

    assertThat(db.queryForList("select * from summer_role_permission order by domain_key,role_id,permission_id")).isEqualTo(grants);
    assertThat(db.queryForList("select * from summer_permission_resource order by domain_key,permission_id,resource_id")).isEqualTo(bindings);
    assertThat(db.queryForList("select * from summer_permission where domain_key='ENTERPRISE:ent-acme' order by code")).isEqualTo(tenant);
    assertThat(db.queryForMap("select * from summer_permission where domain_key=? and code='management-navigation-auth-users'", platform))
        .containsEntry("group_id", "custom").containsEntry("version", 1L);
    assertThat(db.queryForMap("select * from summer_permission where domain_key=? and code='management-navigation-connection-servers'", platform))
        .containsEntry("group_id", "connection-servers").containsEntry("name", "自定名称");
    assertThat(db.queryForMap("select * from summer_permission where domain_key=? and code='management-navigation-organization'", platform))
        .containsEntry("name", "成员管理与部门管理导航");
    assertThat(db.queryForObject("select name from summer_permission_group where group_id='organization'", String.class))
        .isEqualTo("成员管理与部门管理");
    assertThat(db.queryForObject("select count(*) from summer_permission where domain_key=? and name like 'menu.%'", Integer.class, platform)).isZero();
    db.update("update summer_permission_group set name='管理员重命名',version=version+1 where group_id='access-control'");
    install();
    assertThat(db.queryForObject("select name from summer_permission_group where group_id='access-control'", String.class))
        .isEqualTo("管理员重命名");
    assertThat(db.queryForObject("select revision from summer_authorization_domain where domain_key=?", Long.class, platform))
        .isEqualTo(revision + 1);
  }

  @Test
  void usesPublishedLayoutBeforePagingAndKeepsTheMenuUnchanged() {
    db.update("update summer_menu_publication set published=true,manifest_version=73 where publication_id='global'");
    db.update("""
        insert into summer_menu_manifest_item(menu_id,parent_menu_id,path,title_key,icon_key,sort_order,manifest_version,client_code,created_at,updated_at)
        values ('access-control',null,'/access-control','访问控制','',90,73,'web',current_timestamp,current_timestamp),
          ('permissions','access-control','/permissions','权限配置','',30,73,'web',current_timestamp,current_timestamp),
          ('interface-resources','access-control','/interface-resources','接口资源','',20,73,'web',current_timestamp,current_timestamp),
          ('menu-manifest','access-control','/menu-manifest','菜单管理','',10,73,'web',current_timestamp,current_timestamp)
        """);
    db.update("""
        insert into summer_menu_domain_layout(layout_id,domain_key,menu_id,enabled,sort_order,version)
        values ('platform:permissions','PLATFORM:platform','permissions',false,5,2)
        """);
    var before = db.queryForList("select * from summer_menu_manifest_item order by menu_id");
    install();
    assertThat(db.queryForList("select * from summer_menu_manifest_item order by menu_id")).isEqualTo(before);
    assertThat(db.queryForList("select name from summer_permission_group where parent_group_id='access-control' order by sort_order",
        String.class)).containsExactly("权限配置", "菜单管理", "接口资源");
    for (int page = 1; page <= 3; page++) {
      var result = json.valueToTree(permissions.list(Domain.platform(), false, Map.of(
          "groupId", "access-control", "includeDescendants", "true", "page", "" + page, "size", "1")));
      assertThat(result.path("total").asInt()).isEqualTo(3);
      assertThat(result.path("items").get(0).path("groupId").asString())
          .isEqualTo(List.of("permissions", "menu-manifest", "interface-resources").get(page - 1));
    }
  }

  @Test
  void upgradesPreviouslyClassifiedCatalogWithIndependentPagePermissions() {
    install(); // version 54 ran before this site's Web menus were published
    db.update("update summer_menu_publication set published=true,manifest_version=61 where publication_id='global'");
    db.update("""
        insert into summer_menu_manifest_item(menu_id,parent_menu_id,path,title_key,icon_key,sort_order,manifest_version,client_code,created_at,updated_at)
        values ('arco-examples',null,'/arco-examples','前端示例','',110,61,'web',current_timestamp,current_timestamp),
          ('form','arco-examples','/form','menu.form','',234,61,'web',current_timestamp,current_timestamp),
          ('form/step','form','/form/step','menu.form.step','',251,61,'web',current_timestamp,current_timestamp),
          ('form/group','form','/form/group','menu.form.group','',240,61,'web',current_timestamp,current_timestamp),
          ('platform-workspace',null,'/platform-workspace','管理工作台','',500,61,'web',current_timestamp,current_timestamp),
          ('diagnostics','platform-workspace','/diagnostics','运行诊断','',140,61,'web',current_timestamp,current_timestamp),
          ('diagnostics/runtime','diagnostics','/diagnostics/runtime','服务监控','',160,61,'web',current_timestamp,current_timestamp),
          ('statistics','form','/statistics','业务统计','',50,61,'web',current_timestamp,current_timestamp),
          ('audit','platform-workspace','/audit','操作流水','',120,60,'web',current_timestamp,current_timestamp),
          ('tasks','platform-workspace','/tasks','定时任务','',60,61,'mobile',current_timestamp,current_timestamp)
        """);
    db.update("""
        insert into summer_menu_domain_layout(layout_id,domain_key,menu_id,enabled,parent_menu_id,sort_order,version)
        values ('disabled','PLATFORM:platform','arco-examples',false,null,null,2),
               ('move','PLATFORM:platform','statistics',true,'platform-workspace',50,2)
        """);
    var grants = db.queryForList("select * from summer_role_permission order by domain_key,role_id,permission_id");
    var layout = db.queryForList("select * from summer_menu_domain_layout order by layout_id");
    var platform = Domain.platform();
    var actor = UsernamePasswordAuthenticationToken.authenticated("summer-user", null, List.of());
    install();

    assertThat(db.queryForList("select * from summer_role_permission order by domain_key,role_id,permission_id")).isEqualTo(grants);
    assertThat(db.queryForList("select * from summer_menu_domain_layout order by layout_id")).isEqualTo(layout);
    assertThat(db.queryForList("select name from summer_permission_group where parent_group_id='arco-examples'", String.class))
        .containsExactly("表单页");
    assertThat(db.queryForList("select name from summer_permission_group where parent_group_id='platform-workspace' order by sort_order",
        String.class)).containsExactly("业务统计", "运行诊断");
    assertThat(db.queryForList("select name from summer_permission_group where parent_group_id='diagnostics'", String.class))
        .containsExactly("服务监控");
    assertThat(db.queryForList("""
        select resource_id from summer_permission_resource where permission_id='diagnostics-runtime-menu'
        """, String.class)).containsExactlyInAnyOrder("platform-workspace", "diagnostics", "diagnostics/runtime");
    var result = json.valueToTree(permissions.list(platform, false, Map.of(
        "groupId", "arco-examples", "includeDescendants", "true", "type", "BUSINESS")));
    assertThat(result.path("total").asInt()).isEqualTo(2);
    assertThat(result.path("items").get(1).path("name").asString()).isEqualTo("分步表单导航");
    assertThat(access.allows(platform, actor, "MENU", "form/step")).isFalse();
    assertThat(db.update("""
        insert into summer_role_permission
        select domain_key, role_id, 'form-step-menu' from summer_permission_user_role
        where username='summer-user' and domain_key='PLATFORM:platform'
        """)).isOne();
    assertThat(access.allows(platform, actor, "MENU", "form/step")).isTrue();
    assertThat(access.allows(platform, actor, "MENU", "form/group")).isFalse();
    assertThat(access.allows(platform, actor, "MENU", "statistics")).isFalse();
    assertThat(db.queryForList("select resource_id from summer_permission_resource where permission_id='form-step-menu'",
        String.class)).containsExactlyInAnyOrder("arco-examples", "form", "form/step");

    db.update("delete from summer_permission_resource where permission_id='form-step-menu'");
    db.update("update summer_permission_group set name='自定义名称' where group_id='form'");
    install();
    assertThat(access.allows(platform, actor, "MENU", "form/step")).isFalse();
    assertThat(db.queryForObject("select name from summer_permission_group where group_id='form'", String.class))
        .isEqualTo("自定义名称");
  }

  @Test
  void skipsExistingBindingsAndReservedPermissionIdentities() {
    db.update("update summer_menu_publication set published=true,manifest_version=61 where publication_id='global'");
    db.update("""
        insert into summer_menu_manifest_item(menu_id,parent_menu_id,path,title_key,icon_key,sort_order,manifest_version,client_code,created_at,updated_at)
        values ('platform-workspace',null,'/platform-workspace','管理工作台','',500,61,'web',current_timestamp,current_timestamp),
          ('tasks','platform-workspace','/tasks','定时任务','',60,61,'web',current_timestamp,current_timestamp),
          ('sessions','platform-workspace','/sessions','登录会话','',100,61,'web',current_timestamp,current_timestamp),
          ('audit','platform-workspace','/audit','操作流水','',120,61,'web',current_timestamp,current_timestamp)
        """);
    db.update("""
        insert into summer_permission_resource
        select domain_key,permission_id,'MENU','tasks' from summer_permission
        where domain_key='PLATFORM:platform' and code='management-navigation-permissions'
        """);
    db.update("""
        insert into summer_permission_resource
        select domain_key,permission_id,'MENU','platform-workspace' from summer_permission
        where domain_key='PLATFORM:platform' and code='PUBLIC'
        """);
    db.update("insert into summer_permission_identity values ('PLATFORM:platform','retired','sessions-menu','BUSINESS')");
    install();
    assertThat(db.queryForList("select code from summer_permission where code in ('tasks-menu','sessions-menu','audit-menu')",
        String.class)).containsExactly("audit-menu");
    assertThat(db.queryForObject("select count(*) from summer_permission_resource where resource_id='tasks'", Integer.class)).isOne();
    assertThat(db.queryForList("select resource_id from summer_permission_resource where permission_id='audit-menu'",
        String.class)).containsExactly("audit");
  }
}
