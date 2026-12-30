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

@AutoConfigureMockMvc
@Import(CurrentManagedAuthorizationTestFixture.class)
@DirtiesContext
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:pluginjdbc;MODE=MySQL;DB_CLOSE_DELAY=0",
        "summer.plugin.enabled=true"})
class PluginDataHttpTest {
    private static final String BASE = "/api/v1/platform/plugins";
    private static final String SOURCES = BASE + "/data-sources";
    private static final String PLUGIN = BASE + "/plugin-data";
    private static final String URL = "/api/v1/enterprises/ent-acme/plugins/plugin-data/assets";
    private static final String READ = "enterprise.plugins.read";
    private static final String WRITE = "enterprise.plugins.write";
    @TempDir static Path store;
    private static byte[] bytes;
    private static PluginRelease release;

    @DynamicPropertySource static void configure(DynamicPropertyRegistry props) throws Exception {
        try (var jar = PluginDataHttpTest.class.getResourceAsStream("/fixtures/plugin-data.jar")) {
            bytes = jar.readAllBytes();
        }
        var sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        release = new PluginRelease("example","plugin-data","1.0.0",
                new PluginRelease.Artifact("example.inventory","1.0.0",sha),List.of(),Map.of());
        props.add("summer.plugin.store", () -> store.toString());
        props.add("summer.plugin.work-directory", () -> store.resolve("work").toString());
        OsgiPluginHttpTest.approve(props, 0, release);
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired CurrentManagedAuthorizationTestFixture grants;
    private String install;

    @Test void dataResourcesUseCurrentTenantAndOperationAndSurviveWithdrawal() throws Exception {
        grants.grantHandlers(Domain.platform(), "ledger-admin", (h, path, method) ->
                h.getBeanType() == PluginController.class && path.startsWith(BASE));
        mvc.perform(multipart(BASE + "/package").file(new MockMultipartFile("file","ledger.jar",
                        "application/java-archive",bytes)).with(admin("write")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.database.mode").value("UNBOUND"));
        verifyBindings();
        mvc.perform(multipart(BASE + "/package").file(new MockMultipartFile("file", "ledger.jar",
                        "application/java-archive", bytes)).with(admin("write")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.database.mode").value("TABLE_PREFIX"))
                .andExpect(jsonPath("$.data.database.resources[0].id").value("asset"))
                .andExpect(jsonPath("$.data.database.resources[0].write.length()").value(3))
                .andExpect(jsonPath("$.data.database.tablePrefix").doesNotExist());
        assertThat(db.queryForObject("select count(*) from information_schema.tables where table_name='LEDGER_ASSET'",
                Integer.class)).isZero();
        mvc.perform(change(post(BASE).contentType("application/json").content("""
                {"pluginId":"plugin-data","version":"1.0.0","artifactDigest":"%s"}
                """.formatted(release.artifactDigest())),0)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.dataResources[0]").value("asset"));
        mvc.perform(change(post(PLUGIN + ":enable"),1)).andExpect(status().isOk());
        mvc.perform(save("locked",4,prefix("ledger2_"))).andExpect(status().isBadRequest());
        mvc.perform(remove("locked-remove",4)).andExpect(status().isBadRequest());
        mvc.perform(get(SOURCES).with(admin("read"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.locked[0]").value("plugin-data"));
        mvc.perform(get(PLUGIN + "/diagnostic").with(admin("read"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.database.mode").value("TABLE_PREFIX"));
        mvc.perform(get(BASE).with(admin("read"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].dataResources[0]").value("asset"));
        install = db.queryForObject("select install_id from summer_plugin where plugin_id='plugin-data'",String.class);
        String list = URL + "/list";
        var domain = Domain.tenant("ent-acme");
        mvc.perform(call(get(list), READ)).andExpect(status().isForbidden());
        grants.grantInstalled(domain,"enterprise-admin", op -> op.source().equals("OSGI") && op.method().equals("GET"));
        mvc.perform(call(get(list), READ)).andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        mvc.perform(call(create(),WRITE)).andExpect(status().isForbidden());
        var role = grants.grantInstalled(domain,"enterprise-admin", op -> op.source().equals("OSGI") && !op.method().equals("GET"));
        mvc.perform(call(create(), READ)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.data.error.violations[0].field").value("scope"))
                .andExpect(jsonPath("$.data.error.violations[0].message").value(WRITE));
        assertThat(db.queryForObject("select count(*) from ledger_asset", Integer.class)).isZero();
        mvc.perform(call(create().content("{\"name\":\"A\",\"tenant_id\":\"other\"}"), WRITE))
                .andExpect(status().isBadRequest());
        mvc.perform(call(create(),WRITE)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("chair")).andExpect(jsonPath("$.data.version").value(1));
        String id = db.queryForObject("select id from ledger_asset where tenant_id='ent-acme'",String.class);
        db.update("insert into ledger_asset(tenant_id,id,name,version) values ('other',?,'other asset',1)",id);
        mvc.perform(call(get(list),READ)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data[0].name").value("chair"));
        mvc.perform(call(put(URL + "/" + id).contentType("application/json")
                .content("{\"name\":\"desk\",\"version\":1}"),WRITE)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.changed").value(true)).andExpect(jsonPath("$.data.item.version").value(2));
        grants.revoke(domain,"enterprise-admin",role);
        mvc.perform(call(delete(URL + "/" + id).param("version","2"),WRITE)).andExpect(status().isForbidden());
        mvc.perform(change(post(PLUGIN + ":disable"),2)).andExpect(status().isOk());
        mvc.perform(change(post(PLUGIN + ":uninstall"),3)).andExpect(status().isOk());
        mvc.perform(remove("remove-after-stop",4)).andExpect(status().isOk());
        mvc.perform(get(SOURCES).with(admin("read"))).andExpect(jsonPath("$.data.items").isEmpty());
        assertThat(db.queryForList("select name from ledger_asset order by tenant_id",String.class))
                .containsExactly("desk","other asset");
    }

    private void verifyBindings() throws Exception {
        mvc.perform(get(SOURCES).with(admin("read"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isEmpty()).andExpect(jsonPath("$.data.sources[0]").value("dataSource"));
        mvc.perform(get(SOURCES).with(jwt().jwt(t -> t.subject("outsider")))).andExpect(status().isForbidden());
        mvc.perform(put(SOURCES).with(admin("read")).contentType("application/json").content(prefix("ledger_")))
                .andExpect(status().isForbidden());
        mvc.perform(put(SOURCES).with(admin("write")).contentType("application/json").content(prefix("ledger_")))
                .andExpect(status().isBadRequest());
        for (String invalid : List.of(prefix("a;_"),prefix("summer_"),prefix("ledger_").replace("dataSource","wrong"),
                prefix("ledger_").replace("ledger_",""),prefix("ledger_").replace("}",",\"schema\":\"extra\"}"),
                prefix("ledger_").replace("}",",\"password\":\"not-a-field\"}"),
                prefix("ledger_").replace("\"initialize\":true,", ""),prefix("ledger_").replace("TABLE_PREFIX","OTHER"))) {
            mvc.perform(save("bad",0,invalid)).andExpect(status().isBadRequest());
        }
        mvc.perform(post(SOURCES + ":check").contentType("application/json").content(prefix("ledger_")).with(admin("write")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.product").value("H2"));
        String schema = """
                {"pluginId":"plugin-data","mode":"SCHEMA","schema":"ledger_db","initialize":false,"sourceBean":"dataSource"}
                """;
        mvc.perform(save("first",0,schema)).andExpect(status().isOk()).andExpect(jsonPath("$.data.revision").value(1));
        mvc.perform(save("first",0,schema)).andExpect(status().isOk()).andExpect(jsonPath("$.data.revision").value(1));
        mvc.perform(save("first",0,prefix("ledger_"))).andExpect(status().isConflict());
        mvc.perform(save("stale",0,prefix("ledger_"))).andExpect(status().isConflict());
        mvc.perform(save("duplicate",0,schema.replace("plugin-data","data-two"))).andExpect(status().isBadRequest());
        mvc.perform(save("other",1,prefix("ledger_"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.binding.mode").value("TABLE_PREFIX")).andExpect(jsonPath("$.data.revision").value(2));
        mvc.perform(save("nested",0,prefix("ledger_sub_").replace("plugin-data","data-two"))).andExpect(status().isBadRequest());
        mvc.perform(remove("remove",2)).andExpect(status().isOk()).andExpect(jsonPath("$.data.removed").value(true));
        mvc.perform(remove("remove",2)).andExpect(status().isOk());
        mvc.perform(get(SOURCES).with(admin("read"))).andExpect(jsonPath("$.data.items").isEmpty());
        mvc.perform(save("recreate",0,prefix("ledger_"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.revision").value(4));
        mvc.perform(remove("old-remove",2)).andExpect(status().isConflict());
    }

    private String prefix(String name) {
        return """
                {"pluginId":"plugin-data","mode":"TABLE_PREFIX","tablePrefix":"%s","initialize":true,"sourceBean":"dataSource"}
                """.formatted(name);
    }

    private MockHttpServletRequestBuilder save(String key, int version, String payload) {
        return put(SOURCES).contentType("application/json").content(payload).with(admin("write"))
                .header("If-Match","\"" + version + "\"").header("Idempotency-Key",key);
    }

    private MockHttpServletRequestBuilder remove(String key, int version) {
        return delete(SOURCES).param("pluginId","plugin-data").with(admin("write"))
                .header("If-Match","\"" + version + "\"").header("Idempotency-Key",key);
    }

    private MockHttpServletRequestBuilder create() {
        return post(URL + "/create").contentType("application/json").content("{\"name\":\"chair\"}");
    }
    private MockHttpServletRequestBuilder call(MockHttpServletRequestBuilder request,String scope) {
        return request.header("X-Plugin-Install-Id",install).header("X-Plugin-Revision","2")
                .with(jwt().jwt(t -> t.subject("enterprise-admin").claim("scope",scope)
                        .claim("enterprise_memberships",List.of(Map.of("enterpriseId","ent-acme","status","ACTIVE"))))
                        .authorities(new SimpleGrantedAuthority("SCOPE_" + scope)));
    }
    private RequestPostProcessor admin(String action) {
        String scope = "platform.plugins." + action;
        return jwt().jwt(t -> t.subject("ledger-admin").claim("scope",scope).claim("platform_capabilities",List.of(scope)))
                .authorities(new SimpleGrantedAuthority("SCOPE_" + scope));
    }
    private MockHttpServletRequestBuilder change(MockHttpServletRequestBuilder request, int revision) {
        return request.header("If-Match","\"" + revision + "\"").header("Idempotency-Key","ledger-" + revision)
                .with(admin("write"));
    }
}
