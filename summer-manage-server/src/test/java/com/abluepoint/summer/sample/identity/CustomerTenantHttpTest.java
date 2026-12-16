package com.abluepoint.summer.sample.identity;

import com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture;
import com.abluepoint.summer.sample.authorization.application.permission.ManagedPermissionAccess;
import com.abluepoint.summer.sample.enterprise.CustomerTenantDirectory;
import com.abluepoint.summer.sample.enterprise.EnterpriseInformationService;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.TestingAuthenticationToken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:customer-tenants;MODE=MySQL;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import(CurrentManagedAuthorizationTestFixture.class)
class CustomerTenantHttpTest extends IdentityHttpSupport {
    @Autowired AuthUserService users;
    @Autowired CustomerTenantDirectory directory;
    @Autowired EnterpriseInformationService enterprises;
    @Autowired ManagedPermissionAccess permissions;
    @Autowired com.abluepoint.summer.sample.runtimeconnection.ProjectFileGrants fileGrants;

    private List<Map<String, String>> customers(String token) throws Exception {
        var result = mvc.perform(get("/api/v1/session").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8),
                "$.data.customerTenants");
    }

    private void navigation(String id, String token, int expected) throws Exception {
        mvc.perform(get("/api/v1/enterprises/{id}/authorization/navigation", id)
                .param("clientCode", "web").header("Authorization", "Bearer " + token))
                .andExpect(status().is(expected));
    }

    @Test void personalAndEnterpriseCustomersHaveIndependentTenantBoundaries() throws Exception {
        String admin = bootstrapLogin();
        var available = customers(admin);
        assertThat(available).extracting(m -> m.get("customerType")).containsExactly("PERSONAL", "ENTERPRISE");
        assertThat(available.getLast().get("tenantId")).isEqualTo("ent-acme");
        String first = available.getFirst().get("tenantId");
        assertThat(available.getLast().get("customerId")).isNotEqualTo("ent-acme");
        navigation(first, admin, 200);
        navigation("ent-acme", admin, 200);
        String name = "owner-" + UUID.randomUUID(), password = UUID.randomUUID().toString();
        users.create(name, password);
        String token = login(name, password);
        var personal = customers(token);
        assertThat(personal).hasSize(1);
        String id = personal.getFirst().get("tenantId");
        assertThat(personal.getFirst().get("customerId")).isNotBlank().isNotEqualTo(id);
        navigation(personal.getFirst().get("customerId"), token, 403);
        assertThat(id).isNotBlank().isNotEqualTo(first);
        assertThat(personal.getFirst()).containsEntry("customerType", "PERSONAL").containsEntry("displayName", name);
        mvc.perform(get("/api/v1/session").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.data.enterpriseMemberships").isEmpty());
        navigation(id, token, 200);
        var owner = new TestingAuthenticationToken(name, null, "USER");
        assertThat(fileGrants.options(null, owner).enterprises()).extracting(c -> c.id())
                .contains(id, "ent-acme").doesNotContain(first);
        assertThat(fileGrants.options(id, owner).members()).containsExactly(name);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> fileGrants.options(first, owner))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                fileGrants.save("repo", first, "runtime", "project", 0, List.of(), owner))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        navigation(first, token, 403);
        navigation(id, admin, 403);
        navigation("ent-acme", token, 403);
        assertThat(enterprises.list()).extracting(EnterpriseInformationService.Row::enterpriseId).doesNotContain(first, id);
        for (String path : List.of("/information", "/roles", "/members"))
            mvc.perform(get("/api/v1/enterprises/" + first + path).header("Authorization", "Bearer " + admin))
                    .andExpect(status().isForbidden());
        directory.enrollExistingAccounts();
        assertThat(customers(login(name, password))).isEqualTo(personal);
        users.setActive(name, false);
        navigation(id, token, 401);
        users.setActive(name, true);
        assertThat(customers(login(name, password))).isEqualTo(personal);
    }

    @Test void onlyPersonalDefaultRolesFlowIntoThePersonalCustomer() {
        String subject = properties.getAuthorizationServer().getUser().getUsername();
        String customer = identityDb.queryForObject("""
                select t.tenant_id from summer_tenant t join summer_customer e on e.customer_id=t.customer_id join summer_auth_user u on e.personal_account_id=u.id
                where u.username=?
                """, String.class, subject);
        var actor = new TestingAuthenticationToken(subject, null, "USER");
        var personal = Domain.tenant(customer);
        assertThat(permissions.permissions(personal, actor)).isEmpty();
        String role = UUID.randomUUID().toString();
        identityDb.update("""
                insert into summer_authorization_role(role_id,tenant_id,name,code,built_in,status,version,created_at,updated_at)
                values (?,'platform','Personal role','PERSONAL:personal-test',false,'ACTIVE',1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, role);
        identityDb.update("insert into summer_permission_role values ('PLATFORM:platform',?)", role);
        identityDb.update("insert into summer_personal_role(role_id) values (?)", role);
        identityDb.update("insert into summer_personal_user_group(id,name,description,default_group) values ('test','Test','',true)");
        identityDb.update("insert into summer_personal_group_role(group_id,role_id) values ('test',?)", role);
        identityDb.update("""
                insert into summer_role_permission select domain_key,?,permission_id from summer_permission
                where domain_key='PLATFORM:platform' and code='management-read'
                """, role);
        assertThat(permissions.permissions(personal, actor)).extracting(p -> p.get("role_id")).containsExactly(role);
        assertThat(permissions.permissions(Domain.tenant("ent-acme"), actor))
                .extracting(p -> p.get("role_id")).doesNotContain(role);
        identityDb.update("update summer_personal_user_group set default_group=false where id='test'");
        assertThat(permissions.permissions(personal, actor)).isEmpty();
    }
}
