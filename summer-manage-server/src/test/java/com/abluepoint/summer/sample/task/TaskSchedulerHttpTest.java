package com.abluepoint.summer.sample.task;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@org.springframework.context.annotation.Import(com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture.class)
@SpringBootTest(properties = {
        "spring.quartz.job-store-type=memory",
        "summer.security.storage.keys=mysql",
        "summer.sample.security.master-key=test-only-runtime-master-key-32-bytes"
})
@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class TaskSchedulerHttpTest {
    @Autowired org.springframework.jdbc.core.JdbcTemplate managedDb;
    @Autowired org.springframework.transaction.PlatformTransactionManager managedTransactions;
    @Autowired com.abluepoint.summer.sample.authorization.infrastructure.permission.ManagedInterfaceResources managedInterfaces;
    private com.abluepoint.summer.sample.authorization.BusinessManagedAuthorizationTestFixture managed;

    @org.junit.jupiter.api.BeforeEach
    void currentManagedAuthorization() {
        managed = new com.abluepoint.summer.sample.authorization.BusinessManagedAuthorizationTestFixture(
                managedDb, managedTransactions, managedInterfaces);
        managed.interfaces("PLATFORM:platform", "task-admin", java.util.Set.of("tasks"));
        managed.identity("PLATFORM:platform", "auditor");
        current.grantHandlers(com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain.platform(), "auditor",
                (handler, path, method) -> handler.getBeanType().getSimpleName().equals("CustomerAuditController")
                        && path.equals("/api/audit-events") && method.equals("GET"));
    }

    @org.junit.jupiter.api.AfterEach
    void releaseManagedAuthorization() { managed.close(); }

    @Autowired com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture current;

    @Autowired
    MockMvc mockMvc;

    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Test
    void tasksUsePlatformIdentityAndAuditWithoutAnyMembership() throws Exception {
        var created = mockMvc.perform(post("/api/v1/platform/tasks")
                        .with(admin("platform.tasks.write")).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Global task","taskType":"system.noop","cronExpression":"0 0 0 1 1 ? 2099"}
                                """))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.enterpriseId").doesNotExist())
                .andReturn();
        String taskId = JsonPath.read(created.getResponse().getContentAsString(), "$.data.taskId");
        mockMvc.perform(get("/api/v1/platform/tasks").with(admin("platform.tasks.read")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[*].taskId").value(hasItem(taskId)));
        org.assertj.core.api.Assertions.assertThat(managedDb.queryForObject(
                "select count(*) from summer_op_log where tenant_id='platform' and resource=? and action='TASK_CREATED'",
                Integer.class, "task:" + taskId)).isEqualTo(1);
    }

    @Test
    void creationReplayKeepsBothNumbersAndRejectsChangedPayload() throws Exception {
        String path = "/api/v1/platform/tasks";
        String body = """
                {"name":"Replay","taskType":"system.noop","cronExpression":"0 0 0 1 1 ? 2099","parameters":{"a":1,"b":2}}
                """;
        String id = null;
        for (String input : List.of(body, body.replace("\"a\":1,\"b\":2", "\"b\":2,\"a\":1"))) {
            var result = mockMvc.perform(post(path).header("Idempotency-Key", "number-test")
                    .contentType(MediaType.APPLICATION_JSON).content(input).with(admin("platform.tasks.write")))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.data.businessCode").value("RW-000001")).andReturn();
            String next = JsonPath.read(result.getResponse().getContentAsString(), "$.data.taskId");
            if (id != null) org.assertj.core.api.Assertions.assertThat(next).isEqualTo(id);
            id = next;
        }
        mockMvc.perform(post(path).header("Idempotency-Key", "number-test")
                .contentType(MediaType.APPLICATION_JSON).content(body.replace("Replay", "Different"))
                .with(admin("platform.tasks.write"))).andExpect(status().isConflict());
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject(
                "select count(*) from summer_number_issue where resource_id=?", Integer.class, id)).isEqualTo(2);
    }

    @Test
    void createsPausesResumesTriggersAndPersistsExecutionHistory() throws Exception {
        MvcResult created = mockMvc.perform(post("/api/v1/platform/tasks")
                        .header("X-Request-Id", "task-create")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Heartbeat","taskType":"system.noop",
                                 "cronExpression":"0/5 * * * * ?","parameters":{"label":"safe"},"maxRetries":1}
                                """)
                        .with(admin("platform.tasks.write")))
                .andExpect(status().isCreated())
                .andExpect(header().string("X-Request-Id", "task-create"))
                .andExpect(jsonPath("$.code").value(10000))
                .andExpect(jsonPath("$.data.taskType").value("system.noop"))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.parameters.label").value("safe"))
                .andReturn();
        String taskId = JsonPath.read(created.getResponse().getContentAsString(), "$.data.taskId");
        String etag = created.getResponse().getHeader("ETag");

        var paused = mockMvc.perform(post("/api/v1/platform/tasks/{id}:pause", taskId)
                        .header("If-Match", etag).header("X-Request-Id", "task-pause")
                        .with(admin("platform.tasks.write")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PAUSED"))
                .andReturn();
        String pausedEtag = paused.getResponse().getHeader("ETag");

        mockMvc.perform(post("/api/v1/platform/tasks/{id}:resume", taskId)
                        .header("If-Match", pausedEtag).header("X-Request-Id", "task-resume")
                        .with(admin("platform.tasks.write")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ACTIVE"));

        mockMvc.perform(post("/api/v1/platform/tasks/{id}:trigger", taskId)
                        .header("Idempotency-Key", "task-trigger-1").header("X-Request-Id", "task-trigger")
                        .with(admin("platform.tasks.write")))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.taskId").value(taskId));

        MvcResult executions = null;
        for (int attempt = 0; attempt < 20; attempt++) {
            executions = mockMvc.perform(get("/api/v1/platform/tasks/{id}/executions", taskId)
                            .with(admin("platform.tasks.read")))
                    .andExpect(status().isOk()).andReturn();
            List<String> statuses = JsonPath.read(executions.getResponse().getContentAsString(), "$.data.items[*].status");
            if (statuses.contains("SUCCESS")) break;
            Thread.sleep(50);
        }
        assertThat(JsonPath.read(executions.getResponse().getContentAsString(), "$.data.items[*].status"), hasItem("SUCCESS"));
        String number = JsonPath.read(executions.getResponse().getContentAsString(), "$.data.items[0].businessCode");
        org.assertj.core.api.Assertions.assertThat(number).matches("ZX-[0-9]{8}-[0-9]{6}");

        mockMvc.perform(get("/api/audit-events").queryParam("resource", "task:" + taskId)
                        .with(auditReader()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].tenantId").value("platform"))
                .andExpect(jsonPath("$.data.items[*].action").value(hasItem("TASK_PAUSED")))
                .andExpect(jsonPath("$.data.items[*].action").value(hasItem("TASK_RESUMED")))
                .andExpect(jsonPath("$.data.items[*].action").value(hasItem("TASK_TRIGGERED")));
    }

    @Test
    void rejectsUntrustedTaskTypesAndInvalidCron() throws Exception {
        mockMvc.perform(post("/api/v1/platform/tasks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Bad\",\"taskType\":\"shell.exec\",\"cronExpression\":\"0/5 * * * * ?\"}")
                        .with(admin("platform.tasks.write")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(11802));

        mockMvc.perform(post("/api/v1/platform/tasks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Bad\",\"taskType\":\"system.noop\",\"cronExpression\":\"invalid\"}")
                        .with(admin("platform.tasks.write")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(11801));
    }

    @Test
    void protectsPlatformApiAndRejectsFormerScope() throws Exception {
        mockMvc.perform(get("/api/v1/platform/tasks").with(jwt()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20001));
        mockMvc.perform(get("/api/v1/platform/tasks").with(admin("enterprise.tasks.read")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20001));
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor admin(String capability) {
        return jwt().jwt(token -> token.claim("scope", capability).subject("task-admin")
                        .claim("platform_capabilities", List.of(capability)))
                .authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_" + capability));
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor auditReader() {
        return jwt().jwt(token -> token.claim("scope", "enterprise.audit.read customer.read").subject("auditor")
                        .claim("enterprise_memberships", List.of(Map.of("enterpriseId", "ent-acme", "status", "ACTIVE"))))
                .authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_enterprise.audit.read"),
                        new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_customer.read"));
    }
}
