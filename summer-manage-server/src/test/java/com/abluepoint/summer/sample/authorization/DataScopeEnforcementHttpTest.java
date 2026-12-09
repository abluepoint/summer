package com.abluepoint.summer.sample.authorization;

import com.abluepoint.summer.sample.authorization.infrastructure.permission.ManagedInterfaceResources;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

import static com.abluepoint.summer.sample.authorization.DataScopeManagedAuthorizationTestFixture.member;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Current DATA grants exercise business HTTP; retired expression APIs remain explicit refusals. */
@SpringBootTest(properties = {"summer.security.storage.keys=memory", "summer.sample.cache.enabled=false",
        "summer.sample.resilience.enabled=false", "summer.sample.authorization.managed-bootstrap-domains=ENTERPRISE:ent-acme"})
@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
@Import(DataScopeManagedAuthorizationTestFixture.Schema.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class DataScopeEnforcementHttpTest {
    private static final String BASE = "/api/v1/enterprises/ent-acme";
    private static final String RECORDS = BASE + "/data-records/applications";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ManagedInterfaceResources interfaces;
    @Autowired ObjectMapper json;
    private DataScopeManagedAuthorizationTestFixture fixture;

    private String positiveBobPriorStatus;
    @org.junit.jupiter.api.AfterEach void restorePositiveBobMembership() {
        if (positiveBobPriorStatus != null)
            jdbc.update("update summer_enterprise_member set status=? where enterprise_id='ent-acme' and subject='bob'", positiveBobPriorStatus);
    }

    @BeforeEach
    void setUp() {
        // This scenario explicitly requires an active owner; the shared identity fixture never revives disabled members.
        positiveBobPriorStatus = jdbc.queryForObject("select status from summer_enterprise_member where enterprise_id='ent-acme' and subject='bob'", String.class);
        jdbc.update("update summer_enterprise_member set status='ACTIVE' where enterprise_id='ent-acme' and subject='bob'");
        fixture = new DataScopeManagedAuthorizationTestFixture(jdbc, interfaces);
        fixture.interfaces("summer-user");
        for (String subject : List.of("alice", "bob")) {
            fixture.interfaces(subject);
            for (String action : List.of("read", "create", "update")) {
                fixture.data(subject, "applications", action, "TENANT_ALL");
            }
        }
    }

    @Test
    void absentDataGrantKeepsPreviewListDetailAndWritesOutsideTheRange() throws Exception {
        create("scope.alice", "alice", "org-engineering");
        for (String action : List.of("read", "create", "update")) fixture.revoke("alice", "applications", action);
        mvc.perform(get(RECORDS).with(member("alice"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0)).andExpect(jsonPath("$.data.items").isEmpty());
        mvc.perform(get(RECORDS + "/scope.alice").with(member("alice"))).andExpect(status().isNotFound());
        mvc.perform(patch(RECORDS + "/scope.alice").with(member("alice"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"note\":\"blocked\",\"version\":0}"))
                .andExpect(status().isNotFound());
        preview("scope.alice", "alice", "read", false);
        mvc.perform(post(RECORDS).with(member("alice")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"recordId\":\"scope.denied\",\"note\":\"v\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get(RECORDS + "/scope.alice").with(member("bob")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.recordId").value("scope.alice"));
        assertThat(jdbc.queryForObject("select count(*) from summer_application_record where domain_key='ENTERPRISE:ent-acme' and record_id='scope.denied'", Integer.class)).isZero();
    }

    @Test
    void specifiedDepartmentsHaveIdenticalPreviewPagedListAndDetailResults() throws Exception {
        create("scope.allowed", "alice", "org-engineering");
        create("scope.wrong.org", "alice", "org-operations");
        create("scope.other.owner", "bob", "org-engineering");
        scope("alice", "applications", "read", "SPECIFIED_DEPARTMENTS", "org-engineering");
        mvc.perform(get(RECORDS + "?size=1").with(member("alice")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].recordId").value("scope.allowed"));
        mvc.perform(get(RECORDS + "/scope.wrong.org").with(member("alice"))).andExpect(status().isNotFound());
        mvc.perform(get(RECORDS + "/scope.allowed").with(member("alice"))).andExpect(status().isOk());
        mvc.perform(get(RECORDS + "/scope.other.owner").with(member("alice"))).andExpect(status().isOk());
        preview("scope.allowed", "alice", "read", true);
        preview("scope.wrong.org", "alice", "read", false);
    }

    @Test
    void selfAndSpecifiedDepartmentPermissionsUnionWithoutAddingUnmatchedRows() throws Exception {
        create("branch.allowed", "alice", "org-engineering");
        create("branch.denied", "bob", "org-engineering");
        create("branch.other", "bob", "org-operations");
        scope("alice", "applications", "read", "SELF");
        fixture.data("alice", "applications", "read", "SPECIFIED_DEPARTMENTS", "org-operations");
        mvc.perform(get(RECORDS).with(member("alice"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2));
        mvc.perform(get(RECORDS + "/branch.allowed").with(member("alice"))).andExpect(status().isOk());
        mvc.perform(get(RECORDS + "/branch.denied").with(member("alice"))).andExpect(status().isNotFound());
        mvc.perform(get(RECORDS + "/branch.other").with(member("alice"))).andExpect(status().isOk());
    }

    @Test
    void organizationTreeIncludesDescendantsAndKeepsUnrelatedRowsOutsideTheQuery() throws Exception {
        jdbc.update("insert into summer_organization_unit(unit_id,enterprise_id,unit_type,name,code,sort_order,status,created_at,updated_at) values('org-unrelated','ent-acme','COMPANY','Unrelated','UNRELATED',0,'ACTIVE',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        create("tree.root", "alice", "org-acme");
        create("tree.child", "bob", "org-engineering");
        create("tree.unrelated", "bob", "org-unrelated");
        fixture.assignments("alice", "org-acme");
        scope("alice", "applications", "read", "DEPARTMENT_AND_DESCENDANTS");
        mvc.perform(get(RECORDS).with(member("alice"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2));
        mvc.perform(get(RECORDS + "/tree.root").with(member("alice"))).andExpect(status().isOk());
        mvc.perform(get(RECORDS + "/tree.child").with(member("alice"))).andExpect(status().isOk());
        mvc.perform(get(RECORDS + "/tree.unrelated").with(member("alice"))).andExpect(status().isNotFound());
        preview("tree.child", "alice", "read", true);
    }

    @Test
    void scopeUnionCannotEscapeTheTenantBoundaryAndSubjectValuesAreNeverSql() throws Exception {
        create("scope.boundary", "alice", "org-engineering");
        String injected = "alice' OR 1=1 --";
        fixture.interfaces(injected);
        fixture.data(injected, "applications", "read", "SELF");
        mvc.perform(get(RECORDS).with(member(injected))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(get(RECORDS + "/scope.boundary").with(member(injected))).andExpect(status().isNotFound());
        jdbc.update("insert into summer_application_record(record_id,domain_key,tenant_id,applicant_id,created_by,business_visible)"
                + " values('scope.foreign','ENTERPRISE:ent-other','ent-other','alice','alice',true)");
        scope("alice", "applications", "read", "SELF");
        fixture.data("alice", "applications", "read", "TENANT_ALL");
        mvc.perform(get(RECORDS).with(member("alice"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));
        mvc.perform(get(RECORDS + "/scope.foreign").with(member("alice"))).andExpect(status().isNotFound());
    }

    @Test
    void legacyPolicyExpressionsAreRetiredWithoutReplacingCurrentPermissions() throws Exception {
        create("scope.retained", "alice", "org-engineering");
        var before = legacyRows();
        var current = jdbc.queryForList("select * from summer_permission_data_scope order by domain_key,permission_id");
        for (String body : List.of(
                "{\"rules\":[{\"type\":\"TENANT\"}]}",
                "{\"conditions\":{\"operator\":\"AND\",\"children\":[]}}",
                "{\"conditions\":{\"field\":\"CREATOR\",\"operator\":\"MATCHES\",\"value\":\".*\"}}",
                "{\"conditions\":{\"field\":\"CREATOR\",\"operator\":\"IN\",\"value\":[]}}",
                "{\"rules\":[{\"type\":\"TENANT\",\"effect\":\"IGNORE\"}]}")) {
            mvc.perform(put(BASE + "/data-scopes/system-parameters").with(member("summer-user"))
                    .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isNotFound());
        }
        assertThat(legacyRows()).isEqualTo(before);
        assertThat(jdbc.queryForList("select * from summer_permission_data_scope order by domain_key,permission_id")).isEqualTo(current);
        mvc.perform(get(RECORDS + "/scope.retained").with(member("alice"))).andExpect(status().isOk());
    }

    @Test
    void retiredUserDenialAndHypotheticalPreviewCannotSupplyAuthority() throws Exception {
        create("binding.alice", "alice", "org-engineering");
        var before = legacyRows();
        mvc.perform(put(BASE + "/data-scopes/system-parameters/bindings/USER/alice")
                .with(member("summer-user")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"rules\":[{\"type\":\"TENANT\"}]}"))
                .andExpect(status().isNotFound());
        assertThat(legacyRows()).isEqualTo(before);
        fixture.revoke("alice", "applications", "read");
        mvc.perform(get(RECORDS).with(member("alice")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(get(RECORDS + "/binding.alice").with(member("alice"))).andExpect(status().isNotFound());
        mvc.perform(post(BASE + "/data-resources/applications/preview")
                .with(member("summer-user")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"subject\":\"alice\",\"userDenies\":[],\"roleAllows\":[\"TENANT_ALL\"]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(BASE + "/data-scopes/system-parameters:preview").with(member("summer-user"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"subject\":\"alice\"}"))
                .andExpect(status().isNotFound());
        preview("binding.alice", "alice", "read", false);
    }

    @Test
    void persistedRoleReadRangeDoesNotGrantUpdateAndRevocationTakesEffect() throws Exception {
        create("roles.alice", "alice", "org-engineering");
        create("roles.bob", "bob", "org-operations");
        scope("alice", "applications", "read", "SPECIFIED_DEPARTMENTS", "org-engineering");
        fixture.revoke("alice", "applications", "update");
        mvc.perform(get(RECORDS).with(member("alice")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1));
        mvc.perform(patch(RECORDS + "/roles.alice").with(member("alice"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"note\":\"blocked\",\"version\":0}"))
                .andExpect(status().isNotFound());
        preview("roles.alice", "alice", "read", true);
        preview("roles.alice", "alice", "update", false);
        fixture.revoke("alice", "applications", "read");
        mvc.perform(get(RECORDS).with(member("alice")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
        preview("roles.alice", "alice", "read", false);
        mvc.perform(get(RECORDS + "/roles.alice").with(member("bob")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.recordId").value("roles.alice"));
    }

    private void scope(String subject, String resource, String action, String preset, String... departments) {
        fixture.revoke(subject, resource, action);
        fixture.data(subject, resource, action, preset, departments);
    }

    private void create(String key, String subject, String organization) throws Exception {
        fixture.assignments(subject, organization);
        mvc.perform(post(RECORDS).with(member(subject)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("recordId", key, "note", "v", "departmentId", organization))))
                .andExpect(status().isCreated());
    }

    private void preview(String key, String subject, String action, boolean allowed) throws Exception {
        mvc.perform(post(BASE + "/data-resources/applications/preview").with(member("summer-user"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("subject", subject, "recordId", key, "action", action))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.allowed").value(allowed));
    }

    private Map<String, List<Map<String, Object>>> legacyRows() {
        return Map.of(
                "policies", jdbc.queryForList("select * from summer_data_scope_policy order by policy_id"),
                "bindings", jdbc.queryForList("select * from summer_data_scope_binding order by binding_id"),
                "audit", jdbc.queryForList("select * from summer_data_scope_policy_audit order by audit_id"));
    }
}
