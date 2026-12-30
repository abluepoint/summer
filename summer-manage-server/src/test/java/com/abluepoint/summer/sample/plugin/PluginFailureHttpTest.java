package com.abluepoint.summer.sample.plugin;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:plugin-failure-contract;MODE=MySQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.context.annotation.Import(com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture.class)
class PluginFailureHttpTest {
    @Autowired com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture current;
    @org.junit.jupiter.api.BeforeEach
    void grantExactPluginOperations() {
        for (String subject : java.util.List.of("plugin-admin", "user"))
            current.grantHandlers(com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain.platform(), subject,
                    (handler, path, method) -> handler.getBeanType() == PluginController.class
                            && path.startsWith("/api/v1/platform/plugins"));
    }

    @Autowired MockMvc mvc;

    @Test
    void requiresMatchingUploadAndPreservesFailureResponses() throws Exception {
        failure(register("{}"), platform(), 400, 12101, "pluginId, version and artifactDigest are required");
        failure(register("{\"pluginId\":\"customer-insights\",\"version\":\"1.0.0\",\"artifactDigest\":\"untrusted\"}"),
                platform(), 409, 32102, "Upload the matching plugin package before installation");
        failure(register("{}"), jwt().authorities(new SimpleGrantedAuthority("SCOPE_platform.plugins.write")),
                403, 20001, "Platform plugin capability denied");
        failure(register("{}"), jwt().jwt(token -> token.claim("scope", "platform.plugins.read")
                        .claim("platform_capabilities", List.of("platform.plugins.write")))
                        .authorities(new SimpleGrantedAuthority("SCOPE_platform.plugins.write")),
                403, 20001, "Platform plugin capability denied");
        failure(register("{\"pluginId\":\"customer-insights\",\"version\":\"1.0.0\",\"artifactDigest\":\"sha256:customer-insights-v1\"}"),
                platform(), 409, 32102, "Upload the matching plugin package before installation");
        mvc.perform(get("/api/v1/platform/plugins").with(platform()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty());
    }

    private MockHttpServletRequestBuilder register(String body) {
        return post("/api/v1/platform/plugins").contentType(MediaType.APPLICATION_JSON).content(body)
                .header("Idempotency-Key", java.util.UUID.randomUUID().toString()).header("If-Match", "\"0\"");
    }

    private ResultActions failure(MockHttpServletRequestBuilder request, RequestPostProcessor auth, int statusCode, int code, String message) throws Exception {
        return mvc.perform(request.with(auth).header("X-Request-Id", "plugin-failure-contract"))
                .andExpect(status().is(statusCode)).andExpect(header().string("X-Request-Id", "plugin-failure-contract"))
                .andExpect(jsonPath("$.data.error").isMap()).andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.data.error.message").value(message)).andExpect(jsonPath("$.data.error.violations").isEmpty())
                .andExpect(jsonPath("$.requestId").value("plugin-failure-contract"));
    }

    private RequestPostProcessor platform() {
        return jwt().jwt(token -> token.claim("scope", "platform.plugins.read platform.plugins.write").subject("plugin-admin").claim("platform_capabilities", List.of("platform.plugins.read", "platform.plugins.write")))
                .authorities(new SimpleGrantedAuthority("SCOPE_platform.plugins.read"), new SimpleGrantedAuthority("SCOPE_platform.plugins.write"));
    }
}
