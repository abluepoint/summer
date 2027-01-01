package com.abluepoint.summer.sample.authorization.api.permission;

import com.abluepoint.summer.sample.persistence.JpaQueries;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture;
import com.abluepoint.summer.sample.authorization.application.permission.*;
import com.abluepoint.summer.sample.authorization.infrastructure.permission.*;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = "spring.application.name=enterprise-user-group-test")
@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
@Import(CurrentManagedAuthorizationTestFixture.class)
class EnterpriseUserGroupHttpTest {
  static final String ROOT = "/api/v1/enterprises/ent-acme";
  static final String GROUPS = ROOT + "/user-groups";
  static final String ADMIN = "summer-user";
  static final Domain TENANT = Domain.tenant("ent-acme");
  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate db;
  @Autowired JpaQueries queries;
  @Autowired CurrentManagedAuthorizationTestFixture fixture;
  @Autowired ManagedInterfaceResources resources;
  @Autowired PermissionResourceAssociations associations;
  @Autowired MenuPublicationState publication;
  @Autowired PlatformTransactionManager transactions;

  long version() {
    return db.queryForObject("select revision from summer_authorization_domain where domain_key=?", Long.class, TENANT.key());
  }

  void write(MockHttpServletRequestBuilder request, String body, long version, int expected) throws Exception {
    mvc.perform(request.with(user(ADMIN)).with(csrf()).header("If-Match", "\"" + version + "\"")
        .contentType("application/json").content(body)).andExpect(status().is(expected));
  }

  // Direct fixture SQL must advance the same authorization revision as a managed role edit.
  private void revokeTenantPermission(String permission) {
    new TransactionTemplate(transactions).executeWithoutResult(tx -> {
      assertTrue(db.update("delete from summer_role_platform_permission where domain_key=? and permission_id=?",
          TENANT.key(), permission) > 0);
      assertEquals(1, db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?",
          TENANT.key()));
    });
  }

  @Test
  void enterpriseGroupsPreserveDirectGrantsAndCheckTenantVersionAndActiveMember() throws Exception {
    fixture.activeUser(TENANT, "groups-member");
    var member = db.queryForObject("select member_id from summer_tenant_member where tenant_id=? and subject=?",
        String.class, TENANT.id(), "groups-member");
    var membership = ROOT + "/members/" + member + "/user-groups";
    String adminRole = db.queryForObject("select role_id from summer_permission_user_role where domain_key=? and username=?", String.class, TENANT.key(), ADMIN);
    String platformRole = db.queryForObject("select role_id from summer_permission_user_role where domain_key=? and username=?", String.class, Domain.platform().key(), ADMIN);
    mvc.perform(get(GROUPS).with(user("groups-member"))).andExpect(status().isForbidden());
    long before = version();
    write(post(GROUPS), "{\"name\":\"工程\"}", before, 200);
    String group = db.queryForObject("select id from summer_enterprise_user_group where tenant_id=? and name='工程'", String.class, TENANT.id());
    String path = GROUPS + "/" + group;
    write(post(GROUPS), "{\"name\":\"工程\"}", before, 412);
    write(put(path), "{\"name\":\"研发\",\"description\":\"开发成员\"}", version(), 200);
    write(put(path + "/roles"), "{\"roles\":[{\"roleId\":\"" + platformRole + "\"}]}", version(), 400);
    write(put(path + "/roles"), "{\"roles\":[{\"roleId\":\"" + adminRole + "\"}]}", version(), 200);
    write(put(membership), "{\"groups\":[{\"groupId\":\"" + group + "\"}]}", version(), 200);
    mvc.perform(get(membership).with(user(ADMIN))).andExpect(status().isOk()).andExpect(jsonPath("$.data.groups[0].selected").value(true));
    mvc.perform(get(GROUPS).with(user("groups-member"))).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.groups[0].roles[0]").value(adminRole));
    mvc.perform(get("/api/v1/platform/roles").with(user("groups-member"))).andExpect(status().isForbidden());
    mvc.perform(get("/api/v1/enterprises/another-enterprise/user-groups").with(user(ADMIN))).andExpect(status().isForbidden());
    db.update("insert into summer_enterprise_user_group(id,tenant_id,name,description) values ('foreign-group','another-enterprise','研发','')");
    write(put(GROUPS + "/foreign-group"), "{\"name\":\"其他\"}", version(), 404);
    write(put(membership), "{\"groups\":[{\"groupId\":\"foreign-group\"}]}", version(), 400);
    db.update("update summer_tenant_member set status='DISABLED' where tenant_id=? and member_id=?", TENANT.id(), member);
    mvc.perform(get(GROUPS).with(user("groups-member"))).andExpect(status().isForbidden());
    db.update("update summer_tenant_member set status='ACTIVE' where tenant_id=? and member_id=?", TENANT.id(), member);
    write(put(membership), "{}", version(), 200);
    mvc.perform(get(GROUPS).with(user("groups-member"))).andExpect(status().isForbidden());
    write(delete(path), "", version(), 200);
    assertEquals(0, db.queryForObject("select count(*) from summer_enterprise_group_role where group_id=?", Integer.class, group));
    mvc.perform(get(GROUPS).with(user(ADMIN))).andExpect(status().isOk()).andExpect(jsonPath("$.data.groups").isEmpty());
  }

  @Test
  void completeDepartmentAssignmentReadsRequireCurrentOrganizationManagement() throws Exception {
    String subject = "department-reader";
    String path = ROOT + "/members/member-alice/org-assignments";
    var delegated = new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_enterprise.organization.write");
    fixture.grantHandlers(TENANT, subject, (handler, pattern, method) ->
        method.equals("GET") && pattern.endsWith("/members/{memberId}/org-assignments"));
    mvc.perform(get(path).with(user(subject).authorities(delegated))).andExpect(status().isForbidden());
    mvc.perform(get(path).with(user(ADMIN).authorities(delegated))).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.updatedMemberIds[0]").value("member-alice"));
  }

  @Test
  void enterpriseRosterRemovalCleansOnlyThisEnterpriseAndAllowsRejoining() throws Exception {
    String name = "parity-roster-member";
    fixture.activeUser(TENANT, name);
    var memberId = db.queryForObject("select member_id from summer_tenant_member where tenant_id=? and subject=?",String.class,TENANT.id(),name);
    String dept = ROOT + "/departments/org-engineering/members/" + name;
    write(put(dept), "{\"action\":\"JOIN\"}", version(), 200);
    write(put(dept), "{\"action\":\"LEADER\"}", version(), 200);
    String roster = ROOT + "/user-roster";
    mvc.perform(get(roster).with(user(name))).andExpect(status().isForbidden());
    mvc.perform(get("/api/v1/enterprises/foreign/user-roster").with(user(ADMIN))).andExpect(status().isForbidden());
    long before = version();
    write(delete(roster+"/"+name),"",before,200);
    write(delete(roster+"/"+name),"",before,412);
    assertEquals(0,db.queryForObject("select count(*) from summer_organization_membership where tenant_id=? and member_id=?",Integer.class,TENANT.id(),memberId));
    assertEquals(0,db.queryForObject("select count(*) from summer_organization_unit where tenant_id=? and leader_member_id=?",Integer.class,TENANT.id(),memberId));
    assertEquals("RESIGNED",db.queryForObject("select status from summer_tenant_member where tenant_id=? and subject=?",String.class,TENANT.id(),name));
    mvc.perform(get(roster+"/candidates").param("q",name).with(user(ADMIN))).andExpect(status().isOk()).andExpect(jsonPath("$.data[0].username").value(name));
    write(post(roster),"{\"username\":\""+name+"\"}",version(),200);
    assertEquals(memberId,db.queryForObject("select member_id from summer_tenant_member where tenant_id=? and subject=? and status='ACTIVE'",String.class,TENANT.id(),name));
  }

  @Test
  void departmentPrimaryTransferAndLeaderUseOneVersionAndLeaveOtherMembershipsIntact() throws Exception {
    String name="parity-staff-member";
    fixture.activeUser(TENANT,name);
    String dept=ROOT+"/departments/", tail="/members/"+name;
    write(put(dept+"org-engineering"+tail),"{\"action\":\"JOIN\"}",version(),200);
    write(put(dept+"org-operations"+tail),"{\"action\":\"JOIN\"}",version(),200);
    long before=version();
    write(put(dept+"org-operations"+tail),"{\"action\":\"PRIMARY\"}",before,200);
    write(put(dept+"org-operations"+tail),"{\"action\":\"LEADER\"}",before,412);
    write(put(dept+"org-operations"+tail),"{\"action\":\"LEADER\"}",version(),200);
    write(put(dept+"org-operations"+tail),"{\"action\":\"TRANSFER\",\"newPrimaryId\":\"org-engineering\"}",version(),200);
    mvc.perform(get(ROOT+"/departments").with(user(ADMIN))).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.memberships[?(@.username == 'parity-staff-member')].departmentId",org.hamcrest.Matchers.contains("org-engineering")))
        .andExpect(jsonPath("$.data.memberships[?(@.username == 'parity-staff-member')].primary",org.hamcrest.Matchers.contains(true)));
    mvc.perform(get(ROOT+"/departments").with(user(name))).andExpect(status().isForbidden());
  }

  @Test
  void specifiedDepartmentGrantRestrictsTheTreeAndBothEndsOfATransfer() throws Exception {
    String actor="parity-limited", target="parity-target";
    String role=fixture.grantHandlers(TENANT,actor,(handler,path,method)->
        handler.getBeanType().getSimpleName().equals("EnterpriseDepartmentController") &&
        (path.endsWith("/departments") && method.equals("GET") || path.endsWith("/members/{username}") && method.equals("PUT")));
    String permission="parity-limited-departments";
    db.update("insert into summer_permission_identity values (?,?,?,'DATA')",TENANT.key(),permission,permission);
    db.update("insert into summer_permission values (?,?,?,?,null,'DATA','AUTHORIZED',?,'ACTIVE',1)",TENANT.key(),permission,permission,permission,role);
    db.update("insert into summer_permission_data_scope(domain_key,permission_id,scope_preset) values (?,?,'SPECIFIED_DEPARTMENTS')",TENANT.key(),permission);
    db.update("insert into summer_permission_data_interface(domain_key,permission_id,interface_permission_id) values (?,?,?)",TENANT.key(),permission,role);
    db.update("insert into summer_permission_selected_department(domain_key,permission_id,department_id) values (?,?,?)",TENANT.key(),permission,"org-engineering");
    db.update("insert into summer_role_permission values (?,?,?)",TENANT.key(),role,permission);
    fixture.activeUser(TENANT,target);
    String route=ROOT+"/departments/org-engineering/members/"+target;
    mvc.perform(get(ROOT+"/departments").with(user(actor))).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.departments[*].id",org.hamcrest.Matchers.contains("org-engineering")));
    mvc.perform(put(route).with(user(actor)).with(csrf()).header("If-Match","\""+version()+"\"")
        .contentType("application/json").content("{\"action\":\"JOIN\"}")).andExpect(status().isOk());
    mvc.perform(put(route).with(user(actor)).with(csrf()).header("If-Match","\""+version()+"\"")
        .contentType("application/json").content("{\"action\":\"TRANSFER\",\"newPrimaryId\":\"org-operations\"}")).andExpect(status().isForbidden());
  }

  @Test
  void existingCatalogMovesOnceAndPreservesRevocation() throws Exception {
    db.execute("create table if not exists summer_platform_directory_install(id int primary key)");
    var installer = new PlatformDirectoryInstallation(queries, resources, associations, publication);
    var tx = new TransactionTemplate(transactions);
    tx.executeWithoutResult(s -> installer.installEnterpriseManagement());
    mvc.perform(get(ROOT + "/authorization/navigation").with(user(ADMIN))).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[?(@.parentMenuId == 'enterprise-management')].menuId",
            org.hamcrest.Matchers.containsInAnyOrder("enterprise/information", "enterprise/users", "organization", "enterprise/user-groups", "roles")))
        .andExpect(jsonPath("$.data.items[?(@.menuId == 'agent-management-directory' && @.clientCode == 'web-business'"
                + " && @.navOnly == true && @.pageEligible == false)].titleKey", org.hamcrest.Matchers.contains("智能体")))
        .andExpect(jsonPath("$.data.items[?(@.parentMenuId == 'agent-management-directory' && @.clientCode == 'web-business'"
                + " && @.pageEligible == true && @.navOnly == false)].titleKey",
            org.hamcrest.Matchers.contains("智能体会话", "运行时管理")))
        .andExpect(jsonPath("$.data.items[?(@.menuId == 'enterprise/agents')]").isEmpty());
    mvc.perform(get(ROOT + "/runtime-connections").with(user(ADMIN))).andExpect(status().isOk());
    db.update("delete from summer_permission_resource where domain_key=? and resource_type='MENU' and resource_id='enterprise/users'", TENANT.key());
    revokeTenantPermission("tenant-agent-runtimes-view");
    mvc.perform(get(ROOT + "/authorization/navigation").with(user(ADMIN))).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[?(@.parentMenuId == 'agent-management-directory')].menuId",
            org.hamcrest.Matchers.contains("agent-execution")));
    mvc.perform(get(ROOT + "/runtime-connections").with(user(ADMIN))).andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value(20001))
        .andExpect(jsonPath("$.data.error.recoveryAction").value("CONTACT_ADMIN"));
    mvc.perform(get(ROOT + "/agent-executions").with(user(ADMIN))).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.available").value(false));
    mvc.perform(get(ROOT + "/agent-executions/concurrency").with(user(ADMIN))).andExpect(status().isOk())
        .andExpect(jsonPath("$.data").isEmpty());
    String id = java.util.UUID.randomUUID().toString();
    String models = ROOT + "/agent-executions/runtimes/" + id + "/models";
    String limits = ROOT + "/agent-executions/rate-limits";
    mvc.perform(get(limits).with(user(ADMIN))).andExpect(status().isNotFound());
    mvc.perform(get(limits).param("runtimeId", id).with(user(ADMIN))).andExpect(status().isNotFound());
    mvc.perform(get(limits).param("runtimeId", "bad").with(user(ADMIN))).andExpect(status().isBadRequest());
    mvc.perform(get(limits).param("threadId", id).with(user(ADMIN))).andExpect(status().isBadRequest());
    mvc.perform(get(models).with(user(ADMIN))).andExpect(status().isNotFound());
    mvc.perform(get(models).param("cwd", "/other").with(user(ADMIN))).andExpect(status().isBadRequest());
    mvc.perform(get(ROOT + "/agent-executions/runtimes/bad/models").with(user(ADMIN))).andExpect(status().isBadRequest());
    String branch = ROOT + "/agent-executions/" + id + "/branches/";
    mvc.perform(post(branch + id).with(user(ADMIN)).with(csrf())).andExpect(status().isNotFound());
    mvc.perform(post(branch + "bad").with(user(ADMIN)).with(csrf())).andExpect(status().isBadRequest());
    mvc.perform(post(branch + id).param("cwd", "/other").with(user(ADMIN)).with(csrf())).andExpect(status().isBadRequest());
    String turn = ROOT + "/agent-executions/" + id + "/turns/" + id;
    mvc.perform(get(turn + "/updates").with(user(ADMIN)).param("revision", "-1")).andExpect(status().isBadRequest());
    String project = ROOT + "/agent-executions/projects/" + id;
    String readState = ROOT + "/agent-executions/" + id + "/read-state";
    mvc.perform(put(project + "/pin").with(user(ADMIN)).with(csrf()).contentType("application/json")
        .content("{\"pinned\":true}")).andExpect(status().isNotFound());
    mvc.perform(put(project + "/pin").with(user(ADMIN)).with(csrf()).contentType("application/json")
        .content("{}")).andExpect(status().isBadRequest());
    mvc.perform(put(readState).with(user(ADMIN)).with(csrf()).contentType("application/json")
        .content("{\"expectedRevision\":\"v1\"}")).andExpect(status().isNotFound());
    mvc.perform(put(readState).with(user(ADMIN)).with(csrf()).contentType("application/json")
        .content("{\"expectedRevision\":\" \"}")).andExpect(status().isBadRequest());
    mvc.perform(get(project + "/files").with(user(ADMIN))).andExpect(status().isNotFound());
    mvc.perform(get(project + "/files/mapping").with(user(ADMIN))).andExpect(status().isNotFound());
    mvc.perform(get(project + "/files").with(user(ADMIN)).param("root", "/tmp")).andExpect(status().isBadRequest());
    mvc.perform(get(project + "/files/read").param("key", "a.txt").param("offset", "-1").with(user(ADMIN)))
        .andExpect(status().isBadRequest());
    mvc.perform(get(project + "/files/preview").param("key", "a.txt").with(user(ADMIN))).andExpect(status().isNotFound());
    String fields = """
        {"name":"项目","runtimeId":"%s","localDirectory":"/work","repositoryId":"%s","repositoryDirectory":"","version":0}
        """.formatted(id, id);
    mvc.perform(put(project).with(user(ADMIN)).with(csrf()).contentType("application/json")
        .content(fields)).andExpect(status().isConflict());
    mvc.perform(delete(project).param("version", "1").with(user(ADMIN)).with(csrf())).andExpect(status().isNotFound());
    mvc.perform(get(ROOT + "/agent-executions/projects/folders").with(user(ADMIN))
        .param("runtimeId", id).param("localDirectory", "/work")).andExpect(status().isConflict());
    mvc.perform(get(ROOT + "/agent-executions/projects/folders").with(user(ADMIN))
        .param("runtimeId", id).param("projectCatalog", "true")).andExpect(status().isConflict());
    mvc.perform(get(ROOT + "/agent-executions/projects/folders").with(user(ADMIN))
        .param("runtimeId", id)).andExpect(status().isBadRequest());
    mvc.perform(get(ROOT + "/agent-executions/projects/folders").with(user(ADMIN))
        .param("runtimeId", id).param("projectCatalog", "true").param("localDirectory", "/work"))
        .andExpect(status().isBadRequest());
    mvc.perform(get(ROOT + "/agent-executions/projects/folders").with(user(ADMIN))
        .param("runtimeId", id).param("projectCatalog", "invalid")).andExpect(status().isBadRequest());
    mvc.perform(get(turn + "/document").param("offset", "0").with(user(ADMIN))).andExpect(status().isNotFound());
    String image = turn + "/images/exec-" + id;
    String projectImage = project + "/sessions/" + id + "/turns/" + id + "/images/exec-" + id;
    mvc.perform(get(image).with(user(ADMIN))).andExpect(status().isNotFound());
    mvc.perform(get(projectImage).with(user(ADMIN))).andExpect(status().isNotFound());
    mvc.perform(get(image).param("path", "/tmp/photo.png").with(user(ADMIN))).andExpect(status().isBadRequest());
    mvc.perform(get(image + ".png").with(user(ADMIN))).andExpect(status().isBadRequest());
    mvc.perform(post(turn + "/suggestion").with(user(ADMIN)).with(csrf())).andExpect(status().isNotFound());
    mvc.perform(post(turn).with(user(ADMIN)).with(csrf()).contentType("application/json")
        .content("{\"prompt\":\"  \"}")).andExpect(status().isBadRequest());
    mvc.perform(post(turn).with(user(ADMIN)).with(csrf()).contentType("application/json")
        .content("{\"prompt\":\"检查项目\"}")).andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.data.error.message").value("当前企业尚未配置执行工作区"));
    // Upgrade from the detail handlers without stepsTurnId, with the project detail grant revoked.
    String detailPattern = "/api/v1/enterprises/{enterpriseId}/agent-executions/{chatId}";
    String projectDetailPattern = "/api/v1/enterprises/{enterpriseId}/agent-executions/projects/{projectId}/sessions/{chatId}";
    String revokeDetail = """
        delete from summer_permission_resource where permission_id='tenant-agent-execution-run' and resource_id in
          (select resource_id from summer_interface_resource where active=true and normalized_path=? and http_method='GET')
        """;
    assertEquals(1, db.update(revokeDetail, projectDetailPattern));
    assertEquals(2, db.update("""
        update summer_interface_resource set handler_hash='before-steps', handler_provenance=replace(handler_provenance,
          ',java.util.UUID,org.springframework.security.core.Authentication)',',org.springframework.security.core.Authentication)')
        where active=true and http_method='GET' and normalized_path in (?,?)
        """, detailPattern, projectDetailPattern));
    db.update("delete from summer_platform_directory_install where id=45");
    resources.scan();
    String detail = ROOT + "/agent-executions/" + id;
    mvc.perform(get(detail).with(user(ADMIN))).andExpect(status().isForbidden());
    tx.executeWithoutResult(s -> installer.installEnterpriseManagement());
    mvc.perform(get(detail).param("stepsTurnId", id).with(user(ADMIN))).andExpect(status().isNotFound());
    mvc.perform(get(project + "/sessions/" + id).with(user(ADMIN))).andExpect(status().isForbidden());
    mvc.perform(get(projectImage).with(user(ADMIN))).andExpect(status().isForbidden());
    mvc.perform(put(readState).with(user(ADMIN)).with(csrf()).contentType("application/json")
        .content("{\"expectedRevision\":\"v1\",\"projectId\":\"" + id + "\"}")).andExpect(status().isForbidden());
    assertEquals(1, db.update(revokeDetail, detailPattern));
    assertEquals(1, db.update(revokeDetail, "/api/v1/enterprises/{enterpriseId}/agent-executions/rate-limits"));
    tx.executeWithoutResult(s -> installer.installEnterpriseManagement());
    mvc.perform(get(limits).with(user(ADMIN))).andExpect(status().isForbidden());
    mvc.perform(get(detail).with(user(ADMIN))).andExpect(status().isForbidden());
    revokeTenantPermission("tenant-agent-execution-run");
    tx.executeWithoutResult(s -> installer.installEnterpriseManagement());
    mvc.perform(get(ROOT + "/authorization/navigation").with(user(ADMIN))).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[?(@.menuId == 'enterprise/users')]").isEmpty())
        .andExpect(jsonPath("$.data.items[?(@.menuId == 'enterprise/agents')]").isEmpty())
        .andExpect(jsonPath("$.data.items[?(@.menuId == 'agent-management')]").isEmpty())
        .andExpect(jsonPath("$.data.items[?(@.menuId == 'agent-execution')]").isEmpty())
        .andExpect(jsonPath("$.data.items[?(@.menuId == 'agent-management-directory')]").isEmpty());
    mvc.perform(get(ROOT + "/agent-executions").with(user(ADMIN))).andExpect(status().isForbidden());
    mvc.perform(get(ROOT + "/agent-executions/concurrency").with(user(ADMIN))).andExpect(status().isForbidden());
    mvc.perform(get(models).with(user(ADMIN))).andExpect(status().isForbidden());
    mvc.perform(get(limits).param("runtimeId", id).with(user(ADMIN))).andExpect(status().isForbidden());
    mvc.perform(get(project + "/files").with(user(ADMIN))).andExpect(status().isForbidden());
    mvc.perform(put(project + "/pin").with(user(ADMIN)).with(csrf()).contentType("application/json")
        .content("{\"pinned\":false}")).andExpect(status().isForbidden());
    mvc.perform(put(readState).with(user(ADMIN)).with(csrf()).contentType("application/json")
        .content("{\"expectedRevision\":\"v1\"}")).andExpect(status().isForbidden());
    mvc.perform(get(image).with(user(ADMIN))).andExpect(status().isForbidden());
    mvc.perform(get(projectImage).with(user(ADMIN))).andExpect(status().isForbidden());
    mvc.perform(put(project).with(user(ADMIN)).with(csrf()).contentType("application/json")
        .content(fields)).andExpect(status().isForbidden());
    mvc.perform(delete(project).param("version", "1").with(user(ADMIN)).with(csrf())).andExpect(status().isForbidden());
    mvc.perform(post(branch + id).with(user(ADMIN)).with(csrf())).andExpect(status().isForbidden());
    mvc.perform(post(turn + "/suggestion").with(user(ADMIN)).with(csrf())).andExpect(status().isForbidden());
  }
}
