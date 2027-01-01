package com.abluepoint.summer.sample.authorization.api.permission;

import com.abluepoint.summer.sample.persistence.JpaQueries;

import static org.hamcrest.Matchers.contains;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.abluepoint.summer.sample.authorization.application.permission.MenuPublicationState;
import com.abluepoint.summer.sample.authorization.application.permission.PermissionResourceAssociations;
import com.abluepoint.summer.sample.authorization.infrastructure.permission.ManagedInterfaceResources;
import com.abluepoint.summer.sample.authorization.infrastructure.permission.PlatformDirectoryInstallation;
import com.abluepoint.summer.sample.identity.AgentTaskNotifications;
import com.abluepoint.summer.security.autoconfigure.SummerSecurityProperties;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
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
  @Autowired AgentTaskNotifications taskNotifications;
  @Autowired JdbcTemplate db;
  @Autowired tools.jackson.databind.ObjectMapper json;
  @Autowired JpaQueries queries;
  @Autowired ManagedInterfaceResources resources;
  @Autowired PermissionResourceAssociations associations;
  @Autowired MenuPublicationState publication;
  @Autowired PlatformTransactionManager transactions;

  @Test
  void successfulLoginLeavesSystemInboxEmpty(@Autowired SummerSecurityProperties properties) throws Exception {
    createInbox();
    var account = properties.getAuthorizationServer().getUser();
    var session = new MockHttpSession();
    mvc.perform(post("/login").session(session).with(csrf())
        .param("username", account.getUsername()).param("password", account.getPassword()))
        .andExpect(status().is3xxRedirection());
    mvc.perform(get("/api/v1/profile/messages").session(session))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.total").value(0))
        .andExpect(jsonPath("$.data.unread").value(0));
  }

  @Test
  void systemMessagesArePrivateAndReadThroughPreservesNewArrivals() throws Exception {
    String path = "/api/v1/profile/messages";
    mvc.perform(get(path)).andExpect(status().isUnauthorized());
    mvc.perform(get(path).with(jwt())).andExpect(status().isForbidden());
    var owner = jwt().jwt(token -> token.subject("summer-user").claim("summer_identity_source", "local-user"));
    var other = jwt().jwt(token -> token.subject("different-user").claim("summer_identity_source", "local-user"));
    mvc.perform(get(path).param("page", "-1").with(owner)).andExpect(status().isBadRequest());
    createInbox();
    db.update("""
        insert into summer_system_message(id,account_id,title,content)
        select ?,id,'Notice','First' from summer_auth_user where username='summer-user'
        """, 101);
    db.update("""
        insert into summer_system_message(id,account_id,title,content)
        select ?,id,'Notice','Second' from summer_auth_user where username='summer-user'
        """, 102);
    mvc.perform(get(path).with(other)).andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
    mvc.perform(post(path + "/101/read").with(other).with(csrf())).andExpect(status().isOk());
    mvc.perform(delete(path + "/102").with(csrf())).andExpect(status().isUnauthorized());
    mvc.perform(delete(path + "/102").with(jwt()).with(csrf())).andExpect(status().isForbidden());
    mvc.perform(delete(path + "/0").with(owner).with(csrf())).andExpect(status().isBadRequest());
    mvc.perform(delete(path + "/102").param("all", "true").with(owner).with(csrf()))
        .andExpect(status().isBadRequest());
    mvc.perform(delete(path + "/102").with(other).with(csrf())).andExpect(status().isOk());
    mvc.perform(get(path).with(owner)).andExpect(status().isOk()).andExpect(jsonPath("$.data.unread").value(2));
    mvc.perform(post(path + "/101/read-through").with(owner).with(csrf())).andExpect(status().isOk());
    mvc.perform(get(path).with(owner)).andExpect(status().isOk()).andExpect(jsonPath("$.data.unread").value(1))
        .andExpect(jsonPath("$.data.items[0].content").value("Second"))
        .andExpect(jsonPath("$.data.items[0].unread").value(true));
    db.update("""
        insert into summer_system_message(id,account_id,title,content)
        select 103,id,'Notice','Third' from summer_auth_user where username='summer-user'
        """);
    mvc.perform(delete(path + "/103").with(owner).with(csrf())).andExpect(status().isOk());
    mvc.perform(delete(path + "/103").with(owner).with(csrf())).andExpect(status().isOk());
    mvc.perform(get(path).with(owner)).andExpect(jsonPath("$.data.total").value(2))
        .andExpect(jsonPath("$.data.unread").value(1)).andExpect(jsonPath("$.data.newest").value("102"));
    mvc.perform(post(path + "/102/clear-through").with(other).with(csrf())).andExpect(status().isOk());
    mvc.perform(post(path + "/101/clear-through").with(owner).with(csrf())).andExpect(status().isOk());
    mvc.perform(get(path).with(owner)).andExpect(jsonPath("$.data.total").value(1))
        .andExpect(jsonPath("$.data.unread").value(1)).andExpect(jsonPath("$.data.newest").value("102"));
    mvc.perform(post(path + "/102/read").with(owner).with(csrf())).andExpect(status().isOk());
    mvc.perform(get(path).with(owner)).andExpect(status().isOk()).andExpect(jsonPath("$.data.unread").value(0));
    mvc.perform(post(path + "/102/clear-through").with(owner).with(csrf())).andExpect(status().isOk());
    mvc.perform(get(path).with(owner)).andExpect(jsonPath("$.data.total").value(0));
    mvc.perform(post("/api/v1/platform/system-messages").with(other).with(csrf())
        .contentType("application/json").content("{}")).andExpect(status().isForbidden());
  }

  @Test
  @org.springframework.transaction.annotation.Transactional
  void clearingReadMessagesCoversEveryPageAndPreservesUnreadAndLaterMessages() throws Exception {
    String path = "/api/v1/profile/messages";
    String clear = path + "/312/clear-read-through";
    var owner = jwt().jwt(token -> token.subject("summer-user").claim("summer_identity_source", "local-user"));
    mvc.perform(post(clear).with(csrf())).andExpect(status().isUnauthorized());
    mvc.perform(post(clear).with(jwt()).with(csrf())).andExpect(status().isForbidden());
    mvc.perform(post(path + "/0/clear-read-through").with(owner).with(csrf())).andExpect(status().isBadRequest());
    mvc.perform(post(clear).param("accountId", "1").with(owner).with(csrf())).andExpect(status().isBadRequest());
    createInbox();
    for (int id = 301; id <= 313; id++) {
      db.update("""
          insert into summer_system_message(id,account_id,title,content,read_at)
          select ?,id,'Notice','Read',CURRENT_TIMESTAMP from summer_auth_user where username='summer-user'
          """, id);
    }
    db.update("update summer_system_message set read_at=null where id in (302,312)");
    db.update("""
        insert into summer_system_message(id,account_id,title,content,read_at)
        select 300,id+1,'Notice','Other',CURRENT_TIMESTAMP from summer_auth_user where username='summer-user'
        """);
    mvc.perform(post(clear).with(owner).with(csrf())).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.cleared").value(true));
    mvc.perform(post(clear).with(owner).with(csrf())).andExpect(status().isOk());
    mvc.perform(get(path).with(owner)).andExpect(jsonPath("$.data.total").value(3))
        .andExpect(jsonPath("$.data.unread").value(2))
        .andExpect(jsonPath("$.data.items[*].id", contains("313", "312", "302")));
    assertEquals(1, db.queryForObject(
        "select count(*) from summer_system_message where id=300 and cleared_at is null", Integer.class));
  }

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

    var installer = new PlatformDirectoryInstallation(queries, resources, associations, publication);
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

    db.execute("alter table summer_interface_resource add column log_action varchar(80)");
    db.execute("alter table summer_interface_resource add column log_action_version bigint not null default 0");
    tx.executeWithoutResult(status -> installer.installInterfaceLogActions());
    tx.executeWithoutResult(status -> installer.installSystemMessages());
    tx.executeWithoutResult(status -> installer.installSystemMessages());
    assertEquals(31, publication.read().manifestVersion());
    tx.executeWithoutResult(status -> installer.installMessageAdmin());
    tx.executeWithoutResult(status -> installer.installMessageAdmin());
    assertEquals(32, publication.read().manifestVersion());
    mvc.perform(get(NAVIGATION).param("clientCode", "web").with(admin))
        .andExpect(jsonPath("$.data.items[?(@.menuId=='system-message-admin')].pageEligible", contains(true)));
    String endpoint = "/api/v1/platform/system-messages";
    createInbox();
    checkHistoryDeletion(installer, tx, endpoint);
    mvc.perform(get(endpoint).with(reader)).andExpect(status().isForbidden());
    mvc.perform(get(endpoint + "/recipients").with(reader)).andExpect(status().isForbidden());
    mvc.perform(get(endpoint + "/recipients").param("keyword", "user-menu-reader").with(admin)
        .header("X-Request-Id", "message-recipients"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].username").value("user-menu-reader"));
    assertEquals(0, db.queryForObject(
        "select count(*) from summer_op_log where request_id='message-recipients'", Integer.class));
    var sender = jwt().jwt(token -> token.subject("summer-user").claim("summer_identity_source", "local-user"));
    var recipient = jwt().jwt(token -> token.subject("user-menu-reader").claim("summer_identity_source", "local-user"));
    var account = db.queryForObject("select id from summer_auth_user where username='user-menu-reader'", Long.class);
    String events = "/api/v1/profile/messages/events";
    mvc.perform(get(events)).andExpect(status().isUnauthorized());
    mvc.perform(get(events).with(jwt())).andExpect(status().isForbidden());
    var inbox = mvc.perform(get(events).session(inboxSession("user-menu-reader")).accept("text/event-stream"))
        .andExpect(status().isOk()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.request().asyncStarted())
        .andReturn().getResponse();
    var unrelated = mvc.perform(get(events).session(inboxSession("summer-user")).accept("text/event-stream"))
        .andExpect(status().isOk()).andReturn().getResponse();
    assertEquals("event:ready\ndata:1\n\n", messageEvents(inbox));
    String message = """
        {"accountId":%s,"title":"Notice","content":"Sent via platform"}
        """;
    String body = message.formatted(account);
    mvc.perform(post(endpoint).with(recipient).with(csrf()).contentType("application/json").content(body))
        .andExpect(status().isForbidden());
    mvc.perform(post(endpoint).with(sender).with(csrf()).header("X-Request-Id", "message-invalid")
        .contentType("application/json").content(body.replace("Notice", " ")))
        .andExpect(status().isBadRequest());
    mvc.perform(post(endpoint).with(sender).with(csrf()).header("X-Request-Id", "message-missing")
        .contentType("application/json").content(message.formatted(Long.MAX_VALUE)))
        .andExpect(status().isBadRequest());
    mvc.perform(post(endpoint).with(sender).with(csrf()).header("X-Request-Id", "message-send")
        .contentType("application/json").content(body))
        .andExpect(status().isOk());
    assertMessageLog("message-invalid", "POST " + endpoint, "SYSTEM_MESSAGE_SEND", 400);
    assertMessageLog("message-missing", "POST " + endpoint, "SYSTEM_MESSAGE_SEND", 400);
    assertMessageLog("message-send", "POST " + endpoint, "SYSTEM_MESSAGE_SEND", 200);
    assertEquals(1, db.queryForObject("""
        select count(*) from summer_system_message m join summer_op_log l on l.event_id=m.send_log_id
        where l.request_id='message-send' and m.account_id=? and m.history_delete_log_id is null
        """, Integer.class, account));
    org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(3)).untilAsserted(() ->
        assertEquals("event:ready\ndata:1\n\nevent:changed\ndata:1\n\n", messageEvents(inbox)));
    assertEquals("event:ready\ndata:1\n\n", messageEvents(unrelated));
    mvc.perform(get("/api/v1/profile/messages").with(recipient)).andExpect(jsonPath("$.data.unread").value(1))
        .andExpect(jsonPath("$.data.items[0].agentSession").doesNotExist());
    var id = db.queryForObject("select id from summer_system_message where account_id=?", Long.class, account);
    mvc.perform(post("/api/v1/profile/messages/" + id + "/clear-through").with(recipient).with(csrf()))
        .andExpect(status().isOk());
    // Let the clear reach the browser first. Adjacent invalidations may otherwise be coalesced.
    org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(3)).untilAsserted(() ->
        assertEquals(2, inbox.getContentAsString().lines().filter("event:changed"::equals).count()));
    var context = (org.springframework.security.core.context.SecurityContext)
        inboxSession("user-menu-reader").getAttribute("SPRING_SECURITY_CONTEXT");
    var target = new AgentTaskNotifications.Target("tenant", UUID.randomUUID(), UUID.randomUUID());
    taskNotifications.onSuccess(context.getAuthentication())
        .send(target, "核对库存", "**已核对 32 条记录**，发现 2 条差异。\n[报告](/tmp/report.xlsx)已生成。", 8);
    org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(3)).untilAsserted(() ->
        assertEquals(3, inbox.getContentAsString().lines().filter("event:changed"::equals).count()));
    assertEquals("event:ready\ndata:1\n\n", messageEvents(unrelated));
    mvc.perform(get("/api/v1/profile/messages").with(recipient))
        .andExpect(jsonPath("$.data.unread").value(1))
        .andExpect(jsonPath("$.data.items[0].agentSession.tenantId").value(target.tenantId()))
        .andExpect(jsonPath("$.data.items[0].agentSession.sessionId").value(target.sessionId().toString()))
        .andExpect(jsonPath("$.data.items[0].agentSession.threadId").value(target.threadId().toString()))
        .andExpect(jsonPath("$.data.items[0].title").value("Agent 任务已完成 · 核对库存"))
        .andExpect(jsonPath("$.data.items[0].content").value("已核对 32 条记录，发现 2 条差异。 报告已生成。"));
    mvc.perform(get(endpoint).with(admin)).andExpect(jsonPath("$.data.total").value(1))
        .andExpect(jsonPath("$.data.items[0].recipient").value("user-menu-reader"));
    String notice = db.queryForObject(
        "select id from summer_system_message where account_id=? and sent_by is null", String.class, account);
    mvc.perform(delete("/api/v1/profile/messages/" + notice).with(recipient).with(csrf()))
        .andExpect(status().isOk());
    org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(3)).untilAsserted(() ->
        assertEquals(4, inbox.getContentAsString().lines().filter("event:changed"::equals).count()));
    assertEquals("event:ready\ndata:1\n\n", messageEvents(unrelated));
    mvc.perform(get("/api/v1/profile/messages").with(recipient))
        .andExpect(jsonPath("$.data.total").value(0)).andExpect(jsonPath("$.data.unread").value(0));
    mvc.perform(get(NAVIGATION).param("clientCode", "web").with(reader))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[?(@.menuId=='system-messages')].parentMenuId", contains("message-management")))
        .andExpect(jsonPath("$.data.items[?(@.menuId=='system-messages')].pageEligible", contains(true)));
  }

  private void checkHistoryDeletion(PlatformDirectoryInstallation installer, TransactionTemplate tx,
                                    String endpoint) throws Exception {
    var admin = user("summer-user");
    var reader = user("user-menu-reader");
    var recipient = jwt().jwt(token -> token.subject("user-menu-reader").claim("summer_identity_source", "local-user"));
    String operations = "/api/v1/platform/authorization/operations";
    String actions = "systemMessages.delete,systemMessages.deleteAll";
    mvc.perform(get(operations).param("actions", actions).with(admin))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.actions['systemMessages.delete']").value(true))
        .andExpect(jsonPath("$.data.actions['systemMessages.deleteAll']").value(true));
    // Simulate an existing installation and verify that a subsequent revocation sticks.
    String unbind = """
        delete from summer_permission_resource where permission_id='system-message-admin-maintain'
        and resource_id in (select resource_id from summer_interface_resource where http_method='DELETE')
        """;
    assertEquals(2, db.update(unbind));
    tx.executeWithoutResult(status -> installer.installMessageAdmin());
    assertEquals(0, db.update(unbind));
    db.update("delete from summer_platform_directory_install where id=51");
    tx.executeWithoutResult(status -> installer.installMessageAdmin());
    assertEquals(32, publication.read().manifestVersion());

    String configPath = "/api/v1/platform/interface-resources/log-action";
    String deleteId = db.queryForObject("""
        select resource_id from summer_interface_resource
        where active=true and normalized_path=? and http_method='DELETE'
        """, String.class, endpoint + "/{id}");
    String payload = json.writeValueAsString(java.util.Map.of("resourceId", deleteId, "action", "删除发送记录", "version", 0));
    mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(configPath)
        .with(admin).with(csrf()).contentType("application/json").content(payload)).andExpect(status().isOk());
    tx.executeWithoutResult(status -> installer.installInterfaceLogActions());

    for (int id = 201; id <= 213; id++) {
      db.update("""
          insert into summer_system_message(id,account_id,title,content,sent_by)
          select ?,id,'Notice','History',? from summer_auth_user where username='user-menu-reader'
          """, id, id == 202 ? null : "summer-user");
    }
    mvc.perform(get(endpoint).param("page", "1").with(admin))
        .andExpect(jsonPath("$.data.total").value(12)).andExpect(jsonPath("$.data.newest").value("213"))
        .andExpect(jsonPath("$.data.items.length()").value(2));
    mvc.perform(delete(endpoint + "/203").with(reader).with(csrf())).andExpect(status().isForbidden());
    mvc.perform(delete(endpoint).param("throughId", "213").with(reader).with(csrf()))
        .andExpect(status().isForbidden());
    mvc.perform(delete(endpoint).with(admin).with(csrf())).andExpect(status().isBadRequest());
    mvc.perform(delete(endpoint).param("throughId", "-1").with(admin).with(csrf()))
        .andExpect(status().isBadRequest());
    mvc.perform(delete(endpoint + "/0").with(admin).with(csrf())).andExpect(status().isBadRequest());
    mvc.perform(delete(endpoint + "/203").with(admin).with(csrf()).header("X-Request-Id", "message-delete"))
        .andExpect(status().isOk());
    assertMessageLog("message-delete", "DELETE " + endpoint + "/{id}", "删除发送记录", 200);
    mvc.perform(delete(endpoint + "/203").with(admin).with(csrf())).andExpect(status().isOk());
    mvc.perform(get(endpoint).param("page", "1").with(admin))
        .andExpect(jsonPath("$.data.total").value(11)).andExpect(jsonPath("$.data.items[0].id").value("201"));
    db.update("""
        insert into summer_system_message(id,account_id,title,content,sent_by)
        select 214,id,'Later','Retained','summer-user' from summer_auth_user where username='user-menu-reader'
        """);
    mvc.perform(delete(endpoint).param("throughId", "213").with(admin).with(csrf())
        .header("X-Request-Id", "message-delete-all")).andExpect(status().isOk());
    assertMessageLog("message-delete-all", "DELETE " + endpoint, "SYSTEM_MESSAGE_DELETE_ALL", 200);
    assertEquals(11, db.queryForObject("""
        select count(*) from summer_system_message m join summer_op_log l on l.event_id=m.history_delete_log_id
        where l.request_id='message-delete-all' and m.id between 201 and 213
        """, Integer.class));
    assertEquals("message-delete", db.queryForObject("""
        select l.request_id from summer_system_message m join summer_op_log l on l.event_id=m.history_delete_log_id
        where m.id=203
        """, String.class));
    assertEquals(2, db.queryForObject("""
        select count(*) from summer_system_message where id in (202,214) and history_delete_log_id is null
        """, Integer.class));
    mvc.perform(get(endpoint).with(admin)).andExpect(jsonPath("$.data.total").value(1))
        .andExpect(jsonPath("$.data.items[0].id").value("214"));
    mvc.perform(get("/api/v1/profile/messages").with(recipient)).andExpect(jsonPath("$.data.unread").value(14));
    assertEquals(1, db.queryForObject(
        "select count(*) from summer_system_message where id=202 and history_deleted_at is null", Integer.class));
    // Roll back the business write when the linked log cannot be inserted.
    db.execute("alter table summer_op_log add constraint reject_test_log check (request_id <> 'reject-log' or result='FAILURE')");
    try {
      mvc.perform(delete(endpoint + "/214").with(admin).with(csrf()).header("X-Request-Id", "reject-log"))
          .andExpect(status().is5xxServerError());
      assertEquals(1, db.queryForObject("""
          select count(*) from summer_system_message where id=214 and history_deleted_at is null
          and history_delete_log_id is null
          """, Integer.class));
      assertEquals("FAILURE", db.queryForObject("select result from summer_op_log where request_id='reject-log'", String.class));
    } finally {
      db.execute("alter table summer_op_log drop constraint reject_test_log");
    }
    db.update("delete from summer_system_message where id between 201 and 214");
  }

  // The heartbeat is independent of delivery. Keep all payloads and every named event in these assertions.
  private static String messageEvents(org.springframework.mock.web.MockHttpServletResponse response) throws Exception {
    return response.getContentAsString().replace(":keepalive\n\n", "");
  }

  private void assertMessageLog(String requestId, String resource, String action, int status) {
    var row = db.queryForMap("""
        select tenant_id, principal, resource, action, result, detail_json,table_name,field_name,service_name,server_ip,server_port
        from summer_op_log where request_id=?
        """, requestId);
    assertEquals("platform", row.get("tenant_id"));
    assertEquals("summer-user", row.get("principal"));
    assertEquals(resource, row.get("resource"));
    assertEquals(action, row.get("action"));
    assertEquals("summer-manage-server", row.get("service_name"));
    assertTrue(row.get("server_ip") instanceof String ip && !ip.isBlank());
    assertTrue(((Number) row.get("server_port")).intValue() > 0);
    assertEquals("summer_system_message", row.get("table_name"));
    assertEquals(resource.startsWith("POST ") ? "send_log_id" : "history_delete_log_id", row.get("field_name"));
    assertEquals(status == 200 ? "SUCCESS" : "FAILURE", row.get("result"));
    var detail = json.readTree((String) row.get("detail_json"));
    var fields = new java.util.HashSet<>(java.util.Set.of("status", "durationMs", "returnCode", "recoveryAction"));
    if (status == 400) {
      fields.add("messageKey");
      assertEquals("SUMMER_INVALID_ARGUMENT", detail.get("messageKey").asString());
    }
    assertEquals(fields, detail.propertyNames());
    assertEquals(status == 200 ? 10000 : 10003, detail.get("returnCode").asInt());
    assertEquals(status == 200 ? "NONE" : "CORRECT_INPUT", detail.get("recoveryAction").asString());
    assertEquals(status, detail.get("status").asInt());
    assertTrue(detail.get("durationMs").asLong() >= 0);
  }

  private org.springframework.mock.web.MockHttpSession inboxSession(String username) {
    var session = new org.springframework.mock.web.MockHttpSession();
    var token = org.springframework.security.oauth2.jwt.Jwt.withTokenValue("test")
        .header("alg", "none").subject(username).claim("summer_identity_source", "local-user")
        .expiresAt(java.time.Instant.now().plusSeconds(300)).build();
    var actor = new org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken(
        token, java.util.List.of());
    session.setAttribute("SPRING_SECURITY_CONTEXT", new org.springframework.security.core.context.SecurityContextImpl(actor));
    return session;
  }

  private void createInbox() {
    db.execute("""
        create table if not exists summer_system_message(
        id bigint auto_increment primary key,account_id bigint,title varchar(160),content text,
        created_at timestamp default current_timestamp,read_at timestamp null,
        cleared_at timestamp null,sent_by varchar(128),history_deleted_at timestamp null,
        send_log_id varchar(36),history_delete_log_id varchar(36),
        agent_tenant_id varchar(64),agent_session_id varchar(36),agent_thread_id varchar(36))
        """);
  }
}
