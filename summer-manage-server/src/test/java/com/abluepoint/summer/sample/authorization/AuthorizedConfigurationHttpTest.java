package com.abluepoint.summer.sample.authorization;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import java.util.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"summer.security.storage.keys=memory", "summer.sample.cache.enabled=false", "summer.sample.resilience.enabled=false"})
@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AuthorizedConfigurationHttpTest {
    // These legacy fixtures now declare their enterprise; production has no implicit sample tenant.
    private static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor jwt() {
        return org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()
                .jwt(j -> j.claim("enterprise_memberships", java.util.List.of(java.util.Map.of("enterpriseId", "ent-acme", "status", "ACTIVE"))));
    }

    @Autowired MockMvc mvc;
    @Autowired tools.jackson.databind.ObjectMapper json;

    @Autowired org.springframework.jdbc.core.JdbcTemplate managedDb;
    @Autowired org.springframework.transaction.PlatformTransactionManager managedTransactions;
    @Autowired com.abluepoint.summer.sample.authorization.infrastructure.permission.ManagedInterfaceResources managedInterfaces;
    private com.abluepoint.summer.sample.authorization.BusinessManagedAuthorizationTestFixture managed;
    @org.junit.jupiter.api.AfterEach void releaseManagedBusinessFixture() { if (managed != null) managed.close(); }

    private String positiveBobPriorStatus;
    @org.junit.jupiter.api.AfterEach void restorePositiveBobMembership() {
        if (positiveBobPriorStatus != null)
            managedDb.update("update summer_enterprise_member set status=? where enterprise_id='ent-acme' and subject='bob'", positiveBobPriorStatus);
    }

    @org.junit.jupiter.api.BeforeEach void prepareCurrentBusinessAuthorization() {
        // This scenario explicitly requires an active owner; the shared identity fixture never revives disabled members.
        positiveBobPriorStatus = managedDb.queryForObject("select status from summer_enterprise_member where enterprise_id='ent-acme' and subject='bob'", String.class);
        managedDb.update("update summer_enterprise_member set status='ACTIVE' where enterprise_id='ent-acme' and subject='bob'");
        managed = new BusinessManagedAuthorizationTestFixture(managedDb, managedTransactions, managedInterfaces);
        for (String resource : List.of("system-parameters", "dictionaries"))
            managed.configuration("ent-acme", resource, resource.equals("dictionaries"), "alice", "bob", "operator");
        managed.identity("ENTERPRISE:ent-other", "foreign");
    }

    @Test void parametersRequireAuthenticationAndCurrentRecordScope() throws Exception {
        String path = "/api/v1/platform/system-parameters/visible.param";
        create("visible.param");
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        policy("system-parameters", "SELF");
        mvc.perform(get(path).with(member("alice", "org-engineering"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.value").value("base"));
        mvc.perform(get(path).with(member("bob", "org-engineering"))).andExpect(status().isNotFound());
    }
    @Test void publicDictionarySnapshotChecksTheCurrentSubjectAndItemScope() throws Exception {
        mvc.perform(post("/api/dictionaries").with(member("alice", "org-engineering")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"scope-public\",\"name\":\"Scope\",\"publicReadable\":true}")) .andExpect(status().isOk());
        mvc.perform(post("/api/dictionaries/scope-public/items").with(member("bob", "org-engineering")).contentType(MediaType.APPLICATION_JSON)
                .content(com.abluepoint.summer.sample.dictionary.DraftRevisionFixture.revised(mvc, "/api/dictionaries/scope-public/items", "{\"value\":\"hidden\",\"label\":\"Hidden option\",\"sortOrder\":1}"))) .andExpect(status().isOk());
        mvc.perform(post("/api/dictionaries/scope-public/publish").with(member("alice", "org-engineering")).contentType(MediaType.APPLICATION_JSON)
                .content(com.abluepoint.summer.sample.dictionary.DraftRevisionFixture.lifecycle(mvc, "/api/dictionaries/scope-public/publish", "{\"expectedVersion\":0}"))) .andExpect(status().isOk());
        policy("dictionaries", "SELF");
        mvc.perform(get("/public/enterprises/ent-acme/dictionaries/scope-public").with(member("alice", "org-engineering")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty());
        mvc.perform(get("/public/enterprises/ent-acme/dictionaries/scope-public").with(member("bob", "org-engineering"))).andExpect(status().isNotFound());
        mvc.perform(get("/public/enterprises/ent-acme/dictionaries/scope-public")).andExpect(status().isNotFound());
    }
    @Test void creationPermissionDoesNotPermitModificationOrPublishing() throws Exception {
        mvc.perform(post("/api/system-parameters").with(scopes("system.parameter.create")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"key\":\"actions.param\",\"type\":\"STRING\",\"value\":\"base\"}")) .andExpect(status().isCreated());
        mvc.perform(patch("/api/system-parameters/actions.param").with(scopes("system.parameter.create")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"value\":\"changed\",\"version\":0}")) .andExpect(status().isForbidden());
        mvc.perform(post("/api/system-parameters/actions.param/publish").with(scopes("system.parameter.update")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"revision\":0,\"expectedVersion\":0,\"idempotencyKey\":\"blocked\"}")) .andExpect(status().isForbidden());
    }
    @Test void updatesCannotSmuggleDisableOrPublishActionsThroughOtherFields() throws Exception {
        create("actions.update");
        mvc.perform(patch("/api/system-parameters/actions.update").with(scopes("system.parameter.update", "system.parameter.publish"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"INACTIVE\",\"version\":0}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/dictionaries").with(scopes("platform.dictionary.create"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"smuggled-publish\",\"name\":\"Draft\",\"published\":true,\"publicReadable\":true}"))
                .andExpect(status().isForbidden());
        for (String action : List.of("publish", "disable", "rollback")) {
            mvc.perform(post("/api/dictionaries/anything/"+action).with(scopes("platform.dictionary.update"))
                    .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0}"))
                    .andExpect(status().isForbidden());
        }
    }
    @Test void explicitForeignTenantMembershipCannotReadOrManageParameters() throws Exception {
        create("tenant.param");
        var foreign=jwt().jwt(j -> j.claim("enterprise_memberships", java.util.List.of(java.util.Map.of("enterpriseId", "ent-acme", "status", "ACTIVE"))).subject("foreign").claim("scope", "system.parameter.read").claim("enterprise_memberships", List.of(Map.of("enterpriseId","ent-other","status","ACTIVE"))))
                .authorities(new SimpleGrantedAuthority("SCOPE_system.parameter.read"));
        mvc.perform(get("/api/v1/platform/system-parameters/tenant.param").with(foreign)).andExpect(status().isForbidden());
        mvc.perform(get("/api/system-parameters").with(foreign)).andExpect(status().isForbidden());
    }
    @Test void retiredOrganizationOverrideRoutesCannotChangeThePublishedPlatformDictionary() throws Exception {
        mvc.perform(post("/api/dictionaries").with(member("alice", "org-engineering")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"override-dict\",\"name\":\"Override\",\"published\":false,\"publicReadable\":true}")) .andExpect(status().isOk());
        mvc.perform(post("/api/dictionaries/override-dict/items").with(member("alice", "org-engineering")).contentType(MediaType.APPLICATION_JSON)
                .content(com.abluepoint.summer.sample.dictionary.DraftRevisionFixture.revised(mvc, "/api/dictionaries/override-dict/items", "{\"value\":\"option\",\"label\":\"Base\",\"sortOrder\":1}"))) .andExpect(status().isOk());
        mvc.perform(post("/api/dictionaries/override-dict/publish").with(member("alice", "org-engineering"))
                .contentType(MediaType.APPLICATION_JSON).content(com.abluepoint.summer.sample.dictionary.DraftRevisionFixture.lifecycle(mvc, "/api/dictionaries/override-dict/publish", "{\"expectedVersion\":0}"))) .andExpect(status().isOk());
        String overrides = "/api/dictionaries/override-dict/overrides/";
        String payload = "{\"value\":[{\"value\":\"option\",\"label\":\"Org\",\"sortOrder\":1,\"enabled\":true}],\"publicReadable\":true}";
        var before = managedDb.queryForMap(
                "select published_version,draft_revision,effective_revision from summer_dictionary_type where tenant_id='platform' and code='override-dict'");
        for (String scope : List.of("org-engineering", "org-operations", "_tenant")) {
            mvc.perform(put(overrides + scope).with(member("alice", "org-engineering"))
                    .contentType(MediaType.APPLICATION_JSON).content(payload)).andExpect(status().isNotFound());
            mvc.perform(post(overrides + scope + "/draft").with(member("alice", "org-engineering"))
                    .contentType(MediaType.APPLICATION_JSON).content(payload)).andExpect(status().isNotFound());
        }
        org.assertj.core.api.Assertions.assertThat(managedDb.queryForMap(
                "select published_version,draft_revision,effective_revision from summer_dictionary_type where tenant_id='platform' and code='override-dict'"))
                .isEqualTo(before);
        for (String org : List.of("org-engineering", "org-operations")) {
            mvc.perform(get("/public/enterprises/ent-acme/dictionaries/override-dict").with(member("alice", org)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.items.length()").value(1))
                    .andExpect(jsonPath("$.data.items[0].value").value("option"))
                    .andExpect(jsonPath("$.data.items[0].label").value("Base"));
        }
    }

    @Test void publicApiHonorsCurrentInterfaceRevocationWithoutTrustingTokenScopes() throws Exception {
        mvc.perform(post("/api/dictionaries").with(member("alice", "org-engineering")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"interface-revoked-public\",\"name\":\"Public interface\",\"publicReadable\":true}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/dictionaries/interface-revoked-public/items").with(member("alice", "org-engineering")).contentType(MediaType.APPLICATION_JSON)
                .content(com.abluepoint.summer.sample.dictionary.DraftRevisionFixture.revised(mvc, "/api/dictionaries/interface-revoked-public/items", "{\"value\":\"visible\",\"label\":\"Visible\",\"sortOrder\":1}")))
                .andExpect(status().isOk());
        mvc.perform(post("/api/dictionaries/interface-revoked-public/publish").with(member("alice", "org-engineering")).contentType(MediaType.APPLICATION_JSON)
                .content(com.abluepoint.summer.sample.dictionary.DraftRevisionFixture.lifecycle(mvc, "/api/dictionaries/interface-revoked-public/publish", "{\"expectedVersion\":0}")))
                .andExpect(status().isOk());
        var actor = member("alice", "org-engineering");
        mvc.perform(get("/public/enterprises/ent-acme/dictionaries/interface-revoked-public").with(actor))
                .andExpect(status().isOk());
        managed.revokeInterfaces("PLATFORM:platform", "alice");
        mvc.perform(get("/public/enterprises/ent-acme/dictionaries/interface-revoked-public").with(actor))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data.error").isMap());
    }

    @Test void parameterHonorsCurrentInterfaceRevocationWithTheSameToken() throws Exception {
        create("denied.public");
        var actor = member("alice", "org-engineering");
        String path = "/api/v1/platform/system-parameters/denied.public";
        mvc.perform(get(path).with(actor)).andExpect(status().isOk());
        managed.revokeInterfaces("PLATFORM:platform", "alice");
        mvc.perform(get(path).with(actor)).andExpect(status().isForbidden()).andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data.error").isMap());
    }

    @Test void parameterHonorsCurrentDataRevocationWithTheSameToken() throws Exception {
        create("denied.public");
        var actor = member("alice", "org-engineering");
        String path = "/api/v1/platform/system-parameters/denied.public";
        mvc.perform(get(path).with(actor)).andExpect(status().isOk());
        managed.revokeRead("ent-acme", "alice", "system-parameters");
        mvc.perform(get(path).with(actor)).andExpect(status().isNotFound()).andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data.error").isMap());
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        managed.data("ent-acme", "alice", "system-parameters", "read", "TENANT_ALL");
        mvc.perform(get(path).with(actor)).andExpect(status().isOk());
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
    }

    @Test void missingModeCannotBeRecreatedByAnOrdinaryScopedBusinessRequest() throws Exception {
        String missing = "ent-business10-unregistered";
        org.junit.jupiter.api.Assertions.assertEquals(0, managedDb.queryForObject(
                "select count(*) from summer_authorization_domain where domain_key=?", Integer.class, "ENTERPRISE:" + missing));
        var actor = jwt().jwt(j -> j.subject("alice").claim("scope", "enterprise.roles.read")
                .claim("enterprise_memberships", List.of(Map.of("enterpriseId", missing, "status", "ACTIVE"))));
        mvc.perform(get("/api/v1/enterprises/" + missing + "/roles").with(actor))
                .andExpect(status().isForbidden());
        org.junit.jupiter.api.Assertions.assertEquals(0, managedDb.queryForObject(
                "select count(*) from summer_authorization_domain where domain_key=?", Integer.class, "ENTERPRISE:" + missing));
        org.junit.jupiter.api.Assertions.assertEquals(0, managedDb.queryForObject(
                "select count(*) from summer_permission where domain_key=?", Integer.class, "ENTERPRISE:" + missing));
    }

    @Test
    void dictionaryWritesCannotBypassAnItemScopeWhenParentRemainsVisible() throws Exception {
        mvc.perform(post("/api/dictionaries").with(member("alice", "org-engineering")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"scope-dictionary\",\"name\":\"Scope\"}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/dictionaries/scope-dictionary/items").with(member("bob", "org-engineering")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedDraftRevision\":" + draftRevision("bob")
                        + ",\"value\":\"private\",\"label\":\"Private\",\"sortOrder\":1}"))
                .andExpect(status().isOk());
        managed.revokePublicRead("ent-acme", "dictionaries");
        managed.data("ent-acme", "alice", "dictionaries", "read", "SELF");
        managed.data("ent-acme", "alice", "dictionaries", "update", "SELF");
        mvc.perform(get("/api/dictionaries").with(member("alice", "org-engineering"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.code == 'scope-dictionary')]").isNotEmpty())
                .andExpect(jsonPath("$.data[?(@.code == 'scope-dictionary')].items[0]").doesNotExist());
        long revision = draftRevision("alice");
        mvc.perform(patch("/api/dictionaries/scope-dictionary/items/private").with(member("alice", "org-engineering"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"expectedDraftRevision\":" + revision
                        + ",\"label\":\"Not allowed\",\"sortOrder\":1}"))
                .andExpect(status().isNotFound());
        org.assertj.core.api.Assertions.assertThat(draftRevision("alice")).isEqualTo(revision);
        mvc.perform(get("/api/dictionaries").with(member("bob", "org-engineering")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[?(@.code == 'scope-dictionary')].items[0].label").value(org.hamcrest.Matchers.contains("Private")));
    }

    private long draftRevision(String subject) throws Exception {
        var result = mvc.perform(get("/api/dictionaries/scope-dictionary/draft").with(member(subject, "org-engineering")))
                .andExpect(status().isOk()).andReturn();
        return json.readTree(result.getResponse().getContentAsString()).path("data").path("draftRevision").asLong();
    }

    private void create(String key) throws Exception {
        mvc.perform(post("/api/system-parameters").with(member("alice", "org-engineering")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"key\":\""+key+"\",\"type\":\"STRING\",\"value\":\"base\"}")) .andExpect(status().isCreated());
    }
    private void policy(String resource, String field) throws Exception {
        for (String subject : List.of("alice", "bob", "operator"))
            managed.data("ent-acme", subject, resource, "read", field);
        if (resource.equals("dictionaries")) managed.publicData("ent-acme", resource, field);
    }
    private static RequestPostProcessor scopes(String... scopes) {
        return jwt().jwt(j -> j.claim("enterprise_memberships", java.util.List.of(java.util.Map.of("enterpriseId", "ent-acme", "status", "ACTIVE"))).subject("alice").claim("scope", String.join(" ", scopes))).authorities(Arrays.stream(scopes).map(v->new SimpleGrantedAuthority("SCOPE_"+v)).toArray(SimpleGrantedAuthority[]::new));
    }
    private static RequestPostProcessor member(String subject,String org) {
        List<String> caps=List.of("system.parameter.read","system.parameter.write","platform.dictionary.read","platform.dictionary.write","enterprise.data-scope.read","enterprise.data-scope.write");
        return jwt().jwt(j -> j.claim("enterprise_memberships", java.util.List.of(java.util.Map.of("enterpriseId", "ent-acme", "status", "ACTIVE"))).subject(subject).claim("scope", String.join(" ", caps)).claim("organization_id",org).claim("enterprise_memberships",List.of(Map.of("enterpriseId","ent-acme","status","ACTIVE"))).claim("enterprise_capabilities",Map.of("ent-acme",caps)))
                .authorities(caps.stream().map(v->new SimpleGrantedAuthority("SCOPE_"+v)).toArray(SimpleGrantedAuthority[]::new));
    }
}
