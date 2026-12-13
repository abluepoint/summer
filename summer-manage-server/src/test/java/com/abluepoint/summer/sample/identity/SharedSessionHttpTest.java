package com.abluepoint.summer.sample.identity;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "summer.sample.session-index.enabled=true",
        "summer.security.storage.session=redis",
        "spring.session.store-type=redis",
        "spring.data.redis.host=${SUMMER_REDIS_HOST:127.0.0.1}",
        "spring.data.redis.port=${SUMMER_REDIS_PORT:6379}",
        "spring.data.redis.username=${SUMMER_REDIS_USERNAME:default}",
        "spring.data.redis.password=${SUMMER_REDIS_PASSWORD:}",
        "spring.data.redis.database=${SUMMER_TEST_REDIS_DATABASE:15}",
        "summer.sample.session-index.timeout-ms=2000",
        "summer.sample.session-index.retries=1",
        "summer.sample.session-index.failure-threshold=3",
        "summer.sample.session-index.open-duration-ms=1000"
})
@org.springframework.context.annotation.Import(com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture.class)
class SharedSessionHttpTest {
    @Autowired com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture current;
    @org.junit.jupiter.api.BeforeEach
    void grantExactCurrentOperations() {
        for (String subject : java.util.List.of("operator", "owner", "other"))
            current.grantHandlers(com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain.platform(), subject,
                    (handler, path, method) -> handler.getBeanType().getName().equals("com.abluepoint.summer.sample.identity.SessionController")
                            && java.util.Set.of("sessions GET /api/v1/sessions", "revoke DELETE /api/v1/sessions/{reference}")
                                    .contains(handler.getMethod().getName() + " " + method + " " + path));
        current.grantHandlers(com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain.platform(), "reader",
                (handler, path, method) -> handler.getBeanType().getName().equals("com.abluepoint.summer.sample.identity.SessionController")
                        && handler.getMethod().getName().equals("sessions") && method.equals("GET")
                        && path.equals("/api/v1/sessions"));
    }


    private static final String TEST_NAMESPACE = "summer:test:shared-session:" + java.util.UUID.randomUUID();

    @org.springframework.test.context.DynamicPropertySource
    static void redisNamespace(org.springframework.test.context.DynamicPropertyRegistry registry) {
        registry.add("spring.session.data.redis.namespace", () -> TEST_NAMESPACE + ":servlet");
        registry.add("summer.sample.session-index.namespace", () -> TEST_NAMESPACE + ":index");
    }

    @Autowired org.springframework.data.redis.core.StringRedisTemplate redis;
    @Autowired SessionIndexService sessionIndex;
    MockMvc mockMvc;
    @Autowired org.springframework.web.context.WebApplicationContext application;

    @org.junit.jupiter.api.BeforeEach
    void securityChain() {
        // These index/controller contracts use an existing servlet session.
        // Real Spring Session filter + cross-container cookies are exercised by SharedSessionNodesHttpTest.
        mockMvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(application)
                .apply(org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity()).build();
    }

    @org.junit.jupiter.api.AfterEach
    void removeTestSessions() {
        java.util.Set<String> keys = redis.keys(TEST_NAMESPACE + ":*");
        if (keys != null && !keys.isEmpty()) redis.delete(keys);
    }

    @Test
    void onlyExplicitSameOriginInputRefreshesTheDeadline() throws Exception {
        var session = authenticatedSession("operator", "SCOPE_platform.capabilities.read");
        session.setMaxInactiveInterval(1800);
        String header = "X-Summer-Activity-Age-Ms";
        var before = sessionIndex.load(session.getId());
        mockMvc.perform(get("/api/v1/session").session(session)).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/session").session(session).header(header, "0")
                .header("Sec-Fetch-Site", "cross-site")).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/session").session(session).header(header, "-1")
                .header("Sec-Fetch-Site", "same-origin")).andExpect(status().isBadRequest());
        org.assertj.core.api.Assertions.assertThat(sessionIndex.load(session.getId()).expiresAt()).isEqualTo(before.expiresAt());
        mockMvc.perform(get("/api/v1/session").session(session).header(header, "0")
                .header("Sec-Fetch-Site", "same-origin")).andExpect(status().isOk());
        var after = sessionIndex.load(session.getId());
        org.assertj.core.api.Assertions.assertThat(after.lastSeenAt()).isAfter(before.lastSeenAt());
        org.assertj.core.api.Assertions.assertThat(after.expiresAt()).isEqualTo(after.lastSeenAt().plusSeconds(1800));
        sessionIndex.revokePersonal(after.sessionRef(), "operator");
        org.assertj.core.api.Assertions.assertThat(sessionIndex.touch(session.getId(), 1800, 0)).isNull();
    }

    @Test
    void indexesTheCurrentSessionWithoutExposingTheServletSessionId() throws Exception {
        MockHttpSession session = authenticatedSession("operator",
                "SCOPE_platform.capabilities.read", "SCOPE_platform.capabilities.write");

        mockMvc.perform(get("/api/v1/session").session(session))
                .andExpect(status().isOk());

        MvcResult result = mockMvc.perform(get("/api/v1/sessions").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.availability").value("AVAILABLE"))
                .andExpect(jsonPath("$.data.items[0].sessionRef", not(is(session.getId()))))
                .andExpect(jsonPath("$.data.items[0].sessionRef").isString())
                .andExpect(jsonPath("$.data.items[0].principal").value("operator"))
                .andExpect(jsonPath("$.data.items[0].device.operatingSystem").value("Windows"))
                .andExpect(jsonPath("$.data.items[0].device.browser").value("Edge"))
                .andReturn();

        String body = result.getResponse().getContentAsString();
        org.assertj.core.api.Assertions.assertThat(body).doesNotContain(session.getId());
        org.assertj.core.api.Assertions.assertThat(body).doesNotContain("local-console-session");
    }

    @Test
    void revokingAListedSessionMakesTheSessionEndpointRejectIt() throws Exception {
        MockHttpSession session = authenticatedSession("operator",
                "SCOPE_platform.capabilities.read", "SCOPE_platform.capabilities.write");
        String originalSessionId = session.getId();
        mockMvc.perform(get("/api/v1/session").session(session))
                .andExpect(status().isOk());
        MvcResult listed = mockMvc.perform(get("/api/v1/sessions").session(session))
                .andExpect(status().isOk()).andReturn();
        String reference = JsonPath.read(listed.getResponse().getContentAsString(), "$.data.items[0].sessionRef");
        org.assertj.core.api.Assertions.assertThat(reference).isEqualTo(SessionIndexService.reference(session.getId()));
        mockMvc.perform(delete("/api/v1/sessions/{reference}", reference).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REVOKED"));
        org.assertj.core.api.Assertions.assertThat(session.getId()).isEqualTo(originalSessionId);
        org.assertj.core.api.Assertions.assertThat(sessionIndex.load(originalSessionId).status()).isEqualTo("REVOKED");
        mockMvc.perform(get("/api/v1/session").session(session))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("SUMMER_UNAUTHORIZED"));
    }

    @Test
    void rejectsARevokeFromAUserWithoutSessionWriteCapability() throws Exception {
        MockHttpSession session = authenticatedSession("reader", "SCOPE_platform.capabilities.read");
        mockMvc.perform(get("/api/v1/session").session(session))
                .andExpect(status().isOk());
        MvcResult listed = mockMvc.perform(get("/api/v1/sessions").session(session))
                .andExpect(status().isOk()).andReturn();
        String reference = JsonPath.read(listed.getResponse().getContentAsString(), "$.data.items[0].sessionRef");

        // Isolate the native delegated-write refusal after real current interface authorization.
        var domain = com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain.platform();
        String role = current.grantHandlers(domain, "reader", (handler, path, method) ->
                handler.getBeanType().getName().equals("com.abluepoint.summer.sample.identity.SessionController")
                        && handler.getMethod().getName().equals("revoke") && method.equals("DELETE")
                        && path.equals("/api/v1/sessions/{reference}"));
        try {
            mockMvc.perform(delete("/api/v1/sessions/{reference}", reference).session(session))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error.code").value("SUMMER_FORBIDDEN"))
                    .andExpect(jsonPath("$.error.message").value("Session write capability denied"))
                    .andExpect(result -> {
                        var failure = org.junit.jupiter.api.Assertions.assertInstanceOf(
                                com.abluepoint.summer.common.error.SummerException.class, result.getResolvedException());
                        var cause = org.junit.jupiter.api.Assertions.assertInstanceOf(
                                org.springframework.security.access.AccessDeniedException.class, failure.getCause());
                        org.junit.jupiter.api.Assertions.assertEquals("Session write capability denied", cause.getMessage());
                    });
        } finally {
            current.revoke(domain, "reader", role);
        }
    }

    @Test
    void preventsAWriterFromRevokingAnotherPrincipalsSession() throws Exception {
        MockHttpSession ownerSession = authenticatedSession("owner",
                "SCOPE_platform.capabilities.read", "SCOPE_platform.capabilities.write");
        mockMvc.perform(get("/api/v1/session").session(ownerSession)).andExpect(status().isOk());
        MvcResult listed = mockMvc.perform(get("/api/v1/sessions").session(ownerSession)).andExpect(status().isOk()).andReturn();
        String reference = JsonPath.read(listed.getResponse().getContentAsString(), "$.data.items[0].sessionRef");

        var other = SecurityMockMvcRequestPostProcessors.jwt().jwt(jwt -> jwt.subject("other").claim("scope", "platform.capabilities.read platform.capabilities.write"))
                .authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_platform.capabilities.read"), new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_platform.capabilities.write"));
        mockMvc.perform(delete("/api/v1/sessions/{reference}", reference).with(other))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("SUMMER_FORBIDDEN"))
                .andExpect(jsonPath("$.error.message").value("Session belongs to another principal"))
                .andExpect(result -> {
                    var failure = org.junit.jupiter.api.Assertions.assertInstanceOf(
                            com.abluepoint.summer.common.error.SummerException.class, result.getResolvedException());
                    var cause = org.junit.jupiter.api.Assertions.assertInstanceOf(
                            org.springframework.security.access.AccessDeniedException.class, failure.getCause());
                    org.junit.jupiter.api.Assertions.assertEquals("Session belongs to another principal", cause.getMessage());
                });
        org.assertj.core.api.Assertions.assertThat(sessionIndex.load(ownerSession.getId()).status()).isEqualTo("ACTIVE");
        mockMvc.perform(get("/api/v1/session").session(ownerSession)).andExpect(status().isOk());
    }

    @Test
    void rejectsMalformedSessionReferencesBeforeRedisAccess() throws Exception {
        var operator = SecurityMockMvcRequestPostProcessors.jwt().jwt(jwt -> jwt.subject("operator").claim("scope", "platform.capabilities.read platform.capabilities.write")).authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_platform.capabilities.read"), new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_platform.capabilities.write"));
        mockMvc.perform(delete("/api/v1/sessions/not-a-session-reference").with(operator))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("SUMMER_SESSION_REFERENCE_INVALID"))
                .andExpect(jsonPath("$.error.message").value(containsString("session reference")));
    }

    private MockHttpSession authenticatedSession(String principal, String... authorities) {
        MockHttpSession session = new MockHttpSession(null, java.util.UUID.randomUUID().toString());
        var jwt = org.springframework.security.oauth2.jwt.Jwt.withTokenValue("test-session-context")
                .header("alg", "none").subject(principal)
                .claim("scope", java.util.Arrays.stream(authorities).filter(value -> value.startsWith("SCOPE_"))
                        .map(value -> value.substring("SCOPE_".length())).collect(java.util.stream.Collectors.joining(" ")))
                .build();
        var authentication = new org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken(
                jwt, java.util.Arrays.stream(authorities)
                        .map(org.springframework.security.core.authority.SimpleGrantedAuthority::new).toList());
        var context = org.springframework.security.core.context.SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        // Model an existing servlet login, without injecting a fresh authentication on every request.
        session.setAttribute(org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        request.setSession(session);
        request.addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0) Chrome/131.0 Safari/537.36 Edg/131.0");
        sessionIndex.ensureCurrent(request, authentication);
        return session;
    }
}
