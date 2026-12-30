package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.plugin.api.PluginRelease;
import com.abluepoint.summer.plugin.api.PluginRuntime;
import com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:springplugin;MODE=MySQL;DB_CLOSE_DELAY=0",
        "summer.plugin.enabled=true"})
@AutoConfigureMockMvc
@Import(CurrentManagedAuthorizationTestFixture.class)
@DirtiesContext
class SpringPluginHttpTest {
    private static final String BASE = "/api/v1/platform/plugins";
    private static final String PLUGIN = BASE + "/hello-spring";
    private static final String URL = "/api/v1/enterprises/ent-acme/plugins/hello-spring/greetings";
    private static final String WRITE = "enterprise.plugins.write";
    private static final String READ = "enterprise.plugins.read";
    private static final String ADMIN = "platform.plugins.write";
    @TempDir static Path store;
    private static byte[] bytes;
    private static PluginRelease release;
    private String install;

    @DynamicPropertySource static void configure(DynamicPropertyRegistry props) throws Exception {
        try (var jar = SpringPluginHttpTest.class.getResourceAsStream("/fixtures/hello-spring.jar")) {
            bytes = jar.readAllBytes();
        }
        var hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        release = new PluginRelease("example", "hello-spring", "1.0.0",
                new PluginRelease.Artifact("example.hello.spring", "1.0.0", hash), List.of(), Map.of());
        props.add("summer.plugin.store", () -> store.toString());
        props.add("summer.plugin.work-directory", () -> store.resolve("work").toString());
        OsgiPluginHttpTest.approve(props, 0, release);
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired CurrentManagedAuthorizationTestFixture grants;
    @Autowired PluginRuntime runtime;
    @Autowired OsgiPluginOperations operations;

    @Test void uploadedSpringBundleUsesIndependentManagedResourcesAndFieldValidation() throws Exception {
        grants.grantHandlers(Domain.platform(), "spring-admin", (h, path, method) ->
                h.getBeanType() == PluginController.class && path.startsWith(BASE));
        mvc.perform(multipart(BASE + "/package").file(new MockMultipartFile(
                        "file", "hello.jar", "application/java-archive", bytes)).with(admin()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.artifactDigest").value(release.artifactDigest()))
                .andExpect(jsonPath("$.data.endpoints[0].method").value("GET"))
                .andExpect(jsonPath("$.data.endpoints[1].method").value("POST"))
                .andExpect(jsonPath("$.data.menus[0].menuId").value("plugins/hello-spring/greeting"));
        assertThat(runtime.installedBundles()).isEmpty();
        mvc.perform(change(post(BASE).contentType("application/json").content("""
                {"pluginId":"hello-spring","version":"1.0.0","artifactDigest":"%s"}
                """.formatted(release.artifactDigest())), 0)).andExpect(status().isCreated());
        assertThat(runtime.installedBundles()).isEmpty();
        assertThat(db.queryForList("select handler_provenance from summer_interface_resource where source='OSGI' and active=true",
                String.class)).hasSize(2).allMatch(h -> h.contains("GreetingController#"));
        mvc.perform(change(post(PLUGIN + ":enable"), 1)).andExpect(status().isOk());
        install = db.queryForObject("select install_id from summer_plugin where plugin_id='hello-spring'", String.class);
        var domain = Domain.tenant("ent-acme");
        mvc.perform(call(get(URL + "/hello").param("name","Summer"), READ)).andExpect(status().isForbidden());
        var readRole = grants.grantInstalled(domain, "enterprise-admin", op -> op.source().equals("OSGI")
                && op.path().endsWith("/hello-spring/greetings/hello") && op.method().equals("GET"));
        mvc.perform(call(get(URL + "/hello").param("name","Summer"), READ)).andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(10000)).andExpect(jsonPath("$.data.message").value("你好，Summer！"))
                .andExpect(jsonPath("$.data.requestId").isNotEmpty());
        mvc.perform(call(get(URL + "/hello").param("name"," "), READ)).andExpect(status().isBadRequest());
        mvc.perform(call(get(URL + "/hello").param("name","ok").param("other","x"), READ)).andExpect(status().isBadRequest());
        mvc.perform(call(get(URL + "/hello").param("name","ok").header("X-Tenant-Id","other"), READ))
                .andExpect(status().isForbidden());
        mvc.perform(call(translate(), WRITE)).andExpect(status().isForbidden());
        var writeRole = grants.grantInstalled(domain, "enterprise-admin", op -> op.source().equals("OSGI")
                && op.path().endsWith("/hello-spring/greetings/{language}") && op.method().equals("POST"));
        mvc.perform(call(translate(), READ)).andExpect(status().isForbidden());
        mvc.perform(call(translate(), WRITE)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.message").value("Hello, Summer!"));
        mvc.perform(call(translate().param("name", "other"), WRITE)).andExpect(status().isBadRequest());
        mvc.perform(call(translate().content("{\"name\":\"Summer\",\"language\":\"other\"}"), WRITE))
                .andExpect(status().isBadRequest());
        mvc.perform(call(translate().content("{}"), WRITE)).andExpect(status().isBadRequest());
        grants.revoke(domain, "enterprise-admin", readRole);
        mvc.perform(call(get(URL + "/hello").param("name","Summer"), READ)).andExpect(status().isForbidden());
        runtime.release(release);
        operations.restore();
        mvc.perform(call(translate(), WRITE)).andExpect(status().isOk());
        mvc.perform(change(post(PLUGIN + ":disable"), 2)).andExpect(status().isOk());
        mvc.perform(call(translate(), WRITE)).andExpect(status().isForbidden());
        mvc.perform(change(post(PLUGIN + ":enable"), 3)).andExpect(status().isOk());
        mvc.perform(call(translate(), WRITE)).andExpect(status().isForbidden());
        mvc.perform(call(translate(), WRITE, 4)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.message").value("Hello, Summer!"));
        mvc.perform(call(get(URL + "/hello").param("name","Summer"), READ, 4)).andExpect(status().isForbidden());
        grants.revoke(domain, "enterprise-admin", writeRole);
        mvc.perform(call(translate(), WRITE, 4)).andExpect(status().isForbidden());
        mvc.perform(change(post(PLUGIN + ":disable"), 4)).andExpect(status().isOk());
        mvc.perform(change(post(PLUGIN + ":uninstall"), 5)).andExpect(status().isOk());
        assertThat(runtime.installedBundles()).isEmpty();
        assertThat(db.queryForObject("select count(*) from summer_interface_resource where source='OSGI' and active=true",
                Integer.class)).isZero();
    }

    private static MockHttpServletRequestBuilder translate() {
        return post(URL + "/en").contentType("application/json").content("{\"name\":\"Summer\"}");
    }

    private MockHttpServletRequestBuilder call(MockHttpServletRequestBuilder request, String scope) {
        return call(request, scope, 2);
    }

    private MockHttpServletRequestBuilder call(MockHttpServletRequestBuilder request, String scope, long revision) {
        return request.header("X-Plugin-Install-Id", install).header("X-Plugin-Revision", Long.toString(revision))
                .with(jwt().jwt(t -> t.subject("enterprise-admin").claim("scope",scope)
                    .claim("enterprise_memberships",List.of(Map.of("enterpriseId","ent-acme","status","ACTIVE"))))
                    .authorities(new SimpleGrantedAuthority("SCOPE_" + scope)));
    }

    private static RequestPostProcessor admin() {
        return jwt().jwt(t -> t.subject("spring-admin").claim("scope",ADMIN)
                        .claim("platform_capabilities",List.of(ADMIN)))
                .authorities(new SimpleGrantedAuthority("SCOPE_" + ADMIN));
    }

    private static MockHttpServletRequestBuilder change(MockHttpServletRequestBuilder request, int revision) {
        return request.header("If-Match","\"" + revision + "\"").header("Idempotency-Key","spring-" + revision).with(admin());
    }
}
