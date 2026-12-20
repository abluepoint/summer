package com.abluepoint.summer.plugin;

import aQute.bnd.osgi.*;
import com.abluepoint.summer.plugin.api.*;
import com.abluepoint.summer.plugin.api.PluginRelease.Artifact;
import com.abluepoint.summer.plugin.api.PluginRuntime.Revision;
import com.abluepoint.summer.plugin.consumer.Activator;
import example.assets.Hello;
import com.abluepoint.summer.plugin.spi.PluginRequest;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.*;

class PluginRuntimeTest {
    @TempDir Path store;
    Artifact library;
    PluginRelease ledger;
    PluginRuntime runtime;
    Revision revision;

    @BeforeEach void start() throws Exception {
        library = bundle("example.assets.api", "1.0.0", Hello.class, null);
        ledger = release("ledger", "1.0.0", "ui/page.mjs");
        revision = new Revision("ledger", ledger.artifactDigest(), 1);
        runtime = open();
    }

    private PluginRuntime open() {
        return PluginRuntime.open(store, store.resolve("node & test"), Duration.ofSeconds(8));
    }

    @AfterEach void stop() { if (runtime != null) runtime.close(); }

    @Test void sharesBundlesAndRequiresExplicitPublication() throws Exception {
        assertThat(runtime.inspect(ledger).endpoints()).containsExactly("detail");
        assertThat(runtime.installedBundles()).isEmpty();
        var report = release("report", "1.0.0", "ui/page.mjs");
        runtime.prepare(ledger);
        assertThat(runtime.ready(revision)).isFalse();
        assertThatThrownBy(() -> call(revision)).isInstanceOf(IllegalStateException.class);
        runtime.activate(revision);
        var bytes = runtime.asset(revision, "assets", PluginRuntime.Asset.MODULE);
        assertThat(new String(bytes)).isEqualTo("export const page = 1");
        bytes[0] = 0;
        assertThat(runtime.asset(revision, "assets", PluginRuntime.Asset.MODULE)[0]).isEqualTo((byte)'e');
        assertThatThrownBy(() -> call(new Revision("ledger", ledger.artifactDigest(), 2)))
                .isInstanceOf(IllegalStateException.class);
        call(revision);
        runtime.prepare(report);
        Revision other = new Revision("report", report.artifactDigest(), 7);
        runtime.activate(other);
        assertThat(runtime.installedBundles()).hasSize(3);
        call(other);
        runtime.release(ledger);
        assertThat(runtime.installedBundles()).containsExactlyInAnyOrder("example.assets.api/1.0.0", "example.report/1.0.0");
        assertThatThrownBy(() -> call(revision)).isInstanceOf(IllegalStateException.class);
        call(other);
        runtime.release(report);
        assertThat(runtime.installedBundles()).isEmpty();
        runtime.prepare(ledger);
        runtime.release(ledger);
    }

    @Test void rejectsUnknownProvidersAndSpiMismatchBeforeActivation() throws Exception {
        var missing = new PluginRelease("test", "ledger", "1.0.0", ledger.main(), List.of(), Map.of());
        assertThatThrownBy(() -> runtime.prepare(missing)).hasMessageContaining("Undeclared package provider");
        var mismatched = release("mismatch", "1.0.0", "ui/page.mjs");
        assertThatThrownBy(() -> runtime.prepare(mismatched)).hasMessageContaining("SPI range differs");
        assertThat(runtime.installedBundles()).isEmpty();
    }

    @Test void rejectsTamperingAndBadPathsBeforeStartingCode() throws Exception {
        var bad = release("report", "1.0.0", "ui/../escape.mjs");
        assertThatThrownBy(() -> runtime.prepare(bad)).isInstanceOf(IllegalArgumentException.class);
        Path file = store.resolve(ledger.main().sha256() + ".jar");
        var original = Files.readAllBytes(file);
        Files.writeString(file, "changed");
        assertThatThrownBy(() -> runtime.prepare(ledger)).hasMessageContaining("digest mismatch");
        Files.delete(file);
        Files.createSymbolicLink(file, Files.write(store.resolve("outside.jar"), original));
        assertThatThrownBy(() -> runtime.prepare(ledger)).isInstanceOf(IllegalArgumentException.class);
        assertThat(runtime.installedBundles()).isEmpty();
    }

    @Test void rejectsConflictsAndCompensatesForMissingService() throws Exception {
        runtime.prepare(ledger);
        runtime.activate(revision);
        var report = release("report", "1.0.0", "ui/page.mjs");
        var conflict = new PluginRelease("test", "report", "1.0.0", report.main(), List.of(),
                Map.of("assets", bundle("example.assets.api", "2.0.0", Hello.class, null)));
        assertThatThrownBy(() -> runtime.prepare(conflict)).isInstanceOf(IllegalArgumentException.class);
        var missing = release("missing", "1.0.0", "ui/page.mjs");
        assertThatThrownBy(() -> runtime.prepare(missing)).isInstanceOf(IllegalStateException.class);
        assertThat(runtime.installedBundles()).hasSize(2);
        call(revision);
    }

    @Test void rejectsSecondFrameworkAndReleasesPropertiesForRestart() {
        assertThatThrownBy(this::open).isInstanceOf(IllegalStateException.class);
        runtime.prepare(ledger);
        runtime.close();
        assertThat(System.getProperty("karaf.data")).isNull();
        runtime = open();
        assertThat(runtime.installedBundles()).isEmpty();
        runtime.prepare(ledger);
        runtime.activate(revision);
        call(revision);
    }

    @Test void serviceLossImmediatelyInvalidatesTheWholeRevision() {
        runtime.prepare(ledger);
        runtime.activate(revision);
        assertThatThrownBy(() -> runtime.invoke(revision, "detail",
                new PluginRequest("unregister", Map.of()), ignored -> Map.of())).isInstanceOf(IllegalStateException.class);
        assertThat(runtime.ready(revision)).isFalse();
    }

    @Test void drainsBeforeRemovingBundles() throws Exception {
        runtime.prepare(ledger);
        runtime.activate(revision);
        var entered = new CountDownLatch(1);
        var complete = new CompletableFuture<Map<String, ?>>();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var running = pool.submit(() -> runtime.invoke(revision, "detail", new PluginRequest("id", Map.of()), id -> {
                entered.countDown();
                return complete.orTimeout(10, TimeUnit.SECONDS).join();
            }));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            var drain = pool.submit(() -> runtime.release(ledger));
            try {
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(4)).until(() -> !runtime.ready(revision));
                assertThat(drain.isDone()).isFalse();
                assertThatThrownBy(() -> call(revision)).isInstanceOf(IllegalStateException.class);
            } finally {
                complete.complete(Map.of());
            }
            assertThatThrownBy(running::get).hasCauseInstanceOf(IllegalStateException.class);
            drain.get(8, TimeUnit.SECONDS);
            assertThat(runtime.installedBundles()).isEmpty();
        }
    }

    private void call(Revision revision) {
        var result = runtime.invoke(revision, "detail", new PluginRequest("id", Map.of()), id -> Map.of("id", id));
        assertThat(result.values().get("api")).isEqualTo("shared-ok");
        assertThat(result.values().get("record")).isEqualTo(Map.of("id", "asset"));
    }

    private PluginRelease release(String id, String version, String path) throws Exception {
        String declaration = """
                {"pluginId":"%s","displayName":"Demo","spiRange":"[1,2)","uiSdkRange":"[1,2)","domain":"TENANT",
                 "extensions":{"summer.http.endpoint@1":[{"id":"%s","method":"GET","path":"/asset"}],
                 "summer.ui.menu@1":[{"id":"assets","page":{"kind":"react-esm.v1","module":"%s"}}]}}
                """.formatted(id, id.equals("missing") ? "absent" : "detail", path);
        if ("mismatch".equals(id)) declaration = declaration.replace("[1,2)", "[1,3)");
        return new PluginRelease("test", id, version, bundle("example." + id, version, Activator.class, declaration),
                List.of(), Map.of("assets", library));
    }

    private Artifact bundle(String name, String version, Class<?> type, String declaration) throws Exception {
        try (var analyzer = new Analyzer(); var jar = new Jar(name)) {
            String classFile = type.getName().replace('.', '/') + ".class";
            jar.putResource(classFile, new EmbeddedResource(type.getResourceAsStream("/" + classFile).readAllBytes(), 0));
            analyzer.setJar(jar);
            analyzer.setProperty(Constants.BUNDLE_SYMBOLICNAME, name);
            analyzer.setProperty(Constants.BUNDLE_VERSION, version);
            analyzer.setProperty(Constants.REPRODUCIBLE, "true");
            if (declaration == null) {
                analyzer.setProperty(Constants.EXPORT_PACKAGE, type.getPackageName() + ";version=" + version);
            } else {
                jar.putResource("META-INF/summer-plugin.json", new EmbeddedResource(declaration, 0));
                jar.putResource("ui/page.mjs", new EmbeddedResource("export const page = 1", 0));
                analyzer.setProperty(Constants.BUNDLE_ACTIVATOR, type.getName());
                analyzer.setProperty(Constants.IMPORT_PACKAGE,
                        "com.abluepoint.summer.plugin.spi;version=\"[1,2)\",*");
            }
            jar.setManifest(analyzer.calcManifest());
            assertThat(analyzer.getErrors()).isEmpty();
            var out = new ByteArrayOutputStream();
            jar.write(out);
            byte[] bytes = out.toByteArray();
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            Files.write(store.resolve(digest + ".jar"), bytes);
            return new Artifact(name, version, digest);
        }
    }
}
