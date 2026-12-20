package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.plugin.api.PluginRelease;
import com.abluepoint.summer.plugin.api.PluginRuntime;
import com.abluepoint.summer.plugin.spi.PluginRequest;
import com.abluepoint.summer.sample.authorization.CurrentManagedAuthorizationTestFixture;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import com.abluepoint.summer.verification.PluginBootCheck;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:osgi;MODE=MySQL;DB_CLOSE_DELAY=0",
        "summer.plugin.enabled=true"})
@AutoConfigureMockMvc
@DirtiesContext
@Import(CurrentManagedAuthorizationTestFixture.class)
class OsgiPluginHttpTest {
    private static final String BASE = "/api/v1/platform/plugins";
    private static final String PLUGIN = BASE + "/echo-demo";
    @TempDir static Path store;
    static PluginRelease v1;
    static PluginRelease v2;

    @DynamicPropertySource static void configure(DynamicPropertyRegistry props) throws Exception {
        props.add("summer.plugin.store", () -> store.toString());
        props.add("summer.plugin.work-directory", () -> store.resolve("work").toString());
        v1 = PluginBootCheck.fixture(store, "1.0.0");
        v2 = PluginBootCheck.fixture(store, "2.0.0");
        approve(props, 0, v1);
        approve(props, 1, v2);
    }

    private static void approve(DynamicPropertyRegistry props, int index, PluginRelease release) {
        var prefix = "summer.plugin.approved[" + index + "].";
        props.add(prefix + "publisher", release::publisher);
        props.add(prefix + "plugin-id", release::pluginId);
        props.add(prefix + "version", release::version);
        props.add(prefix + "main.symbolic-name", release.main()::symbolicName);
        props.add(prefix + "main.version", release.main()::version);
        props.add(prefix + "main.sha256", release.main()::sha256);
    }

    @Autowired MockMvc mvc;
    @Autowired org.springframework.jdbc.core.JdbcTemplate db;
    @Autowired CurrentManagedAuthorizationTestFixture grants;
    @Autowired PluginRuntime runtime;
    @Autowired PluginReleases releases;
    @Autowired PluginOperations receipts;
    @Autowired OsgiPluginOperations commands;
    @Autowired PluginService service;

    @Test void approvedReleaseLifecycleKeepsTheDatabaseAndNodeInSync() throws Exception {
        grants.grantHandlers(Domain.platform(), "plugin-admin", (h, path, method) ->
                h.getBeanType() == PluginController.class && path.startsWith(BASE));
        mvc.perform(register().with(jwt().jwt(t -> t.subject("outsider")))).andExpect(status().isForbidden());
        mvc.perform(register().with(admin("platform.plugins.write"))).andExpect(status().isBadRequest());
        mvc.perform(write(register().content("{\"pluginId\":\"echo-demo\",\"version\":\"1.0.0\",\"artifactDigest\":\"sha256:wrong\"}"),
                "untrusted", 0)).andExpect(status().isConflict());
        mvc.perform(write(register(), "register", 0)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("REGISTERED"))
                .andExpect(jsonPath("$.data.source").value("OSGI"));
        mvc.perform(write(register(), "register", 0)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.revision").value(1));
        assertThat(runtime.installedBundles()).isEmpty();
        mvc.perform(write(post(PLUGIN + ":enable"), "register", 1)).andExpect(status().isConflict());
        mvc.perform(write(post(PLUGIN + ":enable"), "stale", 0)).andExpect(status().isConflict());
        mvc.perform(write(post(PLUGIN + ":enable"), "on", 1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ENABLED"));
        var revision = new PluginRuntime.Revision("echo-demo", v1.artifactDigest(), 2);
        assertThat(runtime.ready(revision)).isTrue();
        assertThat(runtime.invoke(revision, "echo", new PluginRequest("actual", Map.of()), id -> Map.of())
                .values().get("request")).isEqualTo("actual");
        mvc.perform(get(PLUGIN + "/diagnostic").with(admin("platform.plugins.read"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.problems").isEmpty());
        assertThat(service.pluginsReady()).isTrue();
        verifyTenantAccess();
        runtime.release(v1);
        assertThat(service.pluginsReady()).isFalse();
        commands.restore();
        assertThat(service.pluginsReady()).isTrue();
        assertThat(runtime.ready(revision)).isTrue();
        mvc.perform(write(post(PLUGIN + ":disable"), "off", 2)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DISABLED"));
        commands.restore();
        assertThat(runtime.installedBundles()).isEmpty();
        mvc.perform(write(upgrade(v2), "upgrade", 3)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value("2.0.0"));
        mvc.perform(write(upgrade(v1), "rollback", 4)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value("1.0.0"))
                .andExpect(jsonPath("$.data.status").value("DISABLED"));
        assertThat(receipts.count()).isEqualTo(5);
        assertThat(releases.count()).isEqualTo(2);
        assertThat(db.queryForObject("select count(*) from summer_interface_resource where source='OSGI' and active=true",
                Integer.class)).isEqualTo(1);
        assertThat(db.queryForObject("select count(*) from summer_menu_manifest_item where menu_id='plugins/echo-demo/demo'",
                Integer.class)).isEqualTo(1);
        // A legacy snapshot without an endpoint class must not break unrelated full scans.
        var release = releases.findById(v1.artifactDigest()).orElseThrow();
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        var legacy = (tools.jackson.databind.node.ObjectNode)mapper.readTree(release.snapshot);
        legacy.remove("handlers");
        db.update("update summer_plugin_release set snapshot_json=? where artifact_digest=?",
                mapper.writeValueAsString(legacy),release.digest);
        mvc.perform(get(BASE).with(admin("platform.plugins.read"))).andExpect(status().isOk());
        assertThat(db.queryForObject("select count(*) from summer_interface_resource where source='OSGI' and active=true",
                Integer.class)).isZero();
    }

    private static final String TENANT = "/api/v1/enterprises/ent-acme";
    private static final String CALL = TENANT + "/plugins/echo-demo/echo";

    private void verifyTenantAccess() throws Exception {
        var domain = Domain.tenant("ent-acme");
        String role = grants.grantHandlers(domain,"enterprise-admin",
                (h,path,method) -> path.equals("/api/v1/enterprises/{enterpriseId}/plugins") && method.equals("GET"));
        var install = db.queryForObject("select install_id from summer_plugin where plugin_id='echo-demo'",String.class);
        var asset = TENANT + "/plugin-ui/echo-demo/" + install + "/2/demo/module";
        mvc.perform(get(asset).with(tenant())).andExpect(status().isForbidden());
        mvc.perform(get(TENANT + "/plugins").with(tenant())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isEmpty());
        db.update("insert into summer_permission_identity(domain_key,permission_id,code,type) values (?,?,?,'MENU')",
                domain.key(),"echo-menu","echo-menu");
        db.update("insert into summer_permission(domain_key,permission_id,code,name,type,access_mode,group_id,status,version) values (?,?,?,'Echo','MENU','AUTHORIZED',?,'ACTIVE',1)",
                domain.key(),"echo-menu","echo-menu",role);
        db.update("insert into summer_permission_resource(domain_key,permission_id,resource_type,resource_id) values (?,'echo-menu','MENU','plugins/echo-demo/demo')",domain.key());
        db.update("insert into summer_role_permission(domain_key,role_id,permission_id) values (?,?,'echo-menu')",domain.key(),role);
        db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?",domain.key());
        mvc.perform(get(TENANT + "/authorization/navigation").param("clientCode","web").with(tenant()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[?(@.pluginPage.pluginId == 'echo-demo')]").isNotEmpty());
        mvc.perform(get(TENANT + "/plugins").with(tenant())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].source").value("OSGI"))
                .andExpect(jsonPath("$.data.items[0].menus[0].menuId").value("plugins/echo-demo/demo"));
        mvc.perform(get(asset).with(tenant())).andExpect(status().isOk())
                .andExpect(header().string("X-Content-Type-Options","nosniff"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("createPage")));
        mvc.perform(get(asset.replace("/2/", "/3/")).with(tenant())).andExpect(status().isForbidden());
        mvc.perform(operation(install)).andExpect(status().isForbidden());
        var apiRole = grants.grantInstalled(domain,"enterprise-admin", op -> op.source().equals("OSGI")
                && op.path().endsWith("/plugins/echo-demo/echo") && op.method().equals("GET"));
        mvc.perform(operation(install)).andExpect(status().isOk()).andExpect(jsonPath("$.data.request").isNotEmpty());
        mvc.perform(operation(install).param("extra","bad")).andExpect(status().isBadRequest());
        mvc.perform(operation(install).header("X-Tenant-Id","ent-other")).andExpect(status().isForbidden());
        mvc.perform(operation(install).header("X-Plugin-Revision","3")).andExpect(status().isForbidden());
        grants.revoke(domain,"enterprise-admin",role);
        mvc.perform(get(asset).with(tenant())).andExpect(status().isForbidden());
        mvc.perform(operation(install)).andExpect(status().isOk());
        grants.revoke(domain,"enterprise-admin",apiRole);
        mvc.perform(operation(install)).andExpect(status().isForbidden());
    }

    private MockHttpServletRequestBuilder operation(String install) {
        return get(CALL).header("X-Plugin-Install-Id",install).header("X-Plugin-Revision","2").with(tenant());
    }

    private org.springframework.test.web.servlet.request.RequestPostProcessor tenant() {
        return jwt().jwt(t -> t.subject("enterprise-admin").claim("scope","enterprise.plugins.read")
                .claim("enterprise_memberships",List.of(Map.of("enterpriseId","ent-acme","status","ACTIVE"))))
                .authorities(new SimpleGrantedAuthority("SCOPE_enterprise.plugins.read"));
    }

    private MockHttpServletRequestBuilder register() {
        return post(BASE).contentType(MediaType.APPLICATION_JSON)
                .content("{\"pluginId\":\"echo-demo\",\"version\":\"1.0.0\",\"artifactDigest\":\"" + v1.artifactDigest() + "\"}");
    }

    private MockHttpServletRequestBuilder upgrade(PluginRelease release) {
        return post(PLUGIN + ":upgrade").contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":\"" + release.version() + "\",\"artifactDigest\":\"" + release.artifactDigest() + "\"}");
    }

    private MockHttpServletRequestBuilder write(MockHttpServletRequestBuilder request, String key, int revision) {
        return request.header("If-Match", "\"" + revision + "\"").header("Idempotency-Key", key)
                .with(admin("platform.plugins.write"));
    }

    private org.springframework.test.web.servlet.request.RequestPostProcessor admin(String scope) {
        return jwt().jwt(token -> token.claim("scope", scope).subject("plugin-admin")
                        .claim("platform_capabilities", List.of(scope)))
                .authorities(new SimpleGrantedAuthority("SCOPE_" + scope));
    }
}
