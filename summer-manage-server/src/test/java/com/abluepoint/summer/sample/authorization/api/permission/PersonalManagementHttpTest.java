package com.abluepoint.summer.sample.authorization.api.permission;

import com.abluepoint.summer.sample.persistence.JpaQueries;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.abluepoint.summer.sample.authorization.application.permission.*;
import com.abluepoint.summer.sample.authorization.infrastructure.permission.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = {"summer.sample.authorization.managed-bootstrap-domains=PLATFORM:platform",
    "spring.application.name=personal-management-test"})
@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
@Import(RolePermissionHttpTest.Schema.class)
class PersonalManagementHttpTest {
  private static final String PATH = "/api/v1/platform/personal/roles";
  private static final String GROUPS = "/api/v1/platform/personal-user-groups";
  private static final String ADMIN = "summer-user";
  @Autowired MockMvc mvc;
  @Autowired ManagedPermissionAccess access;
  @Autowired JdbcTemplate db;
  @Autowired JpaQueries queries;
  @Autowired ManagedInterfaceResources resources;
  @Autowired PermissionResourceAssociations associations;
  @Autowired MenuPublicationState publication;
  @Autowired PlatformTransactionManager transactions;

  private long version() {
    return db.queryForObject("select revision from summer_authorization_domain where domain_key='PLATFORM:platform'", Long.class);
  }

  private void write(MockHttpServletRequestBuilder req,String body,long version,int expected) throws Exception {
    mvc.perform(req.header("Idempotency-Key", java.util.UUID.randomUUID()).with(user(ADMIN)).with(csrf()).header("If-Match","\""+version+"\"")
        .contentType("application/json").content(body)).andExpect(status().is(expected));
  }


  private void account(String username) {
    db.update("""
        insert into summer_auth_user(username,password_hash,active,security_email_verified,two_step_email_enabled,created_at,updated_at)
        select ?,password_hash,true,false,false,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP from summer_auth_user where username=?
        """, username, ADMIN);
  }

  private void canRead(String username, boolean allowed) throws Exception {
    mvc.perform(get(PATH).with(user(username))).andExpect(status().is(allowed ? 200 : 403));
  }

  @Test
  void accountsInheritTheUnionOfAllDefaultGroups() throws Exception {
    db.execute("create table if not exists summer_platform_directory_install(id int primary key)");
    var installer = new PlatformDirectoryInstallation(queries,resources,associations,publication);
    new TransactionTemplate(transactions).executeWithoutResult(tx -> installer.installPersonalManagement());
    account("prior-person");
    canRead("prior-person", false);
    write(post(PATH), "{\"name\":\"读者\",\"code\":\"reader\",\"defaultGrant\":true}", 0, 400);
    write(post(PATH), "{\"name\":\"读者\",\"code\":\"reader\"}", 0, 200);
    String role = db.queryForObject("select role_id from summer_personal_role", String.class);
    write(put(PATH+"/"+role+"/permissions"), "{\"permissions\":[{\"permissionId\":\"personal-roles-view\"}]}", 1, 200);
    canRead("prior-person", false);
    mvc.perform(get("/api/v1/platform/roles/"+role).with(user(ADMIN))).andExpect(status().isNotFound());
    String platformRole = db.queryForObject("select role_id from summer_permission_user_role where username=? and domain_key='PLATFORM:platform'", String.class, ADMIN);
    mvc.perform(get(PATH+"/"+platformRole).with(user(ADMIN))).andExpect(status().isNotFound());
    write(post(GROUPS), "{\"name\":\"个人组\",\"roles\":[{\"roleId\":\""+platformRole+"\"}]}", version(), 400);

    String bindings = "\"roles\":[{\"roleId\":\""+role+"\"}]";
    write(post(GROUPS), "{\"name\":\"甲组\",\"defaultGroup\":true,"+bindings+"}", version(), 200);
    write(post(PATH), "{\"name\":\"导航\",\"code\":\"navigation\"}", 0, 200);
    String menuRole = db.queryForObject("select role_id from summer_personal_role where role_id<>?", String.class, role);
    write(put(PATH+"/"+menuRole+"/permissions"), "{\"permissions\":[{\"permissionId\":\"personal-roles-menu\"}]}", 1, 200);
    write(post(GROUPS), "{\"name\":\"乙组\",\"defaultGroup\":true,\"roles\":[{\"roleId\":\""+menuRole+"\"}]}", version(), 200);
    mvc.perform(get("/api/v1/platform/authorization/navigation").param("clientCode","web").with(user("prior-person")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[?(@.menuId == 'platform/personal-roles')].parentMenuId",
            org.hamcrest.Matchers.contains("personal-user-management")))
        .andExpect(jsonPath("$.data.items[?(@.menuId == 'personal-user-management')].parentMenuId",
            org.hamcrest.Matchers.contains("platform-management")))
        .andExpect(jsonPath("$.data.items[?(@.menuId == 'platform-management')].navOnly",
            org.hamcrest.Matchers.contains(true)))
        .andExpect(jsonPath("$.data.items[?(@.menuId == 'platform/personal-user-groups')]").isEmpty());
    var grants = access.permissions(com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain.platform(),
        new org.springframework.security.authentication.TestingAuthenticationToken("prior-person", null, "USER"));
    assertEquals(java.util.Set.of("personal-roles-view", "personal-roles-menu"),
        grants.stream().map(p -> p.get("permission_id")).collect(java.util.stream.Collectors.toSet()));
    write(put(GROUPS+"/"+group("乙组")), "{\"operation\":\"ROLES\","+bindings+"}", version(), 200);
    String first = group("甲组"), second = group("乙组");
    mvc.perform(get(GROUPS).with(user(ADMIN))).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.groups[?(@.defaultGroup == true)]", org.hamcrest.Matchers.hasSize(2)));
    canRead("prior-person", true);
    account("future-person");
    canRead("future-person", true);

    write(put(GROUPS+"/"+first), "{\"operation\":\"DETAILS\",\"name\":\"甲组\",\"defaultGroup\":false}", version(), 200);
    canRead("prior-person", true);
    write(put(GROUPS+"/"+second), "{\"operation\":\"ROLES\"}", version(), 200);
    canRead("future-person", false);
    write(put(GROUPS+"/"+second), "{\"operation\":\"ROLES\","+bindings+"}", version(), 200);
    write(patch(PATH+"/"+role), "{\"status\":\"DISABLED\"}", 2, 200);
    canRead("prior-person", false);
    write(patch(PATH+"/"+role), "{\"status\":\"ACTIVE\"}", 3, 200);
    canRead("future-person", true);
    write(delete(GROUPS+"/"+second), "", version(), 200);
    canRead("future-person", false);
    write(delete(PATH+"/"+role), "", 4, 200);
    assertEquals(0, db.queryForObject("select count(*) from summer_personal_group_role", Integer.class));
  }

  private String group(String name) {
    return db.queryForObject("select id from summer_personal_user_group where name=?", String.class, name);
  }
}
