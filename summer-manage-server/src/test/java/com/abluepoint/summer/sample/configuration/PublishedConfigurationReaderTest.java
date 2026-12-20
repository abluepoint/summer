package com.abluepoint.summer.sample.configuration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import java.util.List;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"summer.security.storage.keys=memory", "spring.datasource.url=jdbc:h2:mem:published-reader;MODE=MySQL;DB_CLOSE_DELAY=0;DB_CLOSE_ON_EXIT=FALSE"})
@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@org.springframework.context.annotation.Import(com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture.class)
class PublishedConfigurationReaderTest {
    @Autowired com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture current;
    @Autowired com.abluepoint.summer.sample.systemparameter.PublishedParameterReader parameters;
    @Autowired com.abluepoint.summer.sample.dictionary.PublishedDictionaryReader dictionaries;
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
    @Autowired com.abluepoint.summer.sample.authorization.infrastructure.permission.ManagedInterfaceResources interfaceResources;
    com.abluepoint.summer.sample.authorization.BusinessManagedAuthorizationTestFixture managed;
    Boolean originalBobActive;
    String bobMemberId;
    String originalBobMemberStatus;
    final Map<String, String> createdDepartmentAssignments = new java.util.LinkedHashMap<>();
    @Autowired com.abluepoint.summer.sample.organization.OrganizationMembershipProvisioner departments;
    @org.junit.jupiter.api.BeforeEach
    void currentConfigurationFacts() {
        // Install identities before inspecting them; JUnit does not order separate BeforeEach methods.
        for (String subject : List.of("alice","bob"))
            current.activeUser(com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain.tenant("ent-acme"), subject);
        originalBobActive = jdbc.queryForObject("select active from summer_auth_user where username='bob'", Boolean.class);
        bobMemberId = jdbc.queryForObject("select member_id from summer_tenant_member where tenant_id='ent-acme' and subject='bob'", String.class);
        originalBobMemberStatus = jdbc.queryForObject("select status from summer_tenant_member where tenant_id='ent-acme' and member_id=?", String.class, bobMemberId);
        jdbc.update("update summer_auth_user set active=true where username='bob'");
        jdbc.update("update summer_tenant_member set status='ACTIVE' where tenant_id='ent-acme' and member_id=?", bobMemberId);
        assertThat(jdbc.queryForObject("select active from summer_auth_user where username='bob'", Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("select status from summer_tenant_member where tenant_id='ent-acme' and member_id=?", String.class, bobMemberId)).isEqualTo("ACTIVE");
        prepareDepartment("alice", "org-engineering");
        prepareDepartment("bob", "org-operations");
        managed = new com.abluepoint.summer.sample.authorization.BusinessManagedAuthorizationTestFixture(jdbc, transactions, interfaceResources);
        managed.configuration("ent-acme", "system-parameters", false, "alice");
        managed.configuration("ent-acme", "dictionaries", false, "alice");
        current.grantHandlers(com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain.platform(), "bob",
                (handler, path, method) -> method.equals("GET") && java.util.Set.of(
                        "/api/v1/platform/system-parameters/{key}", "/public/dictionaries/{code}").contains(path));
        managed.data("ent-acme", "bob", "system-parameters", "read", "TENANT_ALL");
        managed.data("ent-acme", "bob", "dictionaries", "read", "TENANT_ALL");
        // DraftRevisionFixture reads revisions as operator, independently of the business writer.
        managed.data("ent-acme", "operator", "dictionaries", "read", "TENANT_ALL");
        current.grantHandlers(com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain.platform(), "operator",
                (handler, path, method) -> handler.getBeanType().getName().equals("com.abluepoint.summer.sample.dictionary.DictionaryController")
                        && method.equals("GET") && path.equals("/api/dictionaries/{code}/draft"));
    }
    private void prepareDepartment(String subject, String organization) {
        String member = jdbc.queryForObject("select member_id from summer_tenant_member where tenant_id='ent-acme' and subject=? and status='ACTIVE'", String.class, subject);
        var existing = jdbc.queryForList("select organization_id from summer_organization_membership where tenant_id='ent-acme' and member_id=?", String.class, member);
        if (!existing.contains(organization)) {
            departments.assign("ent-acme", member, organization);
            createdDepartmentAssignments.put(member, organization);
        }
        assertThat(jdbc.queryForList("select organization_id from summer_organization_membership where tenant_id='ent-acme' and member_id=?", String.class, member))
                .containsExactly(organization);
    }
    @org.junit.jupiter.api.AfterEach
    void restoreConfigurationFacts() {
        try {
            if (managed != null) managed.close();
        } finally {
            for (var assignment : createdDepartmentAssignments.entrySet())
                jdbc.update("delete from summer_organization_membership where tenant_id='ent-acme' and member_id=? and organization_id=?", assignment.getKey(), assignment.getValue());
            if (originalBobMemberStatus != null)
                jdbc.update("update summer_tenant_member set status=? where tenant_id='ent-acme' and member_id=?", originalBobMemberStatus, bobMemberId);
            if (originalBobActive != null) jdbc.update("update summer_auth_user set active=? where username='bob'", originalBobActive);
        }
    }
    private void checkPublished(String subject, String organization, String parameter, String label) {
        var jwt = org.springframework.security.oauth2.jwt.Jwt.withTokenValue("reader-test")
                .header("alg","none").subject(subject).claim("scope","system.parameter.read platform.dictionary.read")
                .claim("organization_id",organization)
                .claim("enterprise_memberships", List.of(Map.of("enterpriseId","ent-acme","status","ACTIVE"))).build();
        var actor = new org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken(
                jwt, List.of(new SimpleGrantedAuthority("SCOPE_system.parameter.read"),
                        new SimpleGrantedAuthority("SCOPE_platform.dictionary.read")));
        var previous = org.springframework.security.core.context.SecurityContextHolder.getContext();
        var context = org.springframework.security.core.context.SecurityContextHolder.createEmptyContext();
        context.setAuthentication(actor);
        org.springframework.security.core.context.SecurityContextHolder.setContext(context);
        try {
            var value = parameters.read("published-test.label",actor);
            if (parameter == null) assertThat(value).isEmpty();
            else assertThat(value.orElseThrow().value()).isEqualTo(parameter);
            var items = dictionaries.read("ent-acme","customer-segment",actor);
            if (label == null) assertThat(items).isEmpty();
            else assertThat(items.getFirst().get("label")).isEqualTo(label);
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.setContext(previous);
        }
    }

    @Test void platformParameterScopesUsePersistedOwnershipAndIgnoreEnterpriseOrganizationClaims() throws Exception {
        setup();
        policy("system-parameters","ORG");
        checkPublished("alice","org-engineering", null, "Published");
        checkPublished("bob","org-operations", null, "Published");
        policy("system-parameters","SELF");
        checkPublished("alice","org-operations", "Visible", "Published");
        checkPublished("bob","org-engineering", null, "Published");
    }
    @Test void publishedSnapshotIgnoresDraftAndRollbackSelectsOldSnapshot() throws Exception {
        setup();
        jdbc.update("update summer_dictionary_item set label='Draft' where dictionary_code='customer-segment'");
        checkPublished("alice","org-engineering", "Visible", "Published");
        publish(1);
        checkPublished("alice","org-engineering", "Visible", "Draft");
        mvc.perform(post("/api/dictionaries/customer-segment/rollback").with(actor("alice","org-engineering"))
                .contentType(MediaType.APPLICATION_JSON).content(com.abluepoint.summer.sample.dictionary.DraftRevisionFixture.lifecycle(mvc, "/api/dictionaries/customer-segment/rollback", "{\"expectedVersion\":2,\"targetVersion\":1}")))
                .andExpect(status().isOk());
        checkPublished("alice","org-engineering", "Visible", "Published");
    }
    @Test void privateAndDisabledValuesAreNotPublished() throws Exception {
        setup();
        jdbc.update("update summer_system_parameter set status='INACTIVE', version=version+1 where parameter_key='published-test.label'");
        mvc.perform(patch("/api/dictionaries/customer-segment").with(actor("alice","org-engineering"))
                .contentType(MediaType.APPLICATION_JSON).content(com.abluepoint.summer.sample.dictionary.DraftRevisionFixture.revised(mvc, "/api/dictionaries/customer-segment", "{\"name\":\"Segment\",\"publicReadable\":false}")))
                .andExpect(status().isOk());
        publish(1);
        checkPublished("alice","org-engineering", null, null);
    }
    @Test void oneParameterValueIsUsedAcrossOrganizationContexts() throws Exception {
        setup();
        for (String organization : List.of("org-engineering", "org-operations")) {
            checkPublished("alice",organization, "Visible", "Published");
        }
    }
    @Test void disabledDictionaryAndWithdrawnParameterAreAbsent() throws Exception {
        setup();
        jdbc.update("update summer_system_parameter set status='INACTIVE',version=version+1 where parameter_key='published-test.label'");
        mvc.perform(post("/api/dictionaries/customer-segment/disable").with(actor("alice","org-engineering"))
                .contentType(MediaType.APPLICATION_JSON).content(com.abluepoint.summer.sample.dictionary.DraftRevisionFixture.lifecycle(mvc, "/api/dictionaries/customer-segment/disable", "{\"expectedVersion\":1}"))) .andExpect(status().isOk());
        checkPublished("alice","org-engineering", null, null);
    }
    @Test void unavailableAuthorizationStoreFailsClosed() throws Exception {
        setup();
        checkPublished("alice","org-engineering","Visible","Published");
        jdbc.execute("alter table summer_permission_data_scope rename to unavailable_reader_policy");
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                    checkPublished("alice","org-engineering","Visible","Published"))
                    .isInstanceOf(com.abluepoint.summer.common.error.SummerException.class);
        } finally { jdbc.execute("alter table unavailable_reader_policy rename to summer_permission_data_scope"); }
    }
    private void setup() throws Exception {
        mvc.perform(post("/api/system-parameters").with(actor("alice","org-engineering")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"key\":\"published-test.label\",\"type\":\"STRING\",\"value\":\"Visible\"}")) .andExpect(status().isCreated());
        mvc.perform(post("/api/dictionaries").with(actor("alice","org-engineering")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"customer-segment\",\"name\":\"Segment\",\"publicReadable\":true}")) .andExpect(status().isOk());
        mvc.perform(post("/api/dictionaries/customer-segment/items").with(actor("alice","org-engineering")).contentType(MediaType.APPLICATION_JSON)
                .content(com.abluepoint.summer.sample.dictionary.DraftRevisionFixture.revised(mvc, "/api/dictionaries/customer-segment/items", "{\"value\":\"standard\",\"label\":\"Published\",\"sortOrder\":1}"))) .andExpect(status().isOk());
        jdbc.update("update summer_system_parameter set organization_id='org-engineering' where parameter_key='published-test.label'");
        publish(0);
    }
    private void publish(int expected) throws Exception {
        mvc.perform(post("/api/dictionaries/customer-segment/publish").with(actor("alice","org-engineering"))
                .contentType(MediaType.APPLICATION_JSON).content(com.abluepoint.summer.sample.dictionary.DraftRevisionFixture.lifecycle(mvc, "/api/dictionaries/customer-segment/publish", "{\"expectedVersion\":"+expected+"}"))) .andExpect(status().isOk());
    }
    private void policy(String resource,String type) {
        String preset = type.equals("ORG") ? "DEPARTMENT" : "SELF";
        for (String subject : List.of("alice", "bob")) {
            managed.revokeRead("ent-acme", subject, resource);
            managed.data("ent-acme", subject, resource, "read", preset);
        }
    }
    private static RequestPostProcessor actor(String subject,String org) {
        var caps=List.of("system.parameter.read","system.parameter.write","platform.dictionary.read","platform.dictionary.write","enterprise.data-scope.read","enterprise.data-scope.write");
        return jwt().jwt(j->j.claim("scope", caps.stream().map(value -> value.replaceFirst("^SCOPE_", "")).collect(java.util.stream.Collectors.joining(" "))).subject(subject).claim("organization_id",org)
                .claim("enterprise_memberships",List.of(Map.of("enterpriseId","ent-acme","status","ACTIVE")))
                .claim("enterprise_capabilities",Map.of("ent-acme",caps)))
                .authorities(caps.stream().map(v->new SimpleGrantedAuthority("SCOPE_"+v)).toArray(SimpleGrantedAuthority[]::new));
    }
}
