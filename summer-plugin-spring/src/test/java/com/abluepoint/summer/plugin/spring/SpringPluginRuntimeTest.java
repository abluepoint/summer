package com.abluepoint.summer.plugin.spring;

import com.abluepoint.summer.plugin.api.*;
import com.abluepoint.summer.plugin.spi.PluginAccess;
import com.abluepoint.summer.plugin.spi.PluginRequest;
import com.abluepoint.summer.plugin.spring.api.SpringPluginFactory;
import com.abluepoint.summer.plugin.spring.api.SpringPluginPackager;
import example.spring.InventoryController;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.jar.*;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.*;

class SpringPluginRuntimeTest {
    @TempDir Path store;
    private final DriverManagerDataSource data = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
    private final JdbcTemplate jdbc = new JdbcTemplate(data);
    private final SpringPluginFactory apps = new SpringPluginFactory(new DataSourceTransactionManager(data));

    private PluginRuntime runtime() {
        return PluginRuntime.open(store, store.resolve("work"), Duration.ofSeconds(8), null, apps);
    }

    private PluginRelease bundle(String version, UnaryOperator<String> change) throws Exception {
        String source = """
            {"pluginId":"inventory","displayName":"Inventory","domain":"TENANT","spiRange":"[1,2)","extensions":{}}
            """;
        var classes = List.<Class<?>>of(InventoryController.class, InventoryController.InventoryService.class,
                InventoryController.InventoryRepository.class, InventoryController.Edit.class, InventoryController.Item.class);
        var json = SpringPluginPackager.generate(source.getBytes(StandardCharsets.UTF_8), classes);
        var headers = new Manifest();
        var attrs = headers.getMainAttributes();
        attrs.putValue("Manifest-Version", "1.0");
        attrs.putValue("Bundle-ManifestVersion", "2");
        attrs.putValue("Bundle-SymbolicName", "example.inventory");
        attrs.putValue("Bundle-Version", version);
        attrs.putValue("Import-Package", "com.abluepoint.summer.plugin.spi;version=\"[1,2)\"," +
                String.join(",", new TreeSet<>(apps.imports())));
        var bytes = new ByteArrayOutputStream();
        try (var jar = new JarOutputStream(bytes, headers)) {
            jar.putNextEntry(new JarEntry("META-INF/summer-plugin.json"));
            jar.write(change.apply(new String(json, StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8));
            jar.closeEntry();
            for (var type : classes) {
                String name = type.getName().replace('.', '/') + ".class";
                jar.putNextEntry(new JarEntry(name));
                try (var input = type.getClassLoader().getResourceAsStream(name)) { input.transferTo(jar); }
                jar.closeEntry();
            }
        }
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray()));
        Files.write(store.resolve(hash + ".jar"), bytes.toByteArray());
        return new PluginRelease("test", "inventory", version,
                new PluginRelease.Artifact("example.inventory", version, hash), List.of(), Map.of());
    }

    @Test void springMappingsInjectComponentsAndUseTheHostTransaction() throws Exception {
        jdbc.execute("create table visits(id varchar(64))");
        var release = bundle("1.0.0", UnaryOperator.identity());
        var next = bundle("2.0.0", UnaryOperator.identity());
        PluginAccess scoped = id -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            jdbc.update("insert into visits(id) values (?)", id);
            return Map.of("suffix", "-stored");
        };
        try (var runtime = runtime()) {
            var before = runtime.inspect(release);
            assertThat(before.handlers()).isEmpty();
            assertThat(before.endpoints()).containsExactlyInAnyOrder("update", "list");
            assertThat(before.declaration()).contains("/inventory/{id}", "pluginRecordId", "application/json");
            var installed = runtime.prepare(release);
            assertThat(installed.handlers().get("update")).contains("InventoryController#edit");
            var rev = new PluginRuntime.Revision("inventory", release.artifactDigest(), 1);
            runtime.activate(rev);
            assertThat(runtime.invokeHttp(rev, "list", new PluginRequest("a", Map.of("name", "desk")), scoped))
                    .isEqualTo(List.of(Map.of("id", "1", "name", "desk", "request", "a")));
            var item = runtime.invoke(rev, "update", new PluginRequest("b", Map.of("id", "sku", "name", "desk")), scoped);
            assertThat(item.values()).isEqualTo(Map.of("id", "sku", "name", "desk-stored", "request", "b"));
            assertThatThrownBy(() -> runtime.invokeHttp(rev, "update",
                    new PluginRequest("c", Map.of("id","other","name","rollback")), scoped))
                    .isInstanceOf(IllegalStateException.class).hasMessage("rollback");
            assertThat(jdbc.queryForList("select id from visits", String.class)).containsExactly("sku");
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            runtime.release(release);
            assertThatThrownBy(() -> runtime.invokeHttp(rev, "list", new PluginRequest("d", Map.of()), scoped))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(runtime.prepare(next).handlers()).isEqualTo(installed.handlers());
            runtime.release(next);
            assertThat(runtime.installedBundles()).isEmpty();
        }
    }

    @Test void mismatchedPackageNeverPublishesAController() throws Exception {
        var bad = bundle("1.0.0", json -> json.replace("/inventory/list", "/inventory/other"));
        try (var runtime = runtime()) {
            assertThatThrownBy(() -> runtime.prepare(bad)).hasRootCauseMessage("Spring mappings differ from the reviewed declaration");
            assertThat(runtime.installedBundles()).isEmpty();
        }
    }

    @Test void drainPrecedesDestructionAndReloadCreatesANewApplication() throws Exception {
        var release = bundle("1.0.0", UnaryOperator.identity());
        var controllers = new ArrayList<Class<?>>();
        var factory = new PluginApplication.Factory() {
            public String type() { return apps.type(); }
            public Set<String> imports() { return apps.imports(); }
            public PluginApplication open(ClassLoader loader, PluginSnapshot descriptor) {
                try {
                    controllers.add(loader.loadClass(InventoryController.class.getName()));
                } catch (ClassNotFoundException failure) {
                    throw new AssertionError(failure);
                }
                return apps.open(loader, descriptor);
            }
        };
        try (var runtime = PluginRuntime.open(store, store.resolve("work"), Duration.ofSeconds(8), null, factory)) {
            runtime.inspect(release);
            assertThat(controllers).isEmpty();
            runtime.prepare(release);
            var first = controllers.getFirst();
            assertThat(first).isNotEqualTo(InventoryController.class);
            assertThat(first.getField("starts").getInt(null)).isOne();
            assertThat(first.getField("stops").getInt(null)).isZero();
            var rev = new PluginRuntime.Revision("inventory", release.artifactDigest(), 1);
            runtime.activate(rev);
            var entered = new java.util.concurrent.CountDownLatch(1);
            var done = new java.util.concurrent.CompletableFuture<Map<String, ?>>();
            try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
                var request = pool.submit(() -> runtime.invokeHttp(rev, "update",
                        new PluginRequest("c", Map.of("id","x","name","before")), id -> {
                            entered.countDown();
                            return done.orTimeout(10, java.util.concurrent.TimeUnit.SECONDS).join();
                        }));
                assertThat(entered.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                var drain = pool.submit(() -> runtime.release(release));
                try {
                    org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(4)).until(() -> !runtime.ready(rev));
                    assertThat(first.getField("stops").getInt(null)).isZero();
                    assertThat(drain.isDone()).isFalse();
                } finally {
                    done.complete(Map.of("suffix","ok"));
                }
                assertThatThrownBy(request::get).hasCauseInstanceOf(IllegalStateException.class);
                drain.get(5, java.util.concurrent.TimeUnit.SECONDS);
            }
            assertThat(first.getField("stops").getInt(null)).isOne();
            runtime.prepare(release);
            assertThat(controllers.getLast()).isNotSameAs(first);
            assertThat(controllers.getLast().getField("starts").getInt(null)).isOne();
        }
        assertThat(controllers.getLast().getField("stops").getInt(null)).isOne();
    }

    @Test void neverSilentlyDropsTransactionSemantics() throws Exception {
        var release = bundle("1.0.0", UnaryOperator.identity());
        try (var runtime = PluginRuntime.open(store, store.resolve("work"), Duration.ofSeconds(8), null,
                new SpringPluginFactory(null))) {
            assertThatThrownBy(() -> runtime.prepare(release)).hasRootCauseMessage("No plugin transaction manager");
            assertThat(runtime.installedBundles()).isEmpty();
        }
    }
}
