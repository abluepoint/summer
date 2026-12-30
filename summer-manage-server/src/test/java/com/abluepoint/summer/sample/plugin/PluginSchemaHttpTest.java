package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.plugin.api.PluginRelease;
import com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.ByteArrayOutputStream;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:pluginSchema;MODE=MySQL;DB_CLOSE_DELAY=0",
        "summer.plugin.enabled=true"})
@AutoConfigureMockMvc
@Import(CurrentManagedAuthorizationTestFixture.class)
@DirtiesContext
class PluginSchemaHttpTest {
    private static final String BASE = "/api/v1/platform/plugins";
    private static final String PLUGIN = BASE + "/plugin-data";
    private static final String SCOPE = "platform.plugins.write";
    private static final String ACTOR = "migration-manager";
    @TempDir static Path store;
    private static PluginRelease first, next;
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired CurrentManagedAuthorizationTestFixture grants;
    @Autowired JsonMapper json;

    @DynamicPropertySource static void configure(DynamicPropertyRegistry properties) throws Exception {
        try (var file = PluginSchemaHttpTest.class.getResourceAsStream("/fixtures/plugin-data.jar")) {
            var bundle = Objects.requireNonNull(file).readAllBytes();
            first = stage(bundle, "1.0.0");
            next = stage(withColumn(bundle), "1.2.0");
        }
        properties.add("summer.plugin.store", () -> store.toString());
        properties.add("summer.plugin.work-directory", () -> store.resolve("work").toString());
        OsgiPluginHttpTest.approve(properties, 0, first);
        OsgiPluginHttpTest.approve(properties, 1, next);
    }

    private static PluginRelease stage(byte[] jar, String version) throws Exception {
        String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(jar));
        Files.write(store.resolve(sha + ".jar"), jar);
        return new PluginRelease("example", "plugin-data", version,
                new PluginRelease.Artifact("example.inventory", version, sha), List.of(), Map.of());
    }

    // Test-only candidate, never copied to the local operator catalog.
    private static byte[] withColumn(byte[] bundle) throws Exception {
        var result = new ByteArrayOutputStream();
        try (var input = new JarInputStream(new java.io.ByteArrayInputStream(bundle))) {
            var manifest = input.getManifest();
            manifest.getMainAttributes().putValue("Bundle-Version", "1.2.0");
            try (var output = new JarOutputStream(result, manifest)) {
                for (JarEntry entry; (entry = input.getNextJarEntry()) != null;) {
                    byte[] data = input.readAllBytes();
                    if (entry.getName().equals("META-INF/summer-plugin.json")) {
                        var mapper = JsonMapper.builder().build();
                        var doc = mapper.readTree(data);
                        var extensions = (ObjectNode) doc.path("extensions");
                        var resources = extensions.remove("summer.data.resource@1");
                        ((ArrayNode) resources.get(0).path("columns")).addObject().put("name","category")
                                .put("type","VARCHAR(32)").put("nullable",true).put("backfill","unclassified");
                        extensions.set("summer.data.resource@2", resources);
                        data = mapper.writeValueAsBytes(doc);
                    }
                    output.putNextEntry(new JarEntry(entry.getName()));
                    output.write(data);
                    output.closeEntry();
                }
            }
        }
        return result.toByteArray();
    }

    @Test void preflightIsSeparatelyAuthorizedAndBoundToReleaseBindingRevisionAndCurrentStorage() throws Exception {
        grants.grantHandlers(Domain.platform(), ACTOR, (h, url, method) ->
                h.getBeanType() == PluginController.class && url.startsWith(BASE) && !url.endsWith(":preflight"));
        bind(0, true);
        mvc.perform(command(post(BASE).contentType("application/json").content(json.writeValueAsBytes(Map.of(
                "pluginId","plugin-data","version",first.version(),"artifactDigest",first.artifactDigest()))),0))
                .andExpect(status().isCreated());
        jdbc.update("insert into evolve_asset(tenant_id,id,name,version) values('alpha','test','demo',1)");
        mvc.perform(preview(1)).andExpect(status().isForbidden());
        var readRole = grants.grantHandlers(Domain.platform(), ACTOR, (h, url, method) ->
                h.getBeanType() == PluginController.class && url.endsWith(":preflight"));
        String stale = plan();
        assertThat(columnCount()).isZero();
        mvc.perform(upgrade(next,1,null)).andExpect(status().isConflict());
        bind(1,false);
        mvc.perform(preview(1)).andExpect(status().isOk()).andExpect(jsonPath("$.data.problem").value("VERIFY_ONLY"));
        bind(2,true);
        mvc.perform(upgrade(next,1,stale)).andExpect(status().isConflict());
        assertThat(columnCount()).isZero();
        String approved = plan();
        grants.revoke(Domain.platform(), ACTOR, readRole);
        mvc.perform(upgrade(next,1,approved)).andExpect(status().isForbidden());
        assertThat(columnCount()).isZero();
        grants.grantHandlers(Domain.platform(), ACTOR, (h, url, method) ->
                h.getBeanType() == PluginController.class && url.endsWith(":preflight"));
        mvc.perform(upgrade(next,1,plan())).andExpect(status().isOk()).andExpect(jsonPath("$.data.version").value("1.2.0"));
        assertThat(jdbc.queryForObject("select category from evolve_asset",String.class)).isEqualTo("unclassified");
        mvc.perform(upgrade(first,2,null)).andExpect(status().isOk()).andExpect(jsonPath("$.data.version").value("1.0.0"));
        assertThat(columnCount()).isOne();
        mvc.perform(command(post(PLUGIN + ":enable"),3)).andExpect(status().isOk());
        mvc.perform(preview(4)).andExpect(status().isConflict());
    }

    private int columnCount() {
        return jdbc.queryForObject("select count(*) from information_schema.columns where table_name='EVOLVE_ASSET' and column_name='CATEGORY'", Integer.class);
    }

    private String plan() throws Exception {
        var result = mvc.perform(preview(1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.steps[0].kind").value("ADD_COLUMN"))
                .andExpect(jsonPath("$.data.steps[1].kind").value("BACKFILL"))
                .andExpect(jsonPath("$.data.steps[1].rows").value(1))
                .andExpect(jsonPath("$.data.tables[0]").value("PUBLIC.EVOLVE_ASSET"))
                .andReturn().getResponse();
        return json.readTree(result.getContentAsByteArray()).path("data").path("planDigest").asString();
    }

    private void bind(int revision, boolean initialize) throws Exception {
        mvc.perform(command(put(BASE + "/data-sources").contentType("application/json").content("""
                {"pluginId":"plugin-data","mode":"TABLE_PREFIX","sourceBean":"dataSource","tablePrefix":"evolve_","initialize":%s}
                """.formatted(initialize)), revision)).andExpect(status().isOk());
    }

    private MockHttpServletRequestBuilder preview(int revision) {
        return command(post(PLUGIN + ":preflight").contentType("application/json").content(json.writeValueAsBytes(
                Map.of("version", next.version(), "artifactDigest", next.artifactDigest()))), revision);
    }

    private MockHttpServletRequestBuilder upgrade(PluginRelease release, int revision, String plan) {
        var body = new HashMap<>(Map.of("version", release.version(), "artifactDigest", release.artifactDigest()));
        if (plan != null) body.put("planDigest", plan);
        return command(post(PLUGIN + ":upgrade").contentType("application/json").content(json.writeValueAsBytes(body)), revision);
    }

    private MockHttpServletRequestBuilder command(MockHttpServletRequestBuilder request, int revision) {
        return request.header("If-Match", "\"" + revision + "\"").header("Idempotency-Key", UUID.randomUUID().toString())
                .with(jwt().jwt(j -> j.subject(ACTOR).claim("scope", SCOPE))
                        .authorities(new SimpleGrantedAuthority("SCOPE_" + SCOPE)));
    }
}
