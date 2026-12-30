package com.abluepoint.summer.plugin;

import aQute.bnd.osgi.*;
import com.abluepoint.summer.plugin.api.*;
import com.abluepoint.summer.plugin.api.PluginRelease.Artifact;
import com.abluepoint.summer.plugin.api.PluginRuntime.Revision;
import com.abluepoint.summer.plugin.consumer.Inventory;
import example.assets.Hello;
import com.abluepoint.summer.plugin.spi.PluginRequest;
import com.abluepoint.summer.plugin.spi.PluginAccess;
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

    // Keep the core independent of Spring. The adapter exposes a controller method from the main loader.
    private final PluginApplication.Factory controllers = new PluginApplication.Factory() {
        public String type() { return "spring-mvc"; }
        public Set<String> imports() { return Set.of(); }
        public PluginApplication open(ClassLoader loader, PluginSnapshot snapshot) {
            try {
                Class<?> type = loader.loadClass(Inventory.class.getName());
                assertThat(type.getClassLoader()).isSameAs(loader);
                var instance = type.getConstructor().newInstance();
                var method = type.getMethod("detail", PluginRequest.class, PluginAccess.class);
                return new PluginApplication() {
                    boolean active = true;
                    public Map<String,String> handlers() { return Map.of("detail","Inventory#detail"); }
                    public boolean ready() { return active; }
                    public void close() { active = false; }
                    public Object invoke(String id, PluginRequest request, PluginAccess access) {
                        if ("close".equals(request.requestId())) close();
                        try { return method.invoke(instance, request, access); }
                        catch (java.lang.reflect.InvocationTargetException e) {
                            if (e.getCause() instanceof RuntimeException failure) throw failure;
                            throw new IllegalStateException(e.getCause());
                        } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
                    }
                };
            } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
        }
    };

    private PluginRuntime open() {
        return PluginRuntime.open(store, store.resolve("node & test"), Duration.ofSeconds(8), null, controllers);
    }

    @AfterEach void stop() { if (runtime != null) runtime.close(); }

    @Test void configurationRequiresADeclaredOperationAndCannotEscapeItsInvocation() throws Exception {
        String key = "\"summer.configuration.read@1\":";
        for (String invalid : List.of("[]", "[{\"id\":\"detail\"}]",
                "[{\"id\":\"other\",\"parameters\":[\"asset.name.max-length\"]}]",
                "[{\"id\":\"detail\",\"dictionaries\":[\"a-category\",\"a-category\"]}]",
                "[{\"id\":\"detail\",\"tenant\":\"x\",\"parameters\":[\"asset.name.max-length\"]}]")) {
            var bad = extended(key + invalid);
            assertThatThrownBy(() -> runtime.inspect(bad)).isInstanceOf(IllegalArgumentException.class);
        }
        var candidate = extended(key + "[{\"id\":\"detail\",\"parameters\":[\"asset.name.max-length\"]}]");
        var rev = new Revision("metrics", candidate.artifactDigest(), 1);
        runtime.prepare(candidate);
        runtime.activate(rev);
        var reads = new ArrayList<String>();
        var access = new com.abluepoint.summer.plugin.spi.PluginAccess() {
            @Override public Map<String, ?> read(String id) { throw new AssertionError(); }
            @Override public com.abluepoint.summer.plugin.spi.PublishedConfiguration configuration() {
                return new com.abluepoint.summer.plugin.spi.PublishedConfiguration() {
                    @Override public List<Option> dictionary(String code) { throw new AssertionError(); }
                    @Override public int integer(String key) { reads.add(key); return 12; }
                };
            }
        };
        assertThat(runtime.invoke(rev, "detail", new PluginRequest("remember", Map.of(), "alpha"), access)
                .values().get("limit")).isEqualTo(12);
        assertThatThrownBy(() -> runtime.invoke(rev, "detail", new PluginRequest("expired", Map.of(), "beta"), access))
                .hasMessageContaining("Expired plugin call");
        assertThatThrownBy(() -> runtime.invoke(rev, "detail", new PluginRequest("undeclared", Map.of(), "alpha"), access))
                .isInstanceOf(com.abluepoint.summer.common.error.SummerException.class);
        assertThat(reads).containsExactly("asset.name.max-length");
    }

    @Test void versionedExtensionsPrepareOnlyAfterInspectionAndAlwaysUnwindInReverse() throws Exception {
        var events = new ArrayList<String>();
        var point = new ExtensionPoint<String>() {
            public Key key() { return new Key("test.metrics", 2); }
            public String validate(Contribution item) {
                assertThat(item.pluginId()).isEqualTo("metrics");
                assertThat(item.operations()).containsEntry("detail", "GET");
                return item.id();
            }
            public Prepared prepare(PluginSnapshot owner, String id) {
                assertThat(owner.handlers()).containsKey("detail");
                events.add("+" + id);
                if ("broken".equals(id)) throw new IllegalStateException("broken contribution");
                return () -> events.add("-" + id);
            }
        };
        runtime.close();
        var work = store.resolve("registry");
        assertThatThrownBy(() -> PluginRuntime.open(store, work, Duration.ofSeconds(8), null, controllers,
                List.of(point, point))).hasRootCauseMessage("Duplicate extension point: test.metrics@2");
        runtime = PluginRuntime.open(store, work, Duration.ofSeconds(8), null, controllers, List.of(point));
        for (var invalid : List.of("\"test.metrics@1\":[{\"id\":\"one\"}]",
                "\"test.metrics@02\":[{\"id\":\"one\"}]",
                "\"test.metrics@2\":[{\"id\":\"one\"},{\"id\":\"one\"}]",
                "\"test.metrics@2\":[],\"test.metrics@2\":[]",
                "\"summer.http.endpoint@2\":[],\"test.metrics@2\":[]")) {
            var release = extended(invalid);
            try (var bytes = Files.newInputStream(store.resolve(release.main().sha256() + ".jar"))) {
                assertThatThrownBy(() -> runtime.inspectUpload(bytes))
                        .isInstanceOf(IllegalArgumentException.class);
            }
            assertThatThrownBy(() -> runtime.prepare(release)).isInstanceOf(IllegalArgumentException.class);
        }
        var broken = extended("\"test.metrics@2\":[{\"id\":\"one\"},{\"id\":\"two\"},{\"id\":\"broken\"}]");
        runtime.inspect(broken);
        assertThat(events).isEmpty();
        assertThatThrownBy(() -> runtime.prepare(broken)).hasRootCauseMessage("broken contribution");
        assertThat(events).containsExactly("+one", "+two", "+broken", "-two", "-one");
        assertThat(runtime.installedBundles()).isEmpty();
        events.clear();
        var ok = extended("\"test.metrics@2\":[{\"id\":\"one\"},{\"id\":\"two\"}]", "2.0.0");
        var snapshot = runtime.prepare(ok);
        assertThat(runtime.prepare(ok)).isSameAs(snapshot);
        assertThat(events).containsExactly("+one", "+two");
        runtime.release(ok);
        runtime.release(ok);
        assertThat(events).containsExactly("+one", "+two", "-two", "-one");
    }

    @Test void failedCleanupRetainsOnlyUnreleasedHandlesForRetry() throws Exception {
        var closes = new ArrayList<String>();
        var point = new ExtensionPoint<String>() {
            public Key key() { return new Key("test.retry", 1); }
            public String validate(Contribution input) { return input.id(); }
            public Prepared prepare(PluginSnapshot owner, String id) {
                if (id.equals("broken")) throw new IllegalArgumentException("Preflight failed");
                return () -> {
                    closes.add(id);
                    if (closes.size() == 1) throw new IllegalStateException("Close failed");
                };
            }
        };
        runtime.close();
        runtime = PluginRuntime.open(store, store.resolve("retry"), Duration.ofSeconds(8), null, controllers, List.of(point));
        var candidate = extended("\"test.retry@1\":[{\"id\":\"a\"},{\"id\":\"b\"},{\"id\":\"broken\"}]");
        assertThatThrownBy(() -> runtime.prepare(candidate)).hasRootCauseMessage("Preflight failed");
        assertThat(closes).containsExactly("b","a");
        assertThatThrownBy(() -> runtime.prepare(candidate)).hasMessageContaining("cleanup is pending");
        runtime.release(candidate);
        runtime.release(candidate);
        assertThat(closes).containsExactly("b","a","b");
        assertThat(runtime.installedBundles()).isEmpty();
    }

    private PluginRelease extended(String extra) throws Exception {
        return extended(extra, "1.0.0");
    }

    private PluginRelease extended(String extra, String version) throws Exception {
        String document = """
                {"backend":"spring-mvc","pluginId":"metrics","displayName":"Metrics","spiRange":"[1,2)","domain":"TENANT",
                 "extensions":{%s,"summer.http.endpoint@1":[{"id":"detail","method":"GET","path":"/asset"}]}}
                """.formatted(extra);
        var main = bundle("example.metrics", version, Inventory.class, document);
        return new PluginRelease("test", "metrics", version, main, List.of(), Map.of("assets", library));
    }

    @Test void previewIsStaticAndExplicitRetentionSurvivesNodeRestart() throws Exception {
        var jar = store.resolve(ledger.main().sha256() + ".jar");
        var bytes = Files.readAllBytes(jar);
        Files.delete(jar);
        try (var cancelled = runtime.inspectUpload(new java.io.ByteArrayInputStream(bytes))) {
            assertThat(cancelled.main()).isEqualTo(ledger.main());
            assertThat(cancelled.snapshot().pluginId()).isEqualTo("ledger");
        }
        assertThatThrownBy(() -> runtime.inspect(ledger)).isInstanceOf(IllegalArgumentException.class);
        for (int i = 0; i < 2; i++) {
            try (var preview = runtime.inspectUpload(new java.io.ByteArrayInputStream(bytes))) {
                assertThat(preview.release().publisher()).isEqualTo("test");
                assertThat(preview.snapshot().handlers()).isEmpty();
                assertThat(preview.snapshot().pages()).containsKey("assets");
                assertThat(runtime.installedBundles()).isEmpty();
                assertThat(jar).doesNotExist();
                preview.retain();
            }
        }
        runtime.close();
        runtime = open();
        runtime.prepare(ledger);
        runtime.activate(revision);
        call(revision);
        runtime.release(ledger);
        Files.writeString(store.resolve("node & test/uploads").resolve(jar.getFileName()), "changed");
        assertThatThrownBy(() -> runtime.prepare(ledger)).hasMessageContaining("digest mismatch");
    }

    @Test void sharesBundlesAndRequiresExplicitPublication() throws Exception {
        assertThat(runtime.inspect(ledger).endpoints()).containsExactly("detail");
        assertThat(PluginRelease.fromCanonical(ledger.canonical())).isEqualTo(ledger);
        assertThatThrownBy(() -> PluginRelease.fromCanonical(ledger.canonical() + "extra\n"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(runtime.installedBundles()).isEmpty();
        var report = release("report", "1.0.0", "ui/page.mjs");
        runtime.prepare(ledger);
        assertThat(runtime.ready(revision)).isFalse();
        assertThat(runtime.mainBundle(revision)).isEmpty();
        assertThatThrownBy(() -> call(revision)).isInstanceOf(IllegalStateException.class);
        runtime.activate(revision);
        assertThat(runtime.mainBundle(revision).orElseThrow().state()).isEqualTo("ACTIVE");
        assertThat(runtime.mainBundle(revision).orElseThrow().id()).isPositive();
        assertThat(runtime.mainBundle(new Revision("ledger", ledger.artifactDigest(), 2))).isEmpty();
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
        assertThat(runtime.mainBundle(revision)).isEmpty();
        assertThat(runtime.installedBundles()).containsExactlyInAnyOrder("example.assets.api/1.0.0", "example.report/1.0.0");
        assertThatThrownBy(() -> call(revision)).isInstanceOf(IllegalStateException.class);
        call(other);
        runtime.release(report);
        assertThat(runtime.installedBundles()).isEmpty();
        runtime.prepare(ledger);
        runtime.release(ledger);
    }

    @Test void uploadRejectsInvalidDeclarationsWithoutStagingOrStartingBundles() throws Exception {
        var badPath = release("report", "1.0.0", "ui/../escape.mjs");
        var badSpi = release("mismatch", "1.0.0", "ui/page.mjs");
        for (var artifact : List.of(library, badPath.main(), badSpi.main())) {
            try (var stream = Files.newInputStream(store.resolve(artifact.sha256() + ".jar"))) {
                assertThatThrownBy(() -> runtime.inspectUpload(stream))
                        .isInstanceOf(IllegalArgumentException.class);
            }
        }
        try (var files = Files.walk(store.resolve("node & test"))) {
            assertThat(files.filter(p -> p.getFileName().toString().startsWith("upload-"))).isEmpty();
        }
        assertThat(runtime.installedBundles()).isEmpty();
    }

    @Test void httpCannotFallBackToAServiceOrActivator() throws Exception {
        for (String name : List.of("old-http","old-activator")) {
            var content = """
                    {"pluginId":"%s","displayName":"Legacy","spiRange":"[1,2)","domain":"TENANT",
                     "extensions":{"summer.http.endpoint@1":[{"id":"detail","method":"GET","path":"/asset"}]}}
                    """.formatted(name);
            if (name.equals("old-activator"))
                content = content.replace("\"extensions\"", "\"backend\":\"spring-mvc\",\"extensions\"");
            var artifact = bundle("example." + name, "1.0.0", Inventory.class, content);
            try (var bytes = Files.newInputStream(store.resolve(artifact.sha256() + ".jar"))) {
                assertThatThrownBy(() -> runtime.inspectUpload(bytes)).isInstanceOf(IllegalArgumentException.class);
            }
            var release = new PluginRelease("test", name, "1.0.0", artifact, List.of(), Map.of("assets",library));
            assertThatThrownBy(() -> runtime.prepare(release)).isInstanceOf(IllegalArgumentException.class);
            assertThat(runtime.installedBundles()).isEmpty();
        }
    }

    @Test void aPageOnlyPackageCanBeInstalledWithoutAnActivatorOrController() throws Exception {
        var document = """
                {"pluginId":"page-only","displayName":"公告","domain":"TENANT","spiRange":"[1,2)","uiSdkRange":"[1,2)",
                 "extensions":{"summer.ui.menu@1":[{"id":"news","page":{"kind":"react-esm.v1","module":"ui/page.mjs"}}]}}
                """;
        var main = bundle("example.news", "1.0.0", Hello.class, document, "示例开发团队");
        try (var bytes = Files.newInputStream(store.resolve(main.sha256() + ".jar"));
             var preview = runtime.inspectUpload(bytes)) {
            assertThat(preview.vendor()).isEqualTo("示例开发团队");
            assertThat(preview.release().publisher()).isEqualTo("local");
            assertThat(preview.snapshot().endpoints()).isEmpty();
            assertThat(preview.snapshot().pages()).containsOnlyKeys("news");
            assertThat(runtime.installedBundles()).isEmpty();
            preview.retain();
            var release = preview.release();
            var snapshot = runtime.prepare(release);
            assertThat(snapshot.hasSupportedHandlers()).isTrue();
            var rev = new Revision(release.pluginId(), release.artifactDigest(), 1);
            runtime.activate(rev);
            assertThat(runtime.asset(rev, "news", PluginRuntime.Asset.MODULE)).isNotEmpty();
            runtime.release(release);
            assertThat(runtime.installedBundles()).isEmpty();
        }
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

    @Test void rejectsConflictsAndCompensatesForMissingController() throws Exception {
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

    @Test void applicationLossImmediatelyInvalidatesTheWholeRevision() {
        runtime.prepare(ledger);
        runtime.activate(revision);
        assertThatThrownBy(() -> runtime.invoke(revision, "detail",
                new PluginRequest("close", Map.of()), ignored -> Map.of())).isInstanceOf(IllegalStateException.class);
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
                {"backend":"spring-mvc","pluginId":"%s","displayName":"Demo","spiRange":"[1,2)","uiSdkRange":"[1,2)","domain":"TENANT",
                 "extensions":{"summer.http.endpoint@1":[{"id":"%s","method":"GET","path":"/asset"}],
                 "summer.ui.menu@1":[{"id":"assets","page":{"kind":"react-esm.v1","module":"%s"}}]}}
                """.formatted(id, id.equals("missing") ? "absent" : "detail", path);
        if ("mismatch".equals(id)) declaration = declaration.replace("[1,2)", "[1,3)");
        return new PluginRelease("test", id, version, bundle("example." + id, version, Inventory.class, declaration),
                List.of(), Map.of("assets", library));
    }

    private Artifact bundle(String name, String version, Class<?> type, String declaration) throws Exception {
        return bundle(name, version, type, declaration, "test");
    }

    private Artifact bundle(String name, String version, Class<?> type, String declaration, String vendor) throws Exception {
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
                analyzer.setProperty(Constants.BUNDLE_VENDOR, vendor);
                analyzer.setProperty(Constants.IMPORT_PACKAGE,
                        "com.abluepoint.summer.plugin.spi;version=\"[1,2)\",*");
            }
            jar.setManifest(analyzer.calcManifest());
            if (name.endsWith("old-activator"))
                jar.getManifest().getMainAttributes().putValue("Bundle-Activator",type.getName());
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
