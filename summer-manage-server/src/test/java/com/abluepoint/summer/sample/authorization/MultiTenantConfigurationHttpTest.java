package com.abluepoint.summer.sample.authorization;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import java.util.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:multi-config;MODE=MySQL;DB_CLOSE_DELAY=-1", "summer.security.storage.keys=memory", "summer.sample.cache.enabled=false", "summer.sample.resilience.enabled=false"})
@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
class MultiTenantConfigurationHttpTest {
    private static final String PARAMETERS = "/api/v1/platform/system-parameters";
    @Autowired MockMvc mvc;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
    @Autowired com.abluepoint.summer.sample.authorization.infrastructure.permission.ManagedInterfaceResources interfaces;
    private BusinessManagedAuthorizationTestFixture managed;
    @org.junit.jupiter.api.BeforeEach void prepareCurrentBusinessFixture() {
        managed = new BusinessManagedAuthorizationTestFixture(jdbc, transactions, interfaces);
    }
    @org.junit.jupiter.api.AfterEach void releaseCurrentBusinessFixture() { managed.close(); }
    private void configure(String tenant, String resource) {
        managed.configuration(tenant, resource, !tenant.startsWith("ent-policy"),
                "same-user", "policy-user", "action-user", "operator");
        managed.interfaces("TENANT:" + tenant, "same-user", Set.of("roles"));
    }

    @Test void platformAndGlobalAliasShareOneKeyHistoryAndEventStream() throws Exception {
        configure("ent-alpha", "system-parameters");
        String key = "/shared.key";
        String original = "{\"key\":\"shared.key\",\"type\":\"STRING\",\"value\":\"original\"}";
        mvc.perform(post(PARAMETERS).with(member()).contentType(MediaType.APPLICATION_JSON).content(original))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.tenantId").value("platform"));
        mvc.perform(post("/api/system-parameters").with(member()).contentType(MediaType.APPLICATION_JSON).content(original))
                .andExpect(status().isConflict());
        for (String tenant : List.of("ent-alpha", "ent-beta")) {
            mvc.perform(post(base(tenant)).with(member()).contentType(MediaType.APPLICATION_JSON).content(original))
                    .andExpect(status().isNotFound());
            mvc.perform(get(base(tenant) + key).with(member())).andExpect(status().isNotFound());
        }
        for (String path : List.of(PARAMETERS, "/api/system-parameters")) {
            mvc.perform(get(path + key).with(member())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.value").value("original"));
            mvc.perform(get(path + key)).andExpect(status().isUnauthorized());
            mvc.perform(get(path + key + "/versions").with(member())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.items[0].value").value("original"));
        }
        mvc.perform(post(PARAMETERS + key + "/draft").with(member()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"value\":\"updated\",\"baseVersion\":0,\"idempotencyKey\":\"global-draft\"}"))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/system-parameters" + key + "/publish").with(member()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"revision\":1,\"expectedVersion\":0,\"idempotencyKey\":\"global-publish\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.value").value("updated"));
        mvc.perform(post(PARAMETERS + key + "/rollback").with(member()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"revision\":0,\"expectedVersion\":1,\"idempotencyKey\":\"global-rollback\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.value").value("original"));
        mvc.perform(post(PARAMETERS + key + "/deactivate").with(member()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedVersion\":2,\"idempotencyKey\":\"global-disable\"}")).andExpect(status().isOk());
        mvc.perform(get("/api/system-parameters" + key).with(member())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("INACTIVE"));
        mvc.perform(get("/api/v1/platform/system-parameter-events").param("key", "shared.key").with(member()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(4))
                .andExpect(jsonPath("$.data.items[*].tenantId", org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is("platform"))));
    }
    @Test void tenantPublicAliasesReadTheSamePlatformDictionarySnapshot() throws Exception {
        configure("ent-alpha", "dictionaries");
        String path = "/api/v1/platform/dictionaries";
        String code = "shared-dict";
        String body = "{\"code\":\"shared-dict\",\"name\":\"Shared\",\"publicReadable\":true}";
        mvc.perform(post(path).with(member()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        mvc.perform(post("/api/dictionaries").with(member()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict());
        String items = path + "/" + code + "/items";
        mvc.perform(post(items).with(member()).contentType(MediaType.APPLICATION_JSON)
                .content(com.abluepoint.summer.sample.dictionary.DraftRevisionFixture.revised(mvc, items,
                        "{\"value\":\"same-value\",\"label\":\"Global\",\"sortOrder\":1}"))).andExpect(status().isOk());
        String publish = path + "/" + code + "/publish";
        mvc.perform(post(publish).with(member()).contentType(MediaType.APPLICATION_JSON)
                .content(com.abluepoint.summer.sample.dictionary.DraftRevisionFixture.lifecycle(mvc, publish,
                        "{\"expectedVersion\":0,\"idempotencyKey\":\"same-publish\"}"))).andExpect(status().isOk());
        for (String tenant : List.of("ent-alpha", "ent-beta")) {
            mvc.perform(post("/api/v1/enterprises/" + tenant + "/dictionaries").with(member())
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isNotFound());
            mvc.perform(get("/public/enterprises/" + tenant + "/dictionaries/" + code).with(member()))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].value").value("same-value"))
                    .andExpect(jsonPath("$.data.items[0].label").value("Global"));
        }
        org.junit.jupiter.api.Assertions.assertEquals(1, jdbc.queryForObject(
                "select count(*) from summer_dictionary_type where code='shared-dict' and tenant_id='platform'", Integer.class));
    }
    @Test void enterpriseContextCannotCreateAnEnterpriseOwnedPlatformParameter() throws Exception {
        configure("ent-beta", "system-parameters");
        var actor = jwt().jwt(j -> j.subject("same-user").claim("scope", "system.parameter.write")
                .claim("active_enterprise_id", "ent-beta").claim("organization_id", "multi-alpha-org"))
                .authorities(new SimpleGrantedAuthority("SCOPE_system.parameter.write"));
        String input = "{\"key\":\"foreign.context\",\"type\":\"STRING\",\"value\":\"safe\"}";
        mvc.perform(post(base("ent-beta")).with(actor).contentType(MediaType.APPLICATION_JSON).content(input))
                .andExpect(status().isNotFound());
        mvc.perform(post(PARAMETERS).with(actor).contentType(MediaType.APPLICATION_JSON).content(input))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.tenantId").value("platform"));
        org.junit.jupiter.api.Assertions.assertEquals(1, jdbc.queryForObject(
                "select count(*) from summer_system_parameter where parameter_key='foreign.context' and tenant_id='platform' and organization_id is null",
                Integer.class));
    }

    @Test void platformReadRevocationDoesNotChangeAnIndependentlyAuthorizedReader() throws Exception {
        configure("ent-policy-a", "system-parameters");
        mvc.perform(post(PARAMETERS).with(member("policy-user")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"key\":\"policy.key\",\"type\":\"STRING\",\"value\":\"shared\"}"))
                .andExpect(status().isCreated());
        for (String subject : List.of("policy-user", "same-user"))
            mvc.perform(get(PARAMETERS + "/policy.key").with(member(subject))).andExpect(status().isOk());
        managed.revokeRead("ent-policy-a", "policy-user", "system-parameters");
        for (String subject : List.of("policy-user", "same-user")) {
            boolean visible = subject.equals("same-user");
            mvc.perform(get(PARAMETERS).param("key", "policy.key").with(member(subject)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(visible ? 1 : 0));
            mvc.perform(get(PARAMETERS + "/policy.key").with(member(subject))).andExpect(status().is(visible ? 200 : 404));
        }
    }
    @Test void dictionaryCreationRejectsOrganizationOwnershipOnThePlatform() throws Exception {
        configure("ent-alpha", "dictionaries");
        jdbc.update("insert into summer_organization_unit(unit_id,tenant_id,unit_type,name,code,sort_order,status,created_at,updated_at) values('dict-alpha-org','ent-alpha','DEPARTMENT','Alpha','dict-alpha',0,'ACTIVE',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        try {
            mvc.perform(post("/api/v1/platform/dictionaries").with(member()).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"code\":\"org-dict\",\"name\":\"Organization\",\"organizationId\":\"dict-alpha-org\"}"))
                    .andExpect(status().isBadRequest());
            org.junit.jupiter.api.Assertions.assertEquals(0, jdbc.queryForObject(
                    "select count(*) from summer_dictionary_type where code='org-dict'", Integer.class));
        } finally {
            jdbc.update("delete from summer_organization_unit where unit_id='dict-alpha-org' and tenant_id='ent-alpha'");
        }
    }
    @Test void parameterLifecycleActionsAreAuthorizedSeparately() throws Exception {
        configure("ent-alpha", "system-parameters");
        String path = PARAMETERS + "/action.release";
        mvc.perform(post(PARAMETERS).with(member()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"key\":\"action.release\",\"type\":\"STRING\",\"value\":\"base\"}")).andExpect(status().isCreated());
        mvc.perform(post(path + "/draft").with(actionScope("update")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"value\":\"draft\",\"baseVersion\":0,\"idempotencyKey\":\"draft\"}")).andExpect(status().isCreated());
        String publish = "{\"revision\":1,\"expectedVersion\":0,\"idempotencyKey\":\"publish\"}";
        mvc.perform(post(path + "/publish").with(actionScope("update")).contentType(MediaType.APPLICATION_JSON).content(publish))
                .andExpect(status().isForbidden());
        mvc.perform(post(path + "/publish").with(actionScope("publish")).contentType(MediaType.APPLICATION_JSON).content(publish))
                .andExpect(status().isOk());
        String disable = "{\"expectedVersion\":1,\"idempotencyKey\":\"disable\"}";
        mvc.perform(post(path + "/deactivate").with(actionScope("publish")).contentType(MediaType.APPLICATION_JSON).content(disable))
                .andExpect(status().isForbidden());
        mvc.perform(post(path + "/deactivate").with(actionScope("disable")).contentType(MediaType.APPLICATION_JSON).content(disable))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("INACTIVE"));
        String rollback = "{\"revision\":0,\"expectedVersion\":2,\"idempotencyKey\":\"rollback\"}";
        mvc.perform(post(path + "/rollback").with(actionScope("publish")).contentType(MediaType.APPLICATION_JSON).content(rollback))
                .andExpect(status().isForbidden());
        mvc.perform(post(path + "/rollback").with(actionScope("rollback")).contentType(MediaType.APPLICATION_JSON).content(rollback))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.value").value("base"));
    }
    @Test void retiredUserPolicyWriteCannotRecreateAnOldAllowSource() throws Exception {
        configure("ent-policy-a", "system-parameters");
        var before = jdbc.queryForList("select permission_id,version,status from summer_permission where domain_key='TENANT:ent-policy-a' order by permission_id");
        var oldFacts = retiredPolicyFacts();
        mvc.perform(put("/api/v1/enterprises/ent-policy-a/data-scopes/system-parameters/bindings/USER/policy-user")
                .with(member()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"rules\":[{\"type\":\"TENANT\"}]}"))
                .andExpect(status().isNotFound());
        org.junit.jupiter.api.Assertions.assertEquals(before, jdbc.queryForList(
                "select permission_id,version,status from summer_permission where domain_key='TENANT:ent-policy-a' order by permission_id"));
        org.junit.jupiter.api.Assertions.assertEquals(oldFacts, retiredPolicyFacts());
    }

    private Map<String, Object> retiredPolicyFacts() {
        Map<String, Object> facts = new TreeMap<>();
        for (String table : List.of("summer_data_scope_policy", "summer_data_scope_binding")) {
            boolean exists = jdbc.queryForObject("select count(*) from information_schema.tables where lower(table_name)=?", Integer.class, table) > 0;
            facts.put(table, exists ? jdbc.queryForList("select * from " + table + " order by 1") : "ABSENT");
        }
        return facts;
    }

    private static RequestPostProcessor actionScope(String action) {
        return jwt().jwt(j->j.subject("action-user").claim("scope", "system.parameter." + action).claim("enterprise_memberships",List.of(Map.of("enterpriseId","ent-alpha","status","ACTIVE"))))
                .authorities(new SimpleGrantedAuthority("SCOPE_system.parameter."+action));
    }
    @Test void conflictingEnterpriseHeadersCannotSelectASecondPlatformParameterNamespace() throws Exception {
        configure("ent-alpha", "system-parameters");
        String key = "headers.platform";
        mvc.perform(post(PARAMETERS).with(member()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"key\":\"" + key + "\",\"type\":\"STRING\",\"value\":\"global\"}")).andExpect(status().isCreated());
        mvc.perform(get(PARAMETERS + "/" + key).header("X-Enterprise-Id", "ent-alpha", "ent-beta").with(member()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.tenantId").value("platform"))
                .andExpect(jsonPath("$.data.value").value("global"));
        mvc.perform(get(base("ent-alpha") + "/" + key).header("X-Enterprise-Id", "ent-alpha", "ent-beta").with(member()))
                .andExpect(status().isNotFound());
    }
    static String base(String tenant) { return "/api/v1/enterprises/"+tenant+"/system-parameters"; }
    static RequestPostProcessor member() { return member("same-user"); }
    static RequestPostProcessor member(String subject) {
        var caps=List.of("system.parameter.read","system.parameter.write","platform.dictionary.read","platform.dictionary.write","enterprise.roles.read","enterprise.roles.write");
        return jwt().jwt(j->j.subject(subject).claim("scope", String.join(" ", caps)).claim("enterprise_memberships",List.of("ent-alpha","ent-beta","ent-policy-a","ent-policy-b").stream().map(t->Map.of("enterpriseId",t,"status","ACTIVE")).toList())
                .claim("enterprise_capabilities",Map.of("ent-alpha",caps,"ent-beta",caps,"ent-policy-a",caps,"ent-policy-b",caps)))
                .authorities(caps.stream().map(c->new SimpleGrantedAuthority("SCOPE_"+c)).toArray(SimpleGrantedAuthority[]::new));
    }
}
