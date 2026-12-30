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
    }

    @Autowired MockMvc mvc;
    @Autowired org.springframework.jdbc.core.JdbcTemplate db;
    @Autowired CurrentManagedAuthorizationTestFixture grants;
    @Autowired PluginRuntime runtime;
    @Autowired PluginReleases releases;
    @Autowired PluginOperations receipts;
    @Autowired OsgiPluginOperations commands;
    @Autowired PluginService service;

    @Test void uploadedControllerLifecycleKeepsTheDatabaseAndNodeInSync() throws Exception {
        grants.grantHandlers(Domain.platform(), "plugin-admin", (h, path, method) ->
                h.getBeanType() == PluginController.class && path.startsWith(BASE));
        mvc.perform(get(BASE).with(admin("platform.plugins.read"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.catalog.runtimeStatus").value("READY"))
                .andExpect(jsonPath("$.data.catalog.uploadMaxBytes").value(67108864))
                .andExpect(jsonPath("$.data.catalog.approved").doesNotExist());
        mvc.perform(write(register(), "before-upload", 0)).andExpect(status().isConflict());
        verifyPackageUpload();
        mvc.perform(register().with(jwt().jwt(t -> t.subject("outsider")))).andExpect(status().isForbidden());
        mvc.perform(register().with(admin("platform.plugins.write"))).andExpect(status().isBadRequest());
        mvc.perform(write(register().content("{\"pluginId\":\"echo-demo\",\"version\":\"1.0.0\",\"artifactDigest\":\"sha256:wrong\"}"),
                "untrusted", 0)).andExpect(status().isConflict());
        mvc.perform(write(register(), "register", 0)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("REGISTERED"))
                .andExpect(jsonPath("$.data.source").value("OSGI"))
                .andExpect(jsonPath("$.data.trusted").doesNotExist());
        assertThat(db.queryForObject("select trusted_flag from summer_plugin where plugin_id='echo-demo'", Boolean.class))
                .isFalse();
        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        var oldReceipt = (tools.jackson.databind.node.ObjectNode)json.readTree(
                db.queryForObject("select result_json from summer_plugin_operation where action_name='REGISTER'", String.class));
        oldReceipt.remove("compatible");
        oldReceipt.put("trusted", true);
        String stored = json.writeValueAsString(oldReceipt);
        db.update("update summer_plugin_operation set result_json=? where action_name='REGISTER'", stored);
        mvc.perform(write(register(), "register", 0)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.revision").value(1))
                .andExpect(jsonPath("$.data.compatible").value(false))
                .andExpect(jsonPath("$.data.trusted").doesNotExist());
        mvc.perform(get(BASE + "/operations").with(admin("platform.plugins.read"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].action").value("REGISTER"))
                .andExpect(jsonPath("$.data.items[0].version").value("1.0.0"));
        assertThat(db.queryForObject("select result_json from summer_plugin_operation where action_name='REGISTER'",
                String.class)).isEqualTo(stored);
        assertThat(runtime.installedBundles()).isEmpty();
        String info = "$.data.catalog.releases['" + v1.artifactDigest() + "']";
        mvc.perform(get(BASE).with(admin("platform.plugins.read"))).andExpect(status().isOk())
                .andExpect(jsonPath(info + ".publisher").value("test"))
                .andExpect(jsonPath(info + ".domain").value("TENANT"))
                .andExpect(jsonPath(info + ".featureName").value("summer-plugin-echo-demo"))
                .andExpect(jsonPath(info + ".mainBundle.symbolicName").value("example.echo"))
                .andExpect(jsonPath(info + ".mainBundle.version").value("1.0.0"))
                .andExpect(jsonPath(info + ".spiRange").value("[1,2)"))
                .andExpect(jsonPath(info + ".uiSdkRange").value("[1,2)"))
                .andExpect(jsonPath(info + ".menuCount").value(1))
                .andExpect(jsonPath(info + ".endpointCount").value(1))
                .andExpect(jsonPath(info + ".declaration").doesNotExist());
        mvc.perform(get(PLUGIN + "/diagnostic").with(admin("platform.plugins.read")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.bundle").doesNotExist());
        assertThat(runtime.installedBundles()).isEmpty();
        mvc.perform(write(post(PLUGIN + ":enable"), "register", 1)).andExpect(status().isConflict());
        mvc.perform(write(post(PLUGIN + ":enable"), "stale", 0)).andExpect(status().isConflict());
        mvc.perform(write(post(PLUGIN + ":enable"), "on", 1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ENABLED"));
        var revision = new PluginRuntime.Revision("echo-demo", v1.artifactDigest(), 2);
        assertThat(runtime.ready(revision)).isTrue();
        mvc.perform(upload(java.nio.file.Files.readAllBytes(store.resolve(v2.main().sha256() + ".jar")))
                        .with(admin("platform.plugins.write")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.installedVersion").value("1.0.0"))
                .andExpect(jsonPath("$.data.version").value("2.0.0"));
        assertThat(runtime.ready(revision)).isTrue();
        assertThat(runtime.invoke(revision, "echo", new PluginRequest("actual", Map.of()), id -> Map.of())
                .values().get("request")).isEqualTo("actual");
        mvc.perform(get(PLUGIN + "/diagnostic").with(admin("platform.plugins.read"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.menus[0]").value("plugins/echo-demo/demo"))
                .andExpect(jsonPath("$.data.endpoints[0].method").value("GET"))
                .andExpect(jsonPath("$.data.domain").value("TENANT"))
                .andExpect(jsonPath("$.data.bundle.id").isNumber())
                .andExpect(jsonPath("$.data.bundle.state").value("ACTIVE"))
                .andExpect(jsonPath("$.data.bundle.location").doesNotExist())
                .andExpect(jsonPath("$.data.installId").isNotEmpty())
                .andExpect(jsonPath("$.data.registeredBy").value("plugin-admin"))
                .andExpect(jsonPath("$.data.createdAt").exists())
                .andExpect(jsonPath("$.data.updatedAt").exists())
                .andExpect(jsonPath("$.data.problems").isEmpty());
        mvc.perform(write(post(PLUGIN + ":uninstall"), "still-running", 2)).andExpect(status().isConflict());
        mvc.perform(write(register(), "cannot-replace", 0)).andExpect(status().isConflict());
        assertThat(service.pluginsReady()).isTrue();
        // A platform editor placed this page in the top bar after installation.
        db.update("insert into summer_menu_group(group_id,client_code,name,sort_order) values('work','web-business','工作',1)");
        assertThat(db.update("update summer_menu_manifest_item set client_code='web-business',menu_group_id='work',navigation_area='BUSINESS' " +
                "where menu_id='plugins/echo-demo/demo' and navigation_area='INHERIT'")).isOne();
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
        mvc.perform(write(post(PLUGIN + ":enable"), "on-again", 3)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value("1.0.0"));
        mvc.perform(write(post(PLUGIN + ":disable"), "off-again", 4)).andExpect(status().isOk());
        assertThat(receipts.count()).isEqualTo(5);
        assertThat(releases.count()).isEqualTo(1);
        assertThat(db.queryForObject("select count(*) from summer_interface_resource where source='OSGI' and active=true",
                Integer.class)).isEqualTo(1);
        assertThat(db.queryForObject("select count(*) from summer_menu_manifest_item where menu_id='plugins/echo-demo/demo'",
                Integer.class)).isEqualTo(1);
        assertThat(db.queryForObject("select navigation_area from summer_menu_manifest_item " +
                "where menu_id='plugins/echo-demo/demo'", String.class)).isEqualTo("BUSINESS");
        assertThat(db.queryForObject("select count(*) from summer_menu_manifest_item " +
                "where menu_id='plugins/echo-demo/demo' and menu_group_id='work' and client_code='web-business'",Integer.class)).isOne();
        verifyUninstallAndReinstall();
        // A legacy snapshot without an endpoint class must not break unrelated full scans.
        var release = releases.findById(v1.artifactDigest()).orElseThrow();
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        var legacy = (tools.jackson.databind.node.ObjectNode)mapper.readTree(release.snapshot);
        legacy.remove("handlers");
        db.update("update summer_plugin_release set snapshot_json=? where artifact_digest=?",
                mapper.writeValueAsString(legacy),release.digest);
        mvc.perform(get(BASE).with(admin("platform.plugins.read"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].compatible").value(false));
        mvc.perform(get(PLUGIN + "/diagnostic").with(admin("platform.plugins.read")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.compatible").value(false))
                .andExpect(jsonPath("$.data.problems[0]").value("Installed package missing or incompatible with Spring MVC"));
        assertThat(db.queryForObject("select count(*) from summer_interface_resource where source='OSGI' and active=true",
                Integer.class)).isZero();
    }

    private org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder upload(byte[] data) {
        return multipart(BASE + "/package").file(new org.springframework.mock.web.MockMultipartFile(
                "file", "renamed.jar", "application/octet-stream", data));
    }

    private void verifyPackageUpload() throws Exception {
        var jar = store.resolve(v1.main().sha256() + ".jar");
        var bytes = java.nio.file.Files.readAllBytes(jar);
        java.nio.file.Files.delete(jar); // The host has no preloaded copy.
        var writer = admin("platform.plugins.write");
        mvc.perform(upload(bytes).with(jwt().jwt(t -> t.subject("outsider")))).andExpect(status().isForbidden());
        mvc.perform(upload(bytes).with(admin("platform.plugins.read"))).andExpect(status().isForbidden());
        mvc.perform(upload(new byte[0]).with(writer)).andExpect(status().isBadRequest());
        mvc.perform(upload(new byte[]{1,2,3}).with(writer)).andExpect(status().isBadRequest());
        mvc.perform(upload(bytes).file("file", bytes).with(writer)).andExpect(status().isBadRequest());
        mvc.perform(upload(bytes).file("other", bytes).with(writer)).andExpect(status().isBadRequest());
        mvc.perform(upload(bytes).param("publisher", "test").with(writer)).andExpect(status().isBadRequest());
        // A preview binds the digest to these exact bytes, independent of the filename.
        var repack = java.util.Arrays.copyOf(bytes, bytes.length + 1);
        mvc.perform(upload(repack).with(writer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pluginId").value("echo-demo"))
                .andExpect(jsonPath("$.data.publisher").value("test"))
                .andExpect(jsonPath("$.data.artifactDigest").value(org.hamcrest.Matchers.not(v1.artifactDigest())));
        assertThat(store.resolve("work/uploads")).doesNotExist();
        mvc.perform(upload(bytes).with(writer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pluginId").value("echo-demo"))
                .andExpect(jsonPath("$.data.displayName").value("Echo"))
                .andExpect(jsonPath("$.data.version").value("1.0.0"))
                .andExpect(jsonPath("$.data.symbolicName").value("example.echo"))
                .andExpect(jsonPath("$.data.sha256").value(v1.main().sha256()))
                .andExpect(jsonPath("$.data.publisher").value("test"))
                .andExpect(jsonPath("$.data.domain").value("TENANT"))
                .andExpect(jsonPath("$.data.artifactDigest").value(v1.artifactDigest()))
                .andExpect(jsonPath("$.data.menus[0].title").value("插件联调"))
                .andExpect(jsonPath("$.data.menus[0].menuId").value("plugins/echo-demo/demo"))
                .andExpect(jsonPath("$.data.endpoints[0].method").value("GET"))
                .andExpect(jsonPath("$.data.endpoints[0].path").value("/api/v1/enterprises/{enterpriseId}/plugins/echo-demo/echo"))
                .andExpect(jsonPath("$.data.installedVersion").doesNotExist())
                .andExpect(jsonPath("$.data.declaration").doesNotExist());
        assertThat(runtime.installedBundles()).isEmpty();
        assertThat(receipts.count()).isZero();
        assertThat(releases.count()).isZero();
        assertThat(db.queryForObject("select count(*) from summer_interface_resource where source='OSGI'", Integer.class)).isZero();
        assertThat(db.queryForObject("select count(*) from summer_menu_manifest_item where menu_id='plugins/echo-demo/demo'", Integer.class)).isZero();
    }

    private void verifyUninstallAndReinstall() throws Exception {
        var oldId = db.queryForObject("select install_id from summer_plugin where plugin_id='echo-demo'", String.class);
        var oldApi = db.queryForObject("select resource_id from summer_interface_resource where source='OSGI' and active=true", String.class);
        // Protect unrelated pages that the platform editor attached through a layout override.
        db.update("""
                insert into summer_menu_manifest_item(menu_id,path,title_key,icon_key,sort_order,client_code,
                    manifest_version,created_at,updated_at)
                select 'external','/external','Independent page','',1,'web',manifest_version,current_timestamp,current_timestamp
                from summer_menu_publication where publication_id='global'
                """);
        db.update("""
                insert into summer_menu_domain_layout(layout_id,domain_key,menu_id,enabled,parent_menu_id,version)
                values ('external','PLATFORM:platform','external',true,'plugins/echo-demo/demo',1)
                """);
        mvc.perform(write(post(PLUGIN + ":uninstall"), "attached", 5)).andExpect(status().isBadRequest());
        assertThat(receipts.count()).isEqualTo(5);
        db.update("delete from summer_menu_domain_layout where layout_id='external'");
        mvc.perform(write(post(PLUGIN + ":uninstall"), "stale-uninstall", 4)).andExpect(status().isConflict());
        mvc.perform(post(PLUGIN + ":uninstall").with(admin("platform.plugins.read"))
                .header("If-Match", "\"5\"").header("Idempotency-Key", "no-write")).andExpect(status().isForbidden());
        mvc.perform(write(post(PLUGIN + ":uninstall"), "uninstall", 5)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("UNINSTALLED"));
        mvc.perform(write(post(PLUGIN + ":uninstall"), "uninstall", 5)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.revision").value(6));
        mvc.perform(get(BASE).with(admin("platform.plugins.read"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.catalog.approved").doesNotExist());
        mvc.perform(get(PLUGIN + "/diagnostic").with(admin("platform.plugins.read"))).andExpect(status().isConflict());
        mvc.perform(write(post(PLUGIN + ":enable"), "missing", 6)).andExpect(status().isConflict());
        assertThat(db.queryForObject("select count(*) from summer_interface_resource where source='OSGI' and active=true",
                Integer.class)).isZero();
        assertThat(db.queryForObject("select count(*) from summer_menu_manifest_item where menu_id='plugins/echo-demo/demo' "
                + "and manifest_version=(select manifest_version from summer_menu_publication)", Integer.class)).isZero();
        assertThat(receipts.count()).isEqualTo(6);
        assertThat(releases.count()).isEqualTo(1);
        mvc.perform(get(BASE + "/operations").param("size", "2").param("pluginId", "echo-demo")
                        .with(admin("platform.plugins.read"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(6))
                .andExpect(jsonPath("$.data.items.length()").value(2))
                .andExpect(jsonPath("$.data.items[0].action").value("UNINSTALL"))
                .andExpect(jsonPath("$.data.items[1].action").value("DISABLE"))
                .andExpect(jsonPath("$.data.releases['" + v1.artifactDigest() + "'].mainBundle.version").value("1.0.0"))
                .andExpect(jsonPath("$.data.releases['" + v1.artifactDigest() + "'].mainBundle.location").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].fingerprint").doesNotExist());
        mvc.perform(get(BASE + "/operations").param("page", "1").param("size", "2")
                        .with(admin("platform.plugins.read"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.releases['" + v1.artifactDigest() + "'].mainBundle.version").value("1.0.0"))
                .andExpect(jsonPath("$.data.items[0].action").value("ENABLE"))
                .andExpect(jsonPath("$.data.items[1].action").value("DISABLE"));
        mvc.perform(write(register(), "missing-new-upload", 0)).andExpect(status().isConflict());
        var bytes = java.nio.file.Files.readAllBytes(store.resolve("work/uploads/" + v1.main().sha256() + ".jar"));
        mvc.perform(upload(bytes).with(admin("platform.plugins.write"))).andExpect(status().isOk());
        mvc.perform(write(register(), "reinstall", 0)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.revision").value(7))
                .andExpect(jsonPath("$.data.status").value("REGISTERED"));
        assertThat(db.queryForObject("select install_id from summer_plugin where plugin_id='echo-demo'", String.class))
                .isNotEqualTo(oldId);
        assertThat(db.queryForObject("select resource_id from summer_interface_resource where source='OSGI' and active=true", String.class))
                .isNotEqualTo(oldApi);
        mvc.perform(write(post(PLUGIN + ":enable"), "old-install", 1)).andExpect(status().isConflict());
        mvc.perform(write(post(PLUGIN + ":enable"), "new-install", 7)).andExpect(status().isOk());
        mvc.perform(operation(oldId)).andExpect(status().isForbidden());
        mvc.perform(write(post(PLUGIN + ":disable"), "stop-again", 8)).andExpect(status().isOk());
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
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[?(@.pluginPage.pluginId == 'echo-demo')]").isEmpty());
        mvc.perform(get(TENANT + "/authorization/navigation").param("clientCode","web-business").with(tenant()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[?(@.pluginPage.pluginId == 'echo-demo')].group.name",
                        org.hamcrest.Matchers.contains("工作")));
        mvc.perform(get(TENANT + "/plugins").with(tenant())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].source").value("OSGI"))
                .andExpect(jsonPath("$.data.catalog").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].menus[0].menuId").value("plugins/echo-demo/demo"));
        mvc.perform(get(asset).with(tenant())).andExpect(status().isOk())
                .andExpect(header().string("X-Content-Type-Options","nosniff"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("createPage")));
        // Being granted the page does not expose a non-web client through the web UI.
        assertThat(db.update("update summer_menu_manifest_item set client_code='tablet',menu_group_id=null " +
                "where menu_id='plugins/echo-demo/demo'")).isOne();
        mvc.perform(get(TENANT + "/plugins").with(tenant())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isEmpty());
        mvc.perform(get(asset).with(tenant())).andExpect(status().isForbidden());
        assertThat(db.update("update summer_menu_manifest_item set client_code='web-business',menu_group_id='work' " +
                "where menu_id='plugins/echo-demo/demo'")).isOne();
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
