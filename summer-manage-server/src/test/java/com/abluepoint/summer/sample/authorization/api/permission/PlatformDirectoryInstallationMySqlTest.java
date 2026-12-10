package com.abluepoint.summer.sample.authorization.api.permission;

import static org.assertj.core.api.Assertions.assertThat;

import com.abluepoint.summer.sample.authorization.infrastructure.permission.PlatformDirectoryInstallation;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

@SpringBootTest(properties = {
    "spring.flyway.enabled=true",
    "spring.flyway.locations=classpath:db/migration/mysql",
    "spring.jpa.hibernate.ddl-auto=none",
    "summer.security.storage.oauth-client=jdbc",
    "summer.security.storage.consent=jdbc"
})
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PlatformDirectoryInstallationMySqlTest {
  @Container @ServiceConnection static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

  @Autowired PlatformDirectoryInstallation installation;
  @Autowired JdbcTemplate db;

  @Test
  @Transactional(isolation = Isolation.READ_COMMITTED)
  void publishedRuntimeMenuMovesOnceAndKeepsItsPathAndEnabledOverride() {
    db.update("insert into summer_authorization_domain(domain_key,engine_mode,revision)"
        + " values ('PLATFORM:platform','MANAGED',1) on duplicate key update engine_mode='MANAGED'");
    db.update("insert ignore into summer_platform_directory_install values (7),(8),(9),(35)");
    db.update("delete from summer_platform_directory_install where id=36");
    db.update("update summer_menu_publication set published=true,manifest_version=30 where publication_id='global'");
    db.update("delete from summer_menu_manifest_item where menu_id in ('application-access','agent-management','agent-management-directory')");
    db.update("""
        insert into summer_menu_manifest_item(menu_id,path,title_key,icon_key,sort_order,manifest_version,client_code,created_at,updated_at)
        values('application-access','/application-access','应用管理','',10,30,'web',current_timestamp,current_timestamp),
          ('agent-management','/agent-management','Agent 管理','',10,30,'web',current_timestamp,current_timestamp)
        """);
    db.update("delete from summer_menu_domain_layout where domain_key='PLATFORM:platform' and menu_id in ('application-access','agent-management')");
    db.update("""
        insert into summer_menu_domain_layout(layout_id,domain_key,menu_id,enabled,parent_menu_id,sort_order,version)
        values('platform:application-access','PLATFORM:platform','application-access',true,null,20,2),
          ('platform:agent-management','PLATFORM:platform','agent-management',false,'enterprise-management',30,2)
        """);

    installation.installEnterpriseManagement();
    installation.installEnterpriseManagement();

    assertThat(db.queryForMap("""
        select parent_menu_id,title_key,path,sort_order from summer_menu_manifest_item where menu_id='agent-management'
        """)).containsEntry("parent_menu_id", "agent-management-directory")
        .containsEntry("title_key", "运行时管理").containsEntry("path", "/agent-management").containsEntry("sort_order", 0);
    assertThat(db.queryForMap("""
        select parent_menu_id,title_key,sort_order from summer_menu_manifest_item where menu_id='agent-management-directory'
        """)).containsEntry("parent_menu_id", null).containsEntry("title_key", "Agent 管理").containsEntry("sort_order", 20);
    assertThat(db.queryForMap("""
        select enabled,parent_menu_id,sort_order,version from summer_menu_domain_layout where layout_id='platform:agent-management'
        """)).containsEntry("enabled", false).containsEntry("parent_menu_id", null).containsEntry("sort_order", null).containsEntry("version", 3L);
    assertThat(db.queryForObject("""
        select manifest_version from summer_menu_publication where publication_id='global'
        """, Long.class)).isEqualTo(32L);
    assertThat(db.queryForList("""
        select menu_id from summer_menu_manifest_item where parent_menu_id='agent-management-directory' and manifest_version=32
        """, String.class)).containsExactlyInAnyOrder("agent-management", "agent-execution");
    assertThat(db.queryForObject("""
        select count(*) from summer_platform_directory_install where id between 35 and 45
        """, Integer.class)).isEqualTo(11);
  }

  @Test
  void firstScanPublishesBothMenuEntriesInOneInstallation() {
    db.update("insert into summer_authorization_domain(domain_key,engine_mode,revision)"
        + " values ('PLATFORM:platform','MANAGED',1) on duplicate key update engine_mode='MANAGED'");
    db.update("update summer_menu_publication set published=true,manifest_version=13"
        + " where publication_id='global'");
    // The application-ready scan can run before this test starts. Recreate the pre-scan catalog.
    db.update("delete from summer_interface_resource where handler_provenance like '%PlatformDirectoryController@%'");
    assertThat(db.queryForObject("select count(*) from summer_interface_resource"
        + " where handler_provenance like '%PlatformDirectoryController@%'", Integer.class))
        .isZero();

    installation.install();
    installation.install();

    assertThat(db.queryForList("select menu_id from summer_menu_manifest_item"
        + " where parent_menu_id='platform-management' and manifest_version=14", String.class))
        .contains("platform/administrators", "platform/organization");
    assertThat(db.queryForObject("select manifest_version from summer_menu_publication"
        + " where publication_id='global'", Long.class)).isEqualTo(14L);

    installation.installFileRepositories();
    installation.installFileRepositories();
    assertThat(db.queryForList("select menu_id from summer_menu_manifest_item"
        + " where parent_menu_id='platform-management-files' and manifest_version=15", String.class))
        .containsExactly("platform/file-repositories");
    String repositories = "/api/v1/platform/file-repositories";
    assertThat(db.queryForList("""
        select concat(r.http_method, ' ', r.normalized_path) from summer_permission_resource b
        join summer_interface_resource r on r.resource_id=b.resource_id
        where b.domain_key='PLATFORM:platform' and b.permission_id='file-repositories-manage' and r.active=true
        """, String.class)).containsExactlyInAnyOrder(
        "POST " + repositories, "DELETE " + repositories + "/{id}", "PUT " + repositories + "/{id}/credentials",
        "GET " + repositories + "/{id}/project-files/options", "PUT " + repositories + "/{id}/project-files");

    installation.installFiles();
    installation.installFiles();
    assertThat(db.queryForList("select menu_id from summer_menu_manifest_item"
        + " where parent_menu_id='platform-management-files' and manifest_version=16", String.class))
        .contains("platform/files", "platform/file-repositories");
    assertThat(db.queryForObject("select count(*) from summer_permission_resource"
        + " where domain_key='PLATFORM:platform' and permission_id='files-manage'", Integer.class))
        .isEqualTo(3);

    // Simulate upgrading an installation with the original two write endpoints.
    String removeDeleteBinding = """
        delete b from summer_permission_resource b join summer_interface_resource r on b.resource_id=r.resource_id
        where b.permission_id='files-manage' and r.normalized_path='/api/v1/platform/files/{id}/entries'
        and r.http_method='DELETE'
        """;
    assertThat(db.update(removeDeleteBinding)).isOne();
    db.update("delete from summer_file_repository_install where id=5");
    installation.installFiles();
    assertThat(db.update(removeDeleteBinding)).isOne();
    installation.installFiles();
    assertThat(db.update(removeDeleteBinding)).isZero();

    // Recreate the persisted pre-rename handler signatures and an explicitly revoked create grant.
    db.update("delete from summer_file_repository_install where id=3");
    db.update("""
        delete b from summer_permission_resource b join summer_interface_resource r on b.resource_id=r.resource_id
        where r.normalized_path='/api/v1/platform/file-repositories' and r.http_method='POST'
        """);
    db.update("""
        update summer_interface_resource set handler_provenance=replace(handler_provenance,'FileStoreManager$','FileManager$'),
          handler_hash='pre-rename' where normalized_path='/api/v1/platform/file-repositories'
        """);
    installation.installFileRepositories();
    String activeBindings = """
        select r.http_method from summer_permission_resource b join summer_interface_resource r on b.resource_id=r.resource_id
        where r.active=true and r.normalized_path='/api/v1/platform/file-repositories' and b.domain_key='PLATFORM:platform'
        """;
    assertThat(db.queryForList(activeBindings, String.class)).containsExactly("GET");
    installation.installFileRepositories();
    assertThat(db.queryForList(activeBindings, String.class)).containsExactly("GET");

    long oldVersion = db.queryForObject("select manifest_version from summer_menu_publication where publication_id='global'", Long.class);
    db.update("""
        insert into summer_menu_manifest_item(menu_id,path,title_key,icon_key,sort_order,manifest_version,client_code,created_at,updated_at)
        values('oauth-clients','/oauth-clients','应用接入','oauth-clients',90,?,'web',current_timestamp,current_timestamp)
        """, oldVersion);
    db.update("""
        insert into summer_menu_domain_layout(layout_id,domain_key,menu_id,enabled,parent_menu_id,sort_order,version)
        values('platform:oauth-menu','PLATFORM:platform','oauth-clients',false,'platform-management',100,2)
        """);
    installation.installApplicationManagementMenu();
    installation.installApplicationManagementMenu();
    assertThat(db.queryForMap("""
        select title_key,path,sort_order,parent_menu_id,manifest_version from summer_menu_manifest_item where menu_id='oauth-clients'
        """)).containsEntry("title_key", "应用列表").containsEntry("path", "/oauth-clients")
        .containsEntry("sort_order", 0).containsEntry("parent_menu_id", "application-access")
        .containsEntry("manifest_version", oldVersion + 1);
    assertThat(db.queryForMap("""
        select title_key,sort_order,parent_menu_id,manifest_version from summer_menu_manifest_item where menu_id='application-access'
        """)).containsEntry("title_key", "应用管理").containsEntry("sort_order", 100)
        .containsEntry("parent_menu_id", null).containsEntry("manifest_version", oldVersion + 1);
    assertThat(db.queryForMap("""
        select enabled,parent_menu_id,sort_order,version from summer_menu_domain_layout where menu_id='oauth-clients'
        """)).containsEntry("enabled", false).containsEntry("parent_menu_id", null)
        .containsEntry("sort_order", null).containsEntry("version", 3L);
    assertThat(db.queryForObject("select manifest_version from summer_menu_publication where publication_id='global'", Long.class))
        .isEqualTo(oldVersion + 1);

    db.update("delete from summer_platform_directory_install where id=29");
    db.update("update summer_menu_manifest_item set title_key='应用接入' where menu_id='application-access'");
    db.update("update summer_menu_manifest_item set title_key='应用接入管理' where menu_id='oauth-clients'");
    installation.renameApplicationManagementMenus();
    installation.renameApplicationManagementMenus();
    assertThat(db.queryForList("""
        select title_key from summer_menu_manifest_item
        where menu_id in ('application-access','oauth-clients') and manifest_version=? order by menu_id
        """, String.class, oldVersion + 2)).containsExactly("应用管理", "应用列表");
    assertThat(db.queryForObject("select manifest_version from summer_menu_publication"
        + " where publication_id='global'", Long.class)).isEqualTo(oldVersion + 2);
    assertThat(db.queryForObject("select enabled from summer_menu_domain_layout where menu_id='oauth-clients'",
        Boolean.class)).isFalse();

    installation.installApplicationDeletionPermission();
    installation.installApplicationDeletionPermission();
    assertThat(db.queryForList("""
        select b.permission_id from summer_permission_resource b join summer_interface_resource r on r.resource_id=b.resource_id
        where b.domain_key='PLATFORM:platform' and r.active=true and r.http_method='DELETE'
          and r.normalized_path='/api/security/applications/{applicationId}'
        """, String.class)).containsExactly("application-access-delete");

    db.update("""
        insert into summer_permission_resource(domain_key,permission_id,resource_type,resource_id)
        select 'PLATFORM:platform','application-access-delete','INTERFACE',resource_id from summer_interface_resource
        where active=true and (http_method,normalized_path) in
          (('GET','/api/security/oauth-clients'),('PATCH','/api/security/oauth-clients/{clientId}'))
        """);
    installation.installApplicationSettingsPermissions();
    installation.installApplicationSettingsPermissions();
    assertThat(db.queryForList("""
        select r.normalized_path from summer_permission_resource b join summer_interface_resource r on r.resource_id=b.resource_id
        where r.active=true and b.permission_id='application-api-profile' and r.domain_kind='ENTERPRISE'
        """, String.class)).containsExactly("/api/v1/enterprises/{enterpriseId}/application-profile");
    String credentialBinding = """
        b.permission_id='application-access-delete' and r.active=true and
        r.normalized_path='/api/security/applications/{applicationId}/credentials'
        """;
    assertThat(db.update("delete b from summer_permission_resource b join summer_interface_resource r on r.resource_id=b.resource_id where "
        + credentialBinding)).isOne();
    installation.installApplicationSettingsPermissions();
    assertThat(db.queryForObject("select count(*) from summer_permission_resource b join summer_interface_resource r on r.resource_id=b.resource_id where "
        + credentialBinding, Integer.class)).isZero();

    long userMenuVersion = db.queryForObject(
        "select manifest_version from summer_menu_publication where publication_id='global'", Long.class);
    installation.installUserManagement();
    installation.installUserManagement();
    assertThat(db.queryForList("""
        select menu_id from summer_menu_manifest_item where parent_menu_id='user-management'
          and manifest_version=? order by sort_order
        """, String.class, userMenuVersion + 1)).containsExactly("personal-center", "personal-devices", "personal-sessions");
    assertThat(db.queryForList("""
        select access_mode from summer_permission
        where permission_id in ('user-management-personal-devices', 'user-management-personal-sessions')
        """, String.class)).containsExactly("AUTHENTICATED", "AUTHENTICATED");
    assertThat(db.queryForObject("""
        select manifest_version from summer_menu_publication where publication_id='global'
        """, Long.class)).isEqualTo(userMenuVersion + 1);
  }
}
