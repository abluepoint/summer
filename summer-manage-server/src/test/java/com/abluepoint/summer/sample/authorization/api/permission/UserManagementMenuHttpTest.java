package com.abluepoint.summer.sample.authorization.api.permission;

import static org.hamcrest.Matchers.contains;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.abluepoint.summer.sample.authorization.application.permission.MenuPublicationState;
import com.abluepoint.summer.sample.authorization.application.permission.PermissionResourceAssociations;
import com.abluepoint.summer.sample.authorization.infrastructure.permission.ManagedInterfaceResources;
import com.abluepoint.summer.sample.authorization.infrastructure.permission.PlatformDirectoryInstallation;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = {
    "summer.sample.authorization.managed-bootstrap-domains=PLATFORM:platform",
    "spring.datasource.url=jdbc:h2:mem:user-management-menu;MODE=MySQL;DB_CLOSE_DELAY=-1"})
@AutoConfigureMockMvc
@Import(RolePermissionHttpTest.Schema.class)
class UserManagementMenuHttpTest {
  private static final String NAVIGATION = "/api/v1/platform/authorization/navigation";
  private static final String MENU_IDS = "$.data.items[*].menuId";
  private static final String PERSONAL_PARENT = "$.data.items[?(@.menuId=='personal-center')].parentMenuId";
  private static final String IDENTITY_PARENT = "$.data.items[?(@.menuId=='auth-users')].parentMenuId";

  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate db;
  @Autowired ManagedInterfaceResources resources;
  @Autowired PermissionResourceAssociations associations;
  @Autowired MenuPublicationState publication;
  @Autowired PlatformTransactionManager transactions;

  @Test
  void deviceRoutesKeepTheirSelfServiceAuthenticationAndValidation() throws Exception {
    String path = "/api/v1/profile/devices";
    mvc.perform(get(path)).andExpect(status().isUnauthorized());
    mvc.perform(get(path).with(jwt())).andExpect(status().isForbidden());
    mvc.perform(delete(path + "/invalid").with(csrf()).with(jwt().jwt(token ->
        token.subject("summer-user").claim("summer_identity_source", "local-user"))))
        .andExpect(status().isBadRequest());
  }

  @Test
  void upgradesPublishedMenusAndRespectsSubsequentLayoutChanges() throws Exception {
    db.execute("create table if not exists summer_platform_directory_install(id int primary key)");
    db.update("update summer_menu_publication set published=true,manifest_version=28 where publication_id='global'");
    db.update("""
        insert into summer_menu_manifest_item(menu_id,path,title_key,icon_key,sort_order,manifest_version,client_code,created_at,updated_at)
        values ('auth-users','/auth-users','身份管理','',0,28,'web',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
        """);
    db.update("""
        insert into summer_menu_domain_layout(layout_id,domain_key,menu_id,enabled,parent_menu_id,sort_order,version)
        values ('PLATFORM:platform:auth-users','PLATFORM:platform','auth-users',true,'',0,2)
        """);
    db.update("""
        insert into summer_auth_user(username,password_hash,active,security_email_verified,two_step_email_enabled,created_at,updated_at)
        select 'user-menu-reader',password_hash,true,false,false,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP
        from summer_auth_user where username='summer-user'
        """);

    var installer = new PlatformDirectoryInstallation(db, resources, associations, publication);
    var tx = new TransactionTemplate(transactions);
    tx.executeWithoutResult(status -> installer.installUserManagement());
    tx.executeWithoutResult(status -> installer.installPlatformUsers());
    var admin = user("summer-user");
    var reader = user("user-menu-reader");
    mvc.perform(get("/api/v1/platform/authorization/menu-manifest").with(admin))
        .andExpect(status().isOk())
        .andExpect(jsonPath(PERSONAL_PARENT, contains("user-management")))
        .andExpect(jsonPath(IDENTITY_PARENT, contains("platform-management")))
        .andExpect(jsonPath("$.data.items[?(@.menuId=='auth-users')].titleKey", contains("平台用户管理")));
    mvc.perform(get(NAVIGATION).param("clientCode", "web").with(admin))
        .andExpect(status().isOk()).andExpect(jsonPath(IDENTITY_PARENT, contains("platform-management")));
    mvc.perform(get(NAVIGATION).param("clientCode", "web").with(reader))
        .andExpect(status().isOk())
        .andExpect(jsonPath(MENU_IDS, contains("personal-center", "user-management", "personal-devices", "personal-sessions")));
    mvc.perform(get("/api/users").with(reader)).andExpect(status().isForbidden());

    mvc.perform(patch("/api/v1/platform/authorization/menu-layout").param("menuId", "user-management")
            .with(admin).with(csrf()).header("If-Match", "\"1\"").header("Idempotency-Key", "disable-user-menu")
            .contentType("application/json").content("{\"enabled\":false}"))
        .andExpect(status().isOk());
    tx.executeWithoutResult(status -> installer.installUserManagement());
    tx.executeWithoutResult(status -> installer.installPlatformUsers());
    assertEquals(30, publication.read().manifestVersion());
    mvc.perform(get(NAVIGATION).param("clientCode", "web").with(reader))
        .andExpect(status().isOk()).andExpect(jsonPath(MENU_IDS).isEmpty());
    mvc.perform(get(NAVIGATION).param("clientCode", "web").with(admin))
        .andExpect(status().isOk()).andExpect(jsonPath(MENU_IDS, contains("platform-management", "auth-users")));
  }
}
