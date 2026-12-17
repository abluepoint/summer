package com.abluepoint.summer.sample.identity;

import com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture;
import com.abluepoint.summer.sample.authorization.infrastructure.permission.PlatformDirectoryInstallation;
import com.abluepoint.summer.sample.runtimeconnection.ProjectFileGrants;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:families;MODE=MySQL;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import(CurrentManagedAuthorizationTestFixture.class)
class FamilyHttpTest extends IdentityHttpSupport {
    @Autowired AuthUserService users;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ProjectFileGrants files;
    private static final String PROFILE = "/api/v1/profile/families";

    @BeforeEach void install() throws java.io.IOException {
        // The shared identity fixture leaves legacy role cleanup to V12.
        String schema = new org.springframework.core.io.ClassPathResource(
                "db/fixtures/mysql/V12__authorization_roles_and_bindings.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        int join = schema.indexOf("CREATE TABLE summer_authorization_role_capability (");
        identityDb.execute(schema.substring(join, schema.indexOf(';', join))
                .replace("CREATE TABLE ", "CREATE TABLE IF NOT EXISTS "));
        identityDb.execute("create table if not exists summer_platform_directory_install(id int primary key)");
        var installer = identityBeans.createBean(PlatformDirectoryInstallation.class);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> installer.installFamilyManagement());
    }

    private String request(MockHttpServletRequestBuilder req, String token, int expected) throws Exception {
        var result = mvc.perform(req.header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().is(expected)).andReturn();
        return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private String create(String token, String key) throws Exception {
        return JsonPath.read(request(post(PROFILE).header("Idempotency-Key", key)
                .content("{\"name\":\"小家\"}"), token, 200), "$.data.tenantId");
    }

    private void change(String token, String path, long version, String action, String value, int status) throws Exception {
        var input = new java.util.HashMap<String,Object>(Map.of("version", version,"action",action));
        if (value != null) input.put("value", value);
        request(post(path).header("Idempotency-Key", UUID.randomUUID().toString())
                .content(new tools.jackson.databind.ObjectMapper().writeValueAsString(input)), token, status);
    }

    @Test void expiredAndRevokedInvitationsCannotEnrollAndLeavingClearsTheRole() throws Exception {
        String owner = bootstrapLogin();
        String tenant = create(owner, UUID.randomUUID().toString());
        String url = "/api/v1/tenants/" + tenant + "/family";
        String name = "guest-" + UUID.randomUUID(), password = UUID.randomUUID().toString();
        users.create(name, password);
        String guest = login(name, password, "openid profile enterprise.roles.read enterprise.roles.write");
        String accept = "{\"decision\":\"ACCEPT\"}";
        String prefix = "/api/v1/profile/family-invitations/";
        change(owner, url + "/manage", 1, "INVITE", name, 200);
        String first = JsonPath.read(request(get(PROFILE), guest, 200), "$.data.invitations[0].id");
        change(owner, url + "/manage", 2, "REVOKE", first, 200);
        request(post(prefix + first).content(accept), guest, 409);
        change(owner, url + "/manage", 3, "INVITE", name, 200);
        String second = JsonPath.read(request(get(PROFILE), guest, 200), "$.data.invitations[0].id");
        identityDb.update("update summer_family_invitation set expires_at=created_at where invitation_id=?", second);
        request(post(prefix + second).content(accept), guest, 409);
        request(get(url), guest, 403);
        change(owner, url + "/manage", 4, "INVITE", name, 200);
        String third = JsonPath.read(request(get(PROFILE), guest, 200), "$.data.invitations[0].id");
        request(post(prefix + third).content(accept), guest, 200);
        String member = JsonPath.read(request(get(url), guest, 200), "$.data.selfId");
        change(owner, url + "/owner", 6, "PROMOTE", member, 200);
        change(owner, url + "/manage", 7, "REMOVE", member, 200);
        request(get(url), guest, 403);
        change(owner, url + "/manage", 8, "INVITE", name, 200);
        String fourth = JsonPath.read(request(get(PROFILE), guest, 200), "$.data.invitations[0].id");
        request(post(prefix + fourth).content(accept), guest, 200);
        change(guest, url + "/manage", 10, "RENAME", "不能改", 403);
        change(owner, url + "/owner", 10, "DISSOLVE", null, 200);
    }

    @Test void inviteTransferLeaveAndDissolveKeepOldEnterpriseAndIsolateOtherCustomers() throws Exception {
        String owner = bootstrapLogin(), key = UUID.randomUUID().toString();
        String id = create(owner, key);
        assertThat(create(owner, key)).isEqualTo(id);
        String url = "/api/v1/tenants/" + id + "/family";
        String legacy = "/api/v1/enterprises/" + id;
        String username = "family-" + UUID.randomUUID(), password = UUID.randomUUID().toString();
        users.create(username, password);
        String scopes = "openid profile enterprise.roles.read enterprise.roles.write";
        String guest = login(username, password, scopes);
        request(get(url), guest, 403);
        request(get(url).header("X-Tenant-Id","ent-acme"), owner, 403);
        request(get("/api/v1/tenants/ent-acme/family"), owner, 403);
        request(get(legacy + "/user-roster"), owner, 403);
        request(get(legacy + "/roles"), owner, 403);
        request(get("/api/v1/enterprises/ent-acme/authorization/navigation"), owner, 200);
        assertThat(request(get(legacy + "/authorization/navigation"), owner, 200))
                .contains("family/members", "family/information").doesNotContain("enterprise/users");
        assertThat(files.options(null, new TestingAuthenticationToken(username,null,"USER")).enterprises())
                .extracting(c -> c.id()).doesNotContain(id);
        change(owner, url+"/self",1,"LEAVE",null,409);
        change(owner, url+"/manage",1,"INVITE",username,200);
        change(owner, url+"/manage",1,"RENAME","过期",409);
        String invitation = JsonPath.read(request(get(PROFILE), guest,200),"$.data.invitations[0].id");
        String reply = "/api/v1/profile/family-invitations/" + invitation;
        String accept = "{\"decision\":\"ACCEPT\"}";
        request(post(reply).content(accept), owner,403);
        request(post(reply).content(accept), guest,200);
        request(post(reply).content(accept), guest,200);
        guest = login(username, password, scopes);
        String session = request(get("/api/v1/session"),guest,200);
        assertThat(session).contains("FAMILY",id);
        assertThat(JsonPath.<List<?>>read(session,"$.data.enterpriseMemberships")).isEmpty();
        String member = JsonPath.read(request(get(url), guest,200),"$.data.selfId");
        change(guest,url+"/manage",3,"RENAME","不能改",403);
        change(guest,url+"/self",3,"PROMOTE",member,403);
        change(owner,url+"/owner",3,"PROMOTE",member,200);
        change(guest,url+"/manage",4,"RENAME","我们的家",200);
        change(guest,url+"/owner",5,"DISSOLVE",null,403);
        change(owner,url+"/owner",5,"TRANSFER",member,200);
        change(guest,url+"/self",6,"ACCEPT_TRANSFER",null,200);
        change(owner,url+"/owner",7,"DISSOLVE",null,403);
        change(owner,url+"/self",7,"LEAVE",null,200);
        request(get(url),owner,403);
        change(guest,url+"/owner",8,"DISSOLVE",null,200);
        request(get(url),guest,403);
        request(get(legacy+"/authorization/navigation"),guest,403);
        request(get("/api/v1/enterprises/ent-acme/authorization/navigation"),owner,200);
    }

    private static final String ADMIN = "/api/v1/platform/family-information";
    private static final String GROUPS = "/api/v1/platform/family-user-groups";
    private static final String ROLES = "/api/v1/platform/family/roles";

    private String save(MockHttpServletRequestBuilder req, String token, Object input, long version, int expected)
            throws Exception {
        return request(req.header("Idempotency-Key", UUID.randomUUID().toString())
                .header("If-Match", "\"" + version + "\"")
                .content(new tools.jackson.databind.ObjectMapper().writeValueAsString(input)), token, expected);
    }

    private long revision() {
        return identityDb.queryForObject("select revision from summer_authorization_domain where domain_key='PLATFORM:platform'", Long.class);
    }

    @Test void platformManagesFamiliesWithoutBecomingAMember() throws Exception {
        String admin = bootstrapLogin();
        String owner = "creator-" + UUID.randomUUID(), password = UUID.randomUUID().toString();
        users.create(owner, password);
        String scopes = "openid profile enterprise.roles.read enterprise.roles.write platform.capabilities.read platform.capabilities.write";
        String guest = login(owner, password, scopes);
        String nav = "/api/v1/platform/authorization/navigation";
        assertThat(request(get(nav), guest, 200)).contains("family/information")
                .doesNotContain("family/members", "platform/family-information", "platform/family-roles");
        assertThat(request(get(nav), admin, 200)).contains("platform/family-information", "family-user-management",
                "platform/family-user-groups", "platform/family-roles");
        for (String url : List.of(ADMIN, ROLES, GROUPS, ADMIN + "/candidates?q=foo"))
            request(get(url), guest, 403);
        String id = JsonPath.read(save(post(ADMIN), admin, Map.of("owner",owner,"name","家"), 0,200), "$.data.tenantId");
        String url = "/api/v1/tenants/" + id + "/family";
        request(get(url), admin, 403);
        assertThat(request(get(ADMIN), admin, 200)).contains(owner);
        String first = JsonPath.read(request(get(url),guest,200),"$.data.selfId");
        request(get(ADMIN + "/ent-acme/members"),admin,403);
        save(put(ADMIN + "/" + id), admin, Map.of("version",1,"name","新家","status","DISABLED"),1,200);
        request(get(url), guest, 403);
        save(put(ADMIN + "/" + id), admin, Map.of("version",1,"name","重放","status","ACTIVE"),1,409);
        save(put(ADMIN + "/" + id), admin, Map.of("version",2,"name","新家","status","ACTIVE"),2,200);
        assertThat(request(get(url),guest,200)).contains("新家");
        String other = "account-" + UUID.randomUUID();
        users.create(other, password);
        String next = login(other, password, scopes);
        change(guest,url+"/manage",3,"INVITE",other,200);
        String invitation = JsonPath.read(request(get(PROFILE), next,200),"$.data.invitations[0].id");
        request(post("/api/v1/profile/family-invitations/"+invitation).content("{\"decision\":\"ACCEPT\"}"), next,200);
        String recipient = JsonPath.read(request(get(url),next,200),"$.data.selfId");
        String ownerUrl = ADMIN + "/" + id + "/owner";
        save(put(ownerUrl),admin, Map.of("memberId",first,"version",5),5,409);
        save(put(ownerUrl),admin, Map.of("memberId","foreign","version",5),5,409);
        save(put(ownerUrl),guest, Map.of("memberId",recipient,"version",5),5,403);
        save(put(ownerUrl),admin, Map.of("memberId",recipient,"version",5),5,200);
        assertThat(request(get(ADMIN+"/"+id+"/members"),admin,200)).contains(owner,other);
        change(guest,url+"/owner",6,"DISSOLVE",null,403);
        change(next,url+"/owner",6,"DISSOLVE",null,200);
    }

    @Autowired com.abluepoint.summer.sample.authorization.application.permission.ManagedPermissionAccess grants;

    @Test void defaultFamilyRolesFollowOnlyCurrentFamilyMembers() throws Exception {
        String token = bootstrapLogin();
        String home = create(token, UUID.randomUUID().toString());
        String username = properties.getAuthorizationServer().getUser().getUsername();
        var actor = new TestingAuthenticationToken(username,null,"USER");
        String role = JsonPath.read(save(post(ROLES),token,Map.of("name","家庭组角色","code","family-test"),0,200),"$.data.roleId");
        request(get("/api/v1/platform/roles/"+role),token,404);
        var installer = identityBeans.createBean(PlatformDirectoryInstallation.class);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> installer.installEnterpriseManagement());
        String runtime = "/api/v1/enterprises/" + home + "/runtime-connections";
        String navigation = "/api/v1/enterprises/" + home + "/authorization/navigation";
        request(get(runtime), token, 403);
        String permission = "tenant-agent-runtimes-view";
        save(put(ROLES+"/"+role+"/permissions"),token,Map.of("permissions",List.of(Map.of("permissionId",permission))),1,200);
        String platformRole = identityDb.queryForObject("select role_id from summer_authorization_role where code='PLATFORM:permission-administrator'",String.class);
        save(post(GROUPS),token,Map.of("name","无效角色","roles",List.of(Map.of("roleId",platformRole))),revision(),400);
        String group = JsonPath.read(save(post(GROUPS),token,Map.of("name","默认组","defaultGroup",true,
                "roles", List.of(Map.of("roleId",role))),revision(),200),"$.data.id");
        var family = com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain.tenant(home);
        var platform = com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain.platform();
        var company = com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain.tenant("ent-acme");
        assertThat(grants.permissions(family,actor)).extracting(p->p.get("role_id")).contains(role);
        assertThat(request(get(navigation), token, 200)).contains("agent-management");
        // The original login lacks the runtime OAuth scope. Role inheritance cannot replace it.
        request(get(runtime), token, 403);
        var client = identityClients.findByClientId("summer-ui");
        identityClients.save(org.springframework.security.oauth2.server.authorization.client.RegisteredClient.from(client)
                .scope("enterprise.agent-runtimes.read").build());
        String scoped = login(username, properties.getAuthorizationServer().getUser().getPassword(),
                "openid profile enterprise.agent-runtimes.read");
        request(get(runtime), scoped, 200);
        request(get("/api/v1/enterprises/" + home + "/user-roster"), token, 403);
        for (var d : List.of(platform, company))
            assertThat(grants.permissions(d,actor)).extracting(p->p.get("role_id")).doesNotContain(role);
        save(patch(ROLES+"/"+role),token,Map.of("status","DISABLED"),2,200);
        assertThat(grants.permissions(family,actor)).extracting(p->p.get("role_id")).doesNotContain(role);
        request(get(runtime), scoped, 403);
        assertThat(request(get(navigation), token, 200)).doesNotContain("agent-management");
        save(patch(ROLES+"/"+role),token,Map.of("status","ACTIVE"),3,200);
        request(get(runtime), scoped, 200);
        save(put(GROUPS+"/"+group),token,Map.of("operation","DETAILS","name","默认组","defaultGroup",false),revision(),200);
        assertThat(grants.permissions(family,actor)).extracting(p->p.get("role_id")).doesNotContain(role);
        save(delete(GROUPS+"/"+group),token,Map.of(),revision(),200);
        save(delete(ROLES+"/"+role),token,Map.of(),4,200);
        change(token,"/api/v1/tenants/"+home+"/family/owner",1,"DISSOLVE",null,200);
    }
}
