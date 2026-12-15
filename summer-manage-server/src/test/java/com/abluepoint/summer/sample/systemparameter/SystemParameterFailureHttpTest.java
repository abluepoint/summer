package com.abluepoint.summer.sample.systemparameter;

import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import static org.mockito.Mockito.doThrow;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties="summer.sample.parameter-events.scheduling-enabled=false")
@AutoConfigureMockMvc
@org.springframework.context.annotation.Import({com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture.class})
@org.springframework.test.annotation.DirtiesContext
class SystemParameterFailureHttpTest {
    @Autowired com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture current;

    @Autowired org.springframework.jdbc.core.JdbcTemplate grantDb;
    @Autowired org.springframework.transaction.PlatformTransactionManager grantTransactions;
    @Autowired com.abluepoint.summer.sample.authorization.infrastructure.permission.ManagedInterfaceResources grantResources;
    private com.abluepoint.summer.sample.authorization.BusinessManagedAuthorizationTestFixture dataGrants;

    @org.junit.jupiter.api.AfterEach
    void releaseCurrentDataGrants() {
        if (publishedReadRole != null) current.revoke(Domain.platform(), "operator", publishedReadRole);
        if (dataGrants != null) dataGrants.close();
    }

    @org.junit.jupiter.api.BeforeEach
    void currentAuthorization() throws Exception {
        dataGrants = new com.abluepoint.summer.sample.authorization.BusinessManagedAuthorizationTestFixture(grantDb, grantTransactions, grantResources);
        dataGrants.data("ent-acme", "operator", "system-parameters", "create", "TENANT_ALL");
        dataGrants.data("ent-acme", "operator", "system-parameters", "read", "TENANT_ALL");
        dataGrants.data("ent-acme", "operator", "system-parameters", "update", "TENANT_ALL");
        current.grantHandlers(Domain.platform(), "operator", (handler, path, method) ->
                handler.getBeanType().getName().equals("com.abluepoint.summer.sample.systemparameter.SystemParameterController")
                        && java.util.Set.of(
                                "POST /api/system-parameters",
                                "GET /api/system-parameters/{key}",
                                "GET /api/system-parameters/{key}/versions",
                                "PATCH /api/system-parameters/{key}",
                                "POST /api/system-parameters/{key}/draft",
                                "POST /api/system-parameters/{key}/publish",
                                "POST /api/system-parameters/{key}/rollback",
                                "POST /api/system-parameters/{key}/deactivate",
                                "POST /api/system-parameters/{key}/enable",
                                "POST /api/system-parameters/{key}/disable")
                        .contains(method + " " + path));
        current.grantHandlers(Domain.platform(), "operator", (handler, path, method) ->
                handler.getBeanType().getName().equals("com.abluepoint.summer.sample.systemparameter.SystemParameterEventController")
                        && java.util.Set.of(
                                "GET /api/system-parameter-events",
                                "POST /api/system-parameter-events/{eventId}/retry")
                        .contains(method + " " + path));
        publishedReadRole = current.grantHandlers(Domain.platform(), "operator", (handler, path, method) ->
                handler.getBeanType().getName().equals("com.abluepoint.summer.sample.systemparameter.SystemParameterController")
                        && java.util.Set.of("GET /api/v1/platform/system-parameters/{key}").contains(method + " " + path));
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired PublishedParameterReader published;
    private String publishedReadRole;
    @MockitoBean StringRedisTemplate redis;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    com.abluepoint.summer.sample.authorization.BusinessDataScopes statusScopes;
    private static final String ROOT = "/api/system-parameters/";

    @BeforeEach
    void unavailableRedis() {
        // Exercise the real database path without spending the HTTP contract's timeout on Redis connection setup.
        doThrow(new RedisConnectionFailureException("Redis unavailable in HTTP contract fixture"))
                .when(redis).opsForValue();
    }

    @Test
    void invalidCreateKeepsOrderedFieldReasonsAndCreatesNoParameter() throws Exception {
        failure(post("/api/system-parameters").content("""
                {"key":"contract.invalid","type":"BOOLEAN","value":"wrong","pattern":"x"}
                """), 400, 11501, "System parameter validation failed")
                .andExpect(jsonPath("$.data.error.violations.length()").value(2))
                .andExpect(jsonPath("$.data.error.violations[0].field").value("pattern"))
                .andExpect(jsonPath("$.data.error.violations[0].message").value("is only supported for string parameters"))
                .andExpect(jsonPath("$.data.error.violations[1].field").value("value"))
                .andExpect(jsonPath("$.data.error.violations[1].message").value("must be true or false"));
        failure(get(ROOT + "contract.invalid"), 404, 30000, "System parameter not found: contract.invalid");
    }

    @Test
    void duplicateStaleAndInvalidUpdatesLeaveValueAndVersionUnchanged() throws Exception {
        create("contract.update");
        failure(patch(ROOT + "contract.update").locale(java.util.Locale.SIMPLIFIED_CHINESE)
                .content("{\"version\":1,\"value\":30}"), 409, 31503, "系统参数已变更，请刷新后核对")
                .andExpect(jsonPath("$.data.error.recoveryAction").value("REFRESH"));
        failure(post("/api/system-parameters").content(createBody("contract.update")), 409,
                31502, "System parameter key is already in use");
        failure(patch(ROOT + "contract.update").content("{\"version\":1,\"value\":30}"), 409,
                31503, "The system parameter was changed by another request")
                .andExpect(jsonPath("$.data.error.recoveryAction").value("REFRESH"))
                .andExpect(result -> org.assertj.core.api.Assertions.assertThat(result.getResolvedException()).isNull());
        failure(patch(ROOT + "contract.update").content("{\"version\":0,\"value\":1.5}"),
                400, 11501, "System parameter validation failed")
                .andExpect(jsonPath("$.data.error.violations.length()").value(1))
                .andExpect(jsonPath("$.data.error.violations[0].field").value("value"))
                .andExpect(jsonPath("$.data.error.violations[0].message").value("must be an integer"));
        unchanged("contract.update", 1);
    }

    @Test
    void optimisticFailureAfterSqlRollsBackAndMatchesTheDirectVersionConflict() throws Exception {
        String key = "contract.after-update";
        create(key);
        var conflict = new org.springframework.orm.ObjectOptimisticLockingFailureException(SystemParameterEntity.class, key);
        org.mockito.Mockito.doAnswer(invocation -> {
            invocation.callRealMethod();
            throw conflict;
        }).when(statusScopes).update(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq(SystemParameterEntity.class), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq("version"),
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyMap());
        failure(patch(ROOT + key).content("{\"version\":0,\"value\":30}"), 409, 31503,
                "The system parameter was changed by another request")
                .andExpect(result -> org.assertj.core.api.Assertions.assertThat(result.getResolvedException())
                        .hasCause(conflict));
        unchanged(key, 1);
    }

    @Test
    void managementMissingEntriesPreserveKeyMessage() throws Exception {
        String key = "contract.absent";
        for (var request : List.of(get(ROOT + key), get(ROOT + key + "/versions"),
                patch(ROOT + key).content("{\"version\":0,\"value\":30}"),
                post(ROOT + key + "/draft").content("{\"baseVersion\":0,\"idempotencyKey\":\"absent-draft\"}"),
                post(ROOT + key + "/publish").content(command(0, 0, "absent-publish")),
                post(ROOT + key + "/rollback").content(command(0, 0, "absent-rollback")),
                post(ROOT + key + "/deactivate").content(command(0, 0, "absent-deactivate")),
                post(ROOT + key + "/enable"), post(ROOT + key + "/disable"))) {
            failure(request, 404, 30000, "System parameter not found: " + key)
                    .andExpect(jsonPath("$.data.error.violations").isEmpty());
        }
    }

    @Test
    void retiredPublicAndOverrideRoutesDoNotExposeParameterValues() throws Exception {
        create("contract.single");
        for (String path : List.of(
                "/public/system-parameters/contract.single",
                "/public/enterprises/ent-acme/system-parameters/contract.single")) {
            // These routes are retired. The native 404 has no application response envelope.
            mvc.perform(get(path).with(reader())).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.data").doesNotExist());
        }
        mvc.perform(put(ROOT + "contract.single/overrides/_tenant").with(writer())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"value\":30}"))
                .andExpect(status().isNotFound());
        unchanged("contract.single", 1);
    }

    @Test
    void staleReleaseCommandsAndDraftValidationDoNotCreateRevisions() throws Exception {
        String key = "contract.stale";
        create(key);
        failure(post(ROOT + key + "/draft").content("{\"baseVersion\":1,\"idempotencyKey\":\"stale-draft\"}"),
                409, 31503, "The system parameter was changed by another request");
        for (String operation : List.of("publish", "rollback", "deactivate")) {
            failure(post(ROOT + key + "/" + operation).content(command(0, 1, "stale-" + operation)),
                    409, 31503, "The system parameter was changed by another request");
        }
        failure(post(ROOT + key + "/draft").content("{\"baseVersion\":0,\"value\":1.5,\"idempotencyKey\":\"invalid-draft\"}"),
                400, 11501, "System parameter release validation failed")
                .andExpect(jsonPath("$.data.error.violations[0].field").value("value"))
                .andExpect(jsonPath("$.data.error.violations[0].message").value("must be an integer"));
        unchanged(key, 1);
    }

    @Test
    void idempotencyKeyDistinguishesRetryFromDifferentDraftAndDifferentAction() throws Exception {
        String key = "contract.release-replay";
        create(key);
        String draft = "{\"value\":33,\"baseVersion\":0,\"idempotencyKey\":\"once\"}";
        for (int i = 0; i < 2; i++) {
            mvc.perform(post(ROOT + key + "/draft").with(writer()).contentType(MediaType.APPLICATION_JSON).content(draft))
                    .andExpect(status().isCreated()).andExpect(jsonPath("$.code").value(10000));
        }
        failure(post(ROOT + key + "/draft").content(draft.replace("33", "34")), 409, 30002, "Idempotency key reused");
        failure(post(ROOT + key + "/publish").content(command(1, 0, "once")), 409, 30002, "Idempotency key reused");
        unchanged(key, 2);
    }

    @Test
    void invalidRevisionAndIdempotencyFieldsIdentifyTheInvalidInput() throws Exception {
        String key = "contract.release-fields";
        create(key);
        for (String operation : List.of("draft", "publish", "rollback", "deactivate")) {
            failure(post(ROOT + key + "/" + operation).content("{\"baseVersion\":0,\"expectedVersion\":0,\"idempotencyKey\":\" \"}"),
                    400, 11805, "idempotencyKey is required")
                    .andExpect(jsonPath("$.data.error.violations[0].field").value("idempotencyKey"))
                    .andExpect(jsonPath("$.data.error.violations[0].message").value("idempotencyKey is required"));
        }
        for (String operation : List.of("publish", "rollback")) {
            for (String revision : List.of("null", "-1")) {
                failure(post(ROOT + key + "/" + operation).content("{\"revision\":" + revision +
                                ",\"expectedVersion\":0,\"idempotencyKey\":\"invalid-" + operation + revision + "\"}"),
                        400, 11501, "revision is required")
                        .andExpect(jsonPath("$.data.error.violations.length()").value(1))
                        .andExpect(jsonPath("$.data.error.violations[0].field").value("request"))
                        .andExpect(jsonPath("$.data.error.violations[0].message").value("revision is required"));
            }
        }
        unchanged(key, 1);
    }

    @Test
    void missingRevisionAndReleaseStateConflictsRetainTheirDistinctMessages() throws Exception {
        String key = "contract.release-state";
        create(key);
        for (String operation : List.of("publish", "rollback")) {
            failure(post(ROOT + key + "/" + operation).content(command(999, 0, "missing-" + operation)),
                    404, 30000, "System parameter version not found: " + key + ":999");
        }
        mvc.perform(post(ROOT + key + "/draft").with(writer()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"baseVersion\":0,\"value\":30,\"idempotencyKey\":\"state-draft\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.revision").value(1));
        failure(post(ROOT + key + "/publish").content(command(0, 0, "not-draft")),
                409, 31503, "Only a draft can be published");
        failure(post(ROOT + key + "/rollback").content(command(1, 0, "is-draft")),
                409, 31503, "Draft versions cannot be rolled back to");
        unchanged(key, 2);
    }

    @Test
    void missingAndFormerEnterpriseEventRetryStayNotFoundWithoutMutatingTheEvent() throws Exception {
        failure(post("/api/system-parameter-events/unknown-event/retry"), 404,
                30000, "System parameter event not found: unknown-event");
        create("contract.event");
        var events = mvc.perform(get("/api/system-parameter-events").queryParam("key", "contract.event").with(reader()))
                .andExpect(status().isOk()).andReturn();
        var before = json.readTree(events.getResponse().getContentAsString()).path("data").path("items").get(0);
        String id = before.path("eventId").asString();
        var storedBefore = eventState(id);
        mvc.perform(post("/api/v1/enterprises/ent-other/system-parameter-events/" + id + "/retry")
                        .header("X-Request-Id", "other-event").with(actor("ent-other", "SCOPE_system.parameter.write")))
                .andExpect(status().isNotFound())
                .andExpect(header().string("X-Request-Id", "other-event"));
        org.assertj.core.api.Assertions.assertThat(eventState(id)).isEqualTo(storedBefore);
        mvc.perform(get("/api/system-parameter-events").queryParam("key", "contract.event").with(reader()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].status").value(before.path("status").asString()))
                .andExpect(jsonPath("$.data.items[0].attempts").value(before.path("attempts").asInt()));
    }

    @Test
    void publishedReaderRecoversOnlyAbsenceAndKeepsPermissionFailuresVisible() throws Exception {
        create("contract.reader-inactive");
        mvc.perform(post(ROOT + "contract.reader-inactive/disable").with(writer())).andExpect(status().isOk());
        create("contract.reader-active");
        var token = org.springframework.security.oauth2.jwt.Jwt.withTokenValue("reader-contract")
                .header("alg", "RS256").subject("operator").claim("scope", "system.parameter.read")
                .claim("enterprise_memberships", List.of(Map.of("enterpriseId", "ent-acme", "status", "ACTIVE"))).build();
        var auth = new org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken(token,
                List.of(new SimpleGrantedAuthority("SCOPE_system.parameter.read")));
        org.assertj.core.api.Assertions.assertThat(published.read("contract.reader-absent", auth)).isEmpty();
        org.assertj.core.api.Assertions.assertThat(published.read("contract.reader-inactive", auth)).isEmpty();
        org.assertj.core.api.Assertions.assertThat(published.read("contract.reader-active", auth)).hasValue(new PublishedParameterReader.Value(25, 0));
        var rawScopeMissing = org.springframework.security.oauth2.jwt.Jwt.withTokenValue("reader-no-delegation")
                .header("alg", "RS256").subject("operator").claim("scope", "openid")
                .claim("enterprise_memberships", List.of(Map.of("enterpriseId", "ent-acme", "status", "ACTIVE"))).build();
        var authorityOnly = new org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken(
                rawScopeMissing, List.of(new SimpleGrantedAuthority("SCOPE_system.parameter.read")));
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> published.read("contract.reader-active", authorityOnly))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        current.revoke(Domain.platform(), "operator", publishedReadRole);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> published.read("contract.reader-active", auth))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        publishedReadRole = current.grantHandlers(Domain.platform(), "operator", (handler, path, method) ->
                handler.getBeanType().getName().equals("com.abluepoint.summer.sample.systemparameter.SystemParameterController")
                        && method.equals("GET") && path.equals("/api/v1/platform/system-parameters/{key}"));
        org.assertj.core.api.Assertions.assertThat(published.read("contract.reader-active", auth))
                .hasValue(new PublishedParameterReader.Value(25, 0));
        var deniedToken = org.springframework.security.oauth2.jwt.Jwt.withTokenValue("denied-contract")
                .header("alg", "RS256").subject("unrelated-reader").claim("enterprise_memberships", List.of()).build();
        var denied = new org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken(deniedToken, List.of());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> published.read("contract.reader-active", denied))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
    }

    @Test
    void concurrentStatusRequestsKeepOptimisticConflictsAndCommitOnlySuccessfulChanges() throws Exception {
        for (String operation : List.of("enable", "disable")) {
            String key = "contract.concurrent-" + operation;
            create(key);
            var readPair = new java.util.concurrent.CyclicBarrier(2);
            var readCount = new java.util.concurrent.atomic.AtomicInteger();
            var observedVersions = new java.util.concurrent.ConcurrentLinkedQueue<Long>();
            try {
                org.mockito.Mockito.doAnswer(invocation -> {
                    // Complete the actual current DATA authorization and SQL version read first.
                    Object value = invocation.callRealMethod();
                    if (value instanceof Long version && readCount.getAndIncrement() < 2) {
                        observedVersions.add(version);
                        readPair.await(10, java.util.concurrent.TimeUnit.SECONDS);
                    }
                    return value;
                }).when(statusScopes).read(org.mockito.ArgumentMatchers.eq("platform"),
                        org.mockito.ArgumentMatchers.eq("system-parameters"), org.mockito.ArgumentMatchers.eq("update"),
                        org.mockito.ArgumentMatchers.any(org.springframework.security.core.Authentication.class),
                        org.mockito.ArgumentMatchers.any());
                int successful = 0;
                int conflicts = 0;
                try (var executor = java.util.concurrent.Executors.newFixedThreadPool(8)) {
                    for (int attempt = 0; attempt < 3 && conflicts == 0; attempt++) {
                        var start = new java.util.concurrent.CountDownLatch(1);
                        var futures = new java.util.ArrayList<java.util.concurrent.Future<org.springframework.mock.web.MockHttpServletResponse>>();
                        for (int index = 0; index < 8; index++) {
                            String correlation = "status-" + operation + "-" + attempt + "-" + index;
                            futures.add(executor.submit(() -> {
                                start.await();
                                return mvc.perform(post(ROOT + key + "/" + operation).with(writer())
                                        .header("X-Request-Id", correlation)).andReturn().getResponse();
                            }));
                        }
                        start.countDown();
                        for (var future : futures) {
                            var response = future.get(20, java.util.concurrent.TimeUnit.SECONDS);
                            org.assertj.core.api.Assertions.assertThat(response.getStatus()).isIn(200, 409);
                            var body = json.readTree(response.getContentAsString());
                            org.assertj.core.api.Assertions.assertThat(body.path("requestId").asString())
                                    .isNotBlank().startsWith("status-" + operation + "-").isEqualTo(response.getHeader("X-Request-Id"));
                            if (response.getStatus() == 200) successful++;
                            else {
                                conflicts++;
                                org.assertj.core.api.Assertions.assertThat(body.path("code").intValue())
                                        .isEqualTo(31503);
                                org.assertj.core.api.Assertions.assertThat(body.path("data").path("error").path("message").asString())
                                        .isEqualTo("The system parameter was changed by another request");
                                org.assertj.core.api.Assertions.assertThat(body.path("data").path("error").path("violations").size()).isZero();
                            }
                        }
                    }
                }
                org.assertj.core.api.Assertions.assertThat(observedVersions).hasSize(2).containsOnly(0L);
                org.assertj.core.api.Assertions.assertThat(conflicts).as(operation + " produces a real optimistic conflict").isPositive();
                mvc.perform(get(ROOT + key).with(reader())).andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.value").value(25))
                        .andExpect(jsonPath("$.data.version").value(successful))
                        .andExpect(jsonPath("$.data.status").value(operation.equals("enable") ? "ACTIVE" : "INACTIVE"));
            } finally {
                org.mockito.Mockito.reset(statusScopes);
            }
        }
    }

    private List<String> eventState(String eventId) {
        return grantDb.queryForObject("select * from summer_system_parameter_outbox where event_id=?", (row, number) -> {
            var values = new java.util.ArrayList<String>();
            for (int column = 1; column <= row.getMetaData().getColumnCount(); column++) values.add(row.getString(column));
            return values;
        }, eventId);
    }

    private ResultActions failure(MockHttpServletRequestBuilder request, int status, int code, String message) throws Exception {
        return mvc.perform(request.with(writer()).header("X-Request-Id", "parameter-contract").with(value -> {
                    if (value.getContentLengthLong() > 0) value.setContentType(MediaType.APPLICATION_JSON_VALUE);
                    return value;
                }))
                .andExpect(status().is(status)).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.data.error").isMap()).andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.data.error.message").value(message)).andExpect(jsonPath("$.requestId").value("parameter-contract"))
                .andExpect(header().string("X-Request-Id", "parameter-contract"))
                .andExpect(jsonPath("$.data.error.cause").doesNotExist()).andExpect(jsonPath("$.data.error.context").doesNotExist());
    }
    private void create(String key) throws Exception {
        mvc.perform(post("/api/system-parameters").with(writer()).contentType(MediaType.APPLICATION_JSON)
                .content(createBody(key))).andExpect(status().isCreated());
    }
    private static String createBody(String key) {
        return "{\"key\":\"" + key + "\",\"type\":\"INTEGER\",\"value\":25}";
    }
    private void unchanged(String key, int revisions) throws Exception {
        mvc.perform(get(ROOT + key).with(reader())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.value").value(25)).andExpect(jsonPath("$.data.version").value(0));
        mvc.perform(get(ROOT + key + "/versions").with(reader())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(revisions)).andExpect(jsonPath("$.data.currentVersion").value(0));
    }
    private static String command(long revision, long version, String idempotency) {
        return "{\"revision\":" + revision + ",\"expectedVersion\":" + version + ",\"idempotencyKey\":\"" + idempotency + "\"}";
    }
    private static RequestPostProcessor writer() { return actor("ent-acme", "SCOPE_system.parameter.write", "SCOPE_system.parameter.read"); }
    private static RequestPostProcessor reader() { return actor("ent-acme", "SCOPE_system.parameter.read"); }
    private static RequestPostProcessor actor(String tenant, String... scopes) {
        return jwt().jwt(token -> token.subject("operator").claim("scope", java.util.Arrays.stream(scopes).map(s -> s.replaceFirst("^SCOPE_", "")).collect(java.util.stream.Collectors.joining(" "))).claim("enterprise_memberships",
                List.of(Map.of("enterpriseId", tenant, "status", "ACTIVE"))))
                .authorities(java.util.Arrays.stream(scopes).map(SimpleGrantedAuthority::new).toArray(SimpleGrantedAuthority[]::new));
    }
}
