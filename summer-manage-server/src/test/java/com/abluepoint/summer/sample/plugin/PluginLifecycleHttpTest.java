package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:plugin-lifecycle;MODE=MySQL;DB_CLOSE_DELAY=0;DB_CLOSE_ON_EXIT=FALSE",
        "summer.plugin.enabled=false"})
@AutoConfigureMockMvc
@DirtiesContext
@Import(CurrentManagedAuthorizationTestFixture.class)
class PluginLifecycleHttpTest {
    private static final String BASE = "/api/v1/platform/plugins";
    private static final String OLD = BASE + "/customer-insights";
    @Autowired CurrentManagedAuthorizationTestFixture grants;
    @Autowired JdbcTemplate db;
    @Autowired MockMvc mvc;
    @Autowired PluginService plugins;

    @BeforeEach void grantManagement() {
        grants.grantHandlers(Domain.platform(), "platform-admin", (handler, path, method) ->
                handler.getBeanType() == PluginController.class && path.startsWith(BASE));
    }

    @Test void disabledOsgiNeverFallsBackToApplicationPlugins() throws Exception {
        mvc.perform(post(BASE).with(platform()).contentType(MediaType.APPLICATION_JSON)
                        .header("If-Match", "\"0\"").header("Idempotency-Key", "old")
                        .content("{\"pluginId\":\"customer-insights\",\"version\":\"1.0.0\",\"artifactDigest\":\"sha256:customer-insights-v1\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(32102));
        mvc.perform(get(BASE).with(platform())).andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty());
    }

    @Test void callerCannotSelectAnotherSource() throws Exception {
        mvc.perform(post(BASE).with(platform()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pluginId\":\"other\",\"version\":\"1.0.0\",\"artifactDigest\":\"untrusted\",\"source\":\"BUILTIN\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test void strayLegacyRowCannotBeListedDiagnosedOrMutated() throws Exception {
        // H2 create-drop deliberately lacks the Flyway check, exercising the application boundary separately.
        db.update("""
                insert into summer_plugin(plugin_id,version,artifact_digest,status,trusted_flag,diagnostic,
                revision,created_at,updated_at,plugin_source,install_id) values ('customer-insights','1.0.0',
                'sha256:customer-insights-v1','INCOMPATIBLE',true,'old',9,current_timestamp,current_timestamp,
                'BUILTIN','invalid-installation')
                """);
        try {
            assertThat(plugins.pluginsReady()).isTrue();
            mvc.perform(get(BASE).with(platform())).andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty());
            mvc.perform(get(OLD + "/diagnostic").with(platform())).andExpect(status().isConflict());
            for (String action : List.of("enable","disable","upgrade")) {
                var request = post(OLD + ":" + action).with(platform())
                        .header("If-Match", "\"9\"").header("Idempotency-Key", "legacy-" + action);
                if (action.equals("upgrade"))
                    request.contentType(MediaType.APPLICATION_JSON).content("{\"version\":\"2.0.0\",\"artifactDigest\":\"old\"}");
                mvc.perform(request).andExpect(status().isConflict());
            }
            assertThat(db.queryForObject("select revision from summer_plugin where plugin_id='customer-insights'", Long.class))
                    .isEqualTo(9);
        } finally {
            db.update("delete from summer_plugin where plugin_id='customer-insights'");
        }
    }

    @Test void invalidRegistrationUsesTheSampleBusinessNamespace() throws Exception {
        mvc.perform(post(BASE).with(platform()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pluginId\":\"INVALID\",\"version\":\"\",\"artifactDigest\":\"x\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(12101));
    }

    @Test void ungrantedOperatorCannotReadOrRegister() throws Exception {
        mvc.perform(get(BASE).with(jwt().jwt(t -> t.subject("other")))).andExpect(status().isForbidden());
        mvc.perform(post(BASE).with(jwt().jwt(t -> t.subject("other"))).contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isForbidden());
    }

    private static RequestPostProcessor platform() {
        return jwt().jwt(t -> t.subject("platform-admin").claim("scope","platform.plugins.read platform.plugins.write")
                .claim("platform_capabilities",List.of("platform.plugins.read","platform.plugins.write")))
                .authorities(new SimpleGrantedAuthority("SCOPE_platform.plugins.read"),
                        new SimpleGrantedAuthority("SCOPE_platform.plugins.write"));
    }
}
