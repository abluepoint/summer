package com.abluepoint.summer.sample.systemparameter;

import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(properties = {
        "summer.security.storage.keys=memory",
        "spring.data.redis.host=${SUMMER_REDIS_HOST:127.0.0.1}",
        "spring.data.redis.port=${SUMMER_REDIS_PORT:6379}",
        "spring.data.redis.username=${SUMMER_REDIS_USERNAME:}",
        "spring.data.redis.password=${SUMMER_REDIS_PASSWORD:}",
        "spring.data.redis.database=${SUMMER_TEST_REDIS_DATABASE:15}",
        "spring.data.redis.timeout=2s",
        "spring.data.redis.connect-timeout=2s"
})
@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.context.annotation.Import(com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture.class)
class SystemParameterCountHttpTest {
    @Autowired com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture current;

    @Autowired org.springframework.jdbc.core.JdbcTemplate grantDb;
    @Autowired org.springframework.transaction.PlatformTransactionManager grantTransactions;
    @Autowired com.abluepoint.summer.sample.authorization.infrastructure.permission.ManagedInterfaceResources grantResources;
    private com.abluepoint.summer.sample.authorization.BusinessManagedAuthorizationTestFixture dataGrants;

    @org.junit.jupiter.api.AfterEach
    void releaseCurrentDataGrants() { if (dataGrants != null) dataGrants.close(); }

    @org.junit.jupiter.api.BeforeEach
    void currentAuthorization() throws Exception {
        dataGrants = new com.abluepoint.summer.sample.authorization.BusinessManagedAuthorizationTestFixture(grantDb, grantTransactions, grantResources);
        dataGrants.data("ent-acme", "count-fixture", "system-parameters", "create", "TENANT_ALL");
        dataGrants.data("ent-acme", "count-fixture", "system-parameters", "read", "TENANT_ALL");
        dataGrants.data("ent-acme", "count-fixture", "system-parameters", "update", "TENANT_ALL");
        current.grantHandlers(Domain.platform(), "count-fixture", (handler, path, method) ->
                handler.getBeanType().getName().equals("com.abluepoint.summer.sample.systemparameter.SystemParameterController")
                        && java.util.Set.of(
                                "POST /api/v1/platform/system-parameters",
                                "GET /api/v1/platform/system-parameters",
                                "GET /api/v1/platform/system-parameters/{key}",
                                "POST /api/v1/platform/system-parameters/{key}/disable")
                        .contains(method + " " + path));
        current.grantHandlers(Domain.platform(), "count-fixture", (handler, path, method) ->
                handler.getBeanType().getName().equals("com.abluepoint.summer.sample.systemparameter.SystemParameterCountController")
                        && java.util.Set.of(
                                "GET /api/v1/platform/system-parameters:count",
                                "GET /api/system-parameters:count")
                        .contains(method + " " + path));
    }

    private static final String ROOT = "/api/v1/platform/system-parameters";
    private final String prefix = "count." + UUID.randomUUID().toString().replace("-", "");
    @Autowired MockMvc http;
    @Autowired org.springframework.data.redis.core.StringRedisTemplate redis;
    @Autowired org.springframework.core.env.Environment configuration;

    @BeforeEach
    void realRedisDependencyIsReadyBeforeContractAssertions() {
        assertTrue(!configuration.getProperty("spring.data.redis.password", "").isBlank(),
                "Inject the Redis password through the test process environment");
        try (var connection = redis.getConnectionFactory().getConnection()) {
            assertEquals("PONG", connection.ping());
        }
    }

    @Test
    void countUsesTheSameCombinedFiltersAsListAndIgnoresPageWindow() throws Exception {
        create("one", "STRING", "\"one\"");
        create("two", "STRING", "\"two\"");
        create("number", "INTEGER", "4");
        create("inactive", "STRING", "\"inactive\"");
        http.perform(post(ROOT + "/" + prefix + ".inactive/disable").with(auth("system.parameter.write")))
                .andExpect(status().isOk());
        String query = "?key=" + prefix + "&type=STRING&status=ACTIVE&size=1&page=1&sort=key&direction=desc&projection=summary";
        http.perform(get(ROOT + query).with(auth("system.parameter.read")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.totalElements").value(2));
        http.perform(get(ROOT + ":count" + query).with(auth("system.parameter.read"))
                        .header("X-Request-Id", "count-combined"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true))
                .andExpect(header().string("X-Request-Id", "count-combined"))
                .andExpect(jsonPath("$.requestId").value("count-combined"))
                .andExpect(jsonPath("$.data.totalElements").value(2))
                .andExpect(jsonPath("$.data.items").doesNotExist());
        http.perform(get(ROOT + ":count?key=" + prefix + "&type=STRING&status=ACTIVE&page=99&size=1")
                        .with(auth("system.parameter.read")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(2));
    }

    @Test
    void keywordMatchesKeyOrDescriptionAndTreatsWildcardsLiterally() throws Exception {
        create("title", "STRING", "\"one\"");
        create("description", "STRING", "\"two\"", "百分比%_!" + prefix + ".TITLE");
        create("number", "INTEGER", "4", prefix + ".title");
        var auth = auth("system.parameter.read");
        http.perform(get(ROOT).with(auth).param("keyword", " " + prefix.toUpperCase(java.util.Locale.ROOT) + ".TITLE ")
                        .param("type", "STRING").param("status", "ACTIVE").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(2))
                .andExpect(jsonPath("$.data.items[0].key").value(prefix + ".description"));
        http.perform(get(ROOT + ":count").with(auth).param("keyword", "百分比%_!" + prefix)
                        .param("type", "STRING").param("status", "ACTIVE"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1));
        http.perform(get(ROOT).with(auth).param("keyword", "%_!").param("key", prefix))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1));
        http.perform(get(ROOT + ":count").with(auth).param("keyword", "  ").param("key", prefix))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(3));
        http.perform(get(ROOT).with(auth).param("keyword", "x".repeat(201)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void legacyAliasAndEmptyCountPreserveLegalDetailKeys() throws Exception {
        create("count", "STRING", "\"detail\"");
        http.perform(post(ROOT).with(auth("system.parameter.write")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"key\":\"count\",\"type\":\"STRING\",\"value\":\"legal detail\"}"))
                .andExpect(status().isCreated());
        http.perform(get("/api/system-parameters:count?key=" + prefix)
                        .with(auth("system.parameter.read")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1));
        http.perform(get(ROOT + "/" + prefix + ".count").with(auth("system.parameter.read")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.value").value("detail"));
        http.perform(get(ROOT + "/count").with(auth("system.parameter.read")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.value").value("legal detail"));
        http.perform(get(ROOT + ":count?key=" + prefix + ".missing").with(auth("system.parameter.read")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(0));
    }

    @Test
    void countRejectsTheSameUnknownAndInvalidParametersAsList() throws Exception {
        for (String query : List.of("extra=x", "sort=value", "direction=sideways", "projection=bean", "page=-1", "size=0", "size=101", "type=TEXT", "status=DELETED", "public=yes", "key=INVALID")) {
            http.perform(get(ROOT + ":count?" + query).with(auth("system.parameter.read"))
                            .header("X-Request-Id", "count-invalid"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.success").value(false))
                    .andExpect(jsonPath("$.error.code").value("SUMMER_INVALID_ARGUMENT"))
                    .andExpect(header().string("X-Request-Id", "count-invalid"))
                    .andExpect(jsonPath("$.requestId").value("count-invalid"));
        }
    }

    @Test
    void countRejectsMissingReadScopeAndTenantSelectors() throws Exception {
        for (String path : List.of(ROOT + ":count?tenantId=ent-other", ROOT + ":count?tenantId=ent-acme&tenantId=ent-other")) {
            http.perform(get(path).with(auth("system.parameter.read")).header("X-Request-Id", "count-invalid-tenant"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("SUMMER_INVALID_ARGUMENT"))
                    .andExpect(jsonPath("$.requestId").value("count-invalid-tenant"));
        }
        http.perform(get("/api/v1/enterprises/ent-acme/system-parameters:count").with(auth("system.parameter.read")))
                .andExpect(status().isNotFound());
        http.perform(get(ROOT + ":count").with(auth("system.parameter.write")))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("SUMMER_FORBIDDEN"));
    }

    @Test
    void countAndListApplyTheSameMissingCurrentReadPermission() throws Exception {
        create("scoped", "STRING", "\"scoped\"");
        try {
            dataGrants.revokeRead("ent-acme", "count-fixture", "system-parameters");
            http.perform(get(ROOT + ":count?key=" + prefix).with(auth("system.parameter.read")))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(0));
            http.perform(get(ROOT + "?key=" + prefix).with(auth("system.parameter.read")))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(0))
                    .andExpect(jsonPath("$.data.items.length()").value(0));
            http.perform(get(ROOT + "/" + prefix + ".scoped").with(auth("system.parameter.read")))
                    .andExpect(status().isNotFound());
        } finally {
            dataGrants.data("ent-acme", "count-fixture", "system-parameters", "read", "TENANT_ALL");
        }
    }

    private void create(String suffix, String type, String value) throws Exception {
        create(suffix, type, value, "");
    }

    private void create(String suffix, String type, String value, String description) throws Exception {
        http.perform(post(ROOT).with(auth("system.parameter.write")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"key\":\"" + prefix + "." + suffix + "\",\"type\":\"" + type + "\",\"value\":" + value
                                + ",\"description\":\"" + description + "\"}"))
                .andExpect(status().isCreated());
    }

    private static RequestPostProcessor auth(String scope) {
        return org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()
                .jwt(jwt -> jwt.claim("scope", scope).subject("count-fixture").claim("enterprise_memberships", List.of(Map.of("enterpriseId", "ent-acme", "status", "ACTIVE"))))
                .authorities(new SimpleGrantedAuthority("SCOPE_" + scope));
    }
}
