package com.abluepoint.summer.sample.customer;

import com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture;
import com.abluepoint.summer.sample.testsupport.NativeDatabaseEvidence;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import org.springframework.context.annotation.Import;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import static org.hamcrest.Matchers.hasItem;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.flyway.enabled=true",
        "spring.flyway.locations=classpath:db/migration/mysql",
        "spring.jpa.hibernate.ddl-auto=none"
})
@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
@Import(CurrentManagedAuthorizationTestFixture.class)
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class CustomerAuditMySqlIntegrationTest {

    @Container
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withDatabaseName(NativeDatabaseEvidence.claim(CustomerAuditMySqlIntegrationTest.class,
                    "summer_customer_" + java.util.UUID.randomUUID().toString().replace("-", "")));

    @Autowired CurrentManagedAuthorizationTestFixture current;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    MockMvc mockMvc;

    @Test
    void flywayCreatesAuditTableAndRealHttpWriteIsQueryable() throws Exception {
        current.grantHandlers(Domain.platform(), "mysql-operator", (handler, path, method) ->
                handler.getBeanType().equals(CustomerController.class) && method.equals("POST") && path.equals("/api/customers"));
        current.grantHandlers(Domain.platform(), "mysql-auditor", (handler, path, method) ->
                handler.getBeanType().equals(CustomerAuditController.class) && method.equals("GET") && path.equals("/api/audit-events"));
        var columns = jdbcTemplate.queryForList(
                "select column_name from information_schema.columns where table_schema = database() and table_name = 'summer_op_log'",
                String.class);
        org.assertj.core.api.Assertions.assertThat(jdbcTemplate.queryForObject(
                "select count(*) from information_schema.tables where table_schema = database() and table_name = 'summer_audit_event'",
                Integer.class)).isZero();
        org.assertj.core.api.Assertions.assertThat(columns).contains(
                "event_id", "tenant_id", "organization_id", "principal", "resource", "action",
                "result", "request_id", "detail_json", "occurred_at", "trace_id", "table_name", "field_name",
                "service_name", "server_ip", "server_port")
                .doesNotContain("send_log_id", "history_delete_log_id", "node_id", "instance_id",
                        "host_name", "process_id", "process_started_at");

        mockMvc.perform(post("/api/customers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Request-Id", "mysql-audit-request")
                        .content("{\"username\":\"mysql.audit\",\"email\":\"mysql.audit@summer.local\",\"displayName\":\"MySQL Audit\"}")
                        .with(customerWriter()))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/audit-events")
                        .queryParam("requestId", "mysql-audit-request")
                        .with(auditReader()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.items[*].action").value(hasItem("CUSTOMER_CREATED")));
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor customerWriter() {
        return jwt().jwt(token -> token.subject("mysql-operator").claim("scope", "customer.write"))
                .authorities(new SimpleGrantedAuthority("SCOPE_customer.write"));
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor auditReader() {
        return jwt().jwt(token -> token.subject("mysql-auditor").claim("scope", "enterprise.audit.read"))
                .authorities(new SimpleGrantedAuthority("SCOPE_enterprise.audit.read"));
    }
}
