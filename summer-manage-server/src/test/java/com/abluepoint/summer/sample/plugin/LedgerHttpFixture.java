package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.plugin.api.PluginRelease;
import com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture;
import com.abluepoint.summer.sample.authorization.infrastructure.permission.ManagedInterfaceResources;
import com.abluepoint.summer.sample.dictionary.DraftRevisionFixture;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;

import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

abstract class LedgerHttpFixture {
    static final String BASE = "/api/v1/platform/plugins";
    static final String URL = "/api/v1/enterprises/ent-acme/plugins/plugin-data/assets";
    static final String DICT = "/api/dictionaries/asset-category";
    static final String PARAM = "/api/system-parameters/asset.name.max-length";
    static final Domain TENANT = Domain.tenant("ent-acme");
    static final String MEMBER = "asset-editor";
    static final String READ = "enterprise.plugins.read";
    static final String WRITE = "enterprise.plugins.write";
    static final String DICTIONARY = "platform.dictionary.read";
    static final String PARAMETER = "system.parameter.read";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired CurrentManagedAuthorizationTestFixture grants;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ManagedInterfaceResources resources;
    String installation;

    record Bundle(byte[] bytes, PluginRelease release) {}
    static Bundle approve(DynamicPropertyRegistry props, Path store, String variant, String version) throws Exception {
        byte[] bytes;
        try (var file = LedgerHttpFixture.class.getResourceAsStream("/fixtures/plugin-data-" + variant + ".jar")) {
            bytes = Objects.requireNonNull(file).readAllBytes();
        }
        var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        var artifact = new PluginRelease.Artifact("example.inventory", version, digest);
        var release = new PluginRelease("example", "plugin-data", version, artifact, List.of(), Map.of());
        props.add("summer.plugin.store", () -> store.toString());
        props.add("summer.plugin.work-directory", () -> store.resolve("work").toString());
        OsgiPluginHttpTest.approve(props, 0, release);
        return new Bundle(bytes, release);
    }

    String grantReads() {
        return grants.grantHandlers(Domain.platform(), MEMBER, (handler, path, method) -> method.equals("GET")
                && Set.of("/public/dictionaries/{code}", "/api/v1/platform/system-parameters/{key}").contains(path));
    }

    void install(Bundle bundle) throws Exception { install(bundle, "dataSource"); }

    void install(Bundle bundle, String source) throws Exception {
        var release = bundle.release();
        grants.grantHandlers(Domain.platform(), "installer", (h, path, method) ->
                h.getBeanType() == PluginController.class && path.startsWith(BASE));
        mvc.perform(multipart(BASE + "/package").file(new MockMultipartFile("file", "configured.jar",
                        "application/java-archive", bundle.bytes())).with(actor("installer", "platform.plugins.write")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.database.mode").value("UNBOUND"))
                .andExpect(jsonPath("$.data.configurationReads.length()").value(3))
                .andExpect(jsonPath("$.data.configurationReads[0].dictionaries[0]").value("asset-category"))
                .andExpect(jsonPath("$.data.configurationReads[0].parameters[0]").value("asset.name.max-length"));
        mvc.perform(change(put(BASE + "/data-sources").contentType("application/json").content("""
                {"pluginId":"plugin-data","mode":"TABLE_PREFIX","tablePrefix":"cfg_","sourceBean":"%s","initialize":true}
                """.formatted(source)), 0)).andExpect(status().isOk());
        mvc.perform(change(post(BASE).contentType("application/json").content("""
                {"pluginId":"plugin-data","version":"%s","artifactDigest":"%s"}
                """.formatted(release.version(),release.artifactDigest())), 0)).andExpect(status().isCreated());
        mvc.perform(change(post(BASE + "/plugin-data:enable"), 1)).andExpect(status().isOk());
        installation = db.queryForObject("select install_id from summer_plugin where plugin_id='plugin-data'", String.class);
    }

    void createConfiguration() throws Exception {
        configure("/api/system-parameters", "{\"key\":\"asset.name.max-length\",\"type\":\"INTEGER\",\"value\":12}", 201);
        configure("/api/dictionaries", "{\"code\":\"asset-category\",\"name\":\"Category\",\"publicReadable\":true}", 200);
        addCategory("desk", "Desk", 1);
        dictionaryVersion("publish", "{\"expectedVersion\":0}");
    }

    void addCategory(String value, String label, int order) throws Exception {
        String item = """
                {"value":"%s","label":"%s","sortOrder":%d}
                """.formatted(value, label, order);
        configure(DICT + "/items", DraftRevisionFixture.revised(mvc, DICT + "/items", item), 200);
    }

    void dictionaryVersion(String command, String input) throws Exception {
        String url = DICT + "/" + command;
        configure(url, DraftRevisionFixture.lifecycle(mvc, url, input), 200);
    }

    void configure(String url, String value, int statusCode) throws Exception {
        mvc.perform(post(url).contentType("application/json").content(value)
                .with(actor("operator", DICTIONARY, "platform.dictionary.write", PARAMETER, "system.parameter.write")))
                .andExpect(status().is(statusCode));
    }

    void verifySettings(int length, int count) throws Exception {
        mvc.perform(settings()).andExpect(status().isOk()).andExpect(jsonPath("$.data.maxLength").value(length))
                .andExpect(jsonPath("$.data.categories.length()").value(count))
                .andExpect(jsonPath("$.data.categories[0].value").value("desk"));
    }

    MockHttpServletRequestBuilder settings() {
        return member(get(URL + "/settings"), READ, DICTIONARY, PARAMETER);
    }

    MockHttpServletRequestBuilder create(String name, String category) {
        return member(post(URL + "/create").contentType("application/json").content("""
                {"name":"%s","category":"%s"}
                """.formatted(name, category)), WRITE, DICTIONARY, PARAMETER);
    }

    MockHttpServletRequestBuilder change(MockHttpServletRequestBuilder request, int rev) {
        return request.with(actor("installer", "platform.plugins.write")).header("If-Match", "\"" + rev + "\"")
                .header("Idempotency-Key", UUID.randomUUID().toString());
    }

    MockHttpServletRequestBuilder member(MockHttpServletRequestBuilder request, String... scopes) {
        return request.header("X-Plugin-Install-Id", installation).header("X-Plugin-Revision", "2")
                .with(actor(MEMBER, scopes));
    }

    RequestPostProcessor actor(String user, String... scopes) {
        return jwt().jwt(t -> t.subject(user).claim("scope", String.join(" ", scopes))
                .claim("enterprise_memberships", List.of(Map.of("enterpriseId","ent-acme","status","ACTIVE"),
                        Map.of("enterpriseId","ent-beta","status","ACTIVE"))))
                .authorities(Arrays.stream(scopes).map(s -> new SimpleGrantedAuthority("SCOPE_" + s))
                        .toArray(SimpleGrantedAuthority[]::new));
    }
}
