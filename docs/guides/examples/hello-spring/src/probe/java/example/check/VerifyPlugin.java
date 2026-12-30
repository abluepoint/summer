package example.check;

import com.abluepoint.summer.plugin.api.PluginRelease;
import com.abluepoint.summer.plugin.api.PluginRuntime;
import com.abluepoint.summer.plugin.spi.PluginRequest;
import com.abluepoint.summer.plugin.spring.api.SpringPluginFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.apache.catalina.webresources.TomcatURLStreamHandlerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Exercise the upload, Spring MVC invocation and unload paths with the actual example JAR. */
public final class VerifyPlugin {
    public static void main(String[] args) throws Exception {
        Path jar = Path.of(args[0]);
        Path build = Path.of(args[1]);
        String publisher = args[2], id = args[3], version = args[4], symbolicName = args[5];
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar)));
        var release = new PluginRelease(publisher, id, version,
                new PluginRelease.Artifact(symbolicName, version, hash), List.of(), Map.of());

        // Exercise real read-only Spring transactions without connecting to the management database.
        var manager = new DataSourceTransactionManager(new DriverManagerDataSource("jdbc:sqlite::memory:"));
        Path work = Files.createTempDirectory(build, "verify-");
        TomcatURLStreamHandlerFactory.register();
        try (var runtime = PluginRuntime.open(null, work, Duration.ofSeconds(15),
                TomcatURLStreamHandlerFactory.getInstance()::addUserFactory, new SpringPluginFactory(manager))) {
            try (var input = Files.newInputStream(jar); var upload = runtime.inspectUpload(input)) {
                check(upload.release().equals(release), "The manifest does not match the expected plugin");
                check(runtime.installedBundles().isEmpty(), "Preview executed the plugin");
                upload.retain();
            }
            var snapshot = runtime.prepare(release);
            check("TENANT".equals(snapshot.domain()), "Expected a tenant plugin");
            check(snapshot.endpoints().equals(Set.of("greet", "translate")), "Check endpoint IDs");
            check(snapshot.pages().keySet().equals(Set.of("greeting")), "Check page IDs");
            var rev = new PluginRuntime.Revision(id, release.artifactDigest(), 1);
            runtime.activate(rev);
            check(runtime.ready(rev), "Plugin did not start");
            check("ACTIVE".equals(runtime.mainBundle(rev).orElseThrow().state()), "Bundle not active");
            var result = runtime.invoke(rev, "greet", new PluginRequest("local-check", Map.of("name", "Summer")),
                    ignored -> { throw new AssertionError("The sample must not read host data"); });
            check("你好，Summer！".equals(result.values().get("message")), "Wrong greeting");
            check("local-check".equals(result.values().get("requestId")), "Wrong request ID");
            var translated = runtime.invoke(rev, "translate", new PluginRequest("post-check",
                    Map.of("language","en","name","Summer")), ignored -> Map.of());
            check("Hello, Summer!".equals(translated.values().get("message")), "Wrong body binding");
            check(runtime.asset(rev, "greeting", PluginRuntime.Asset.MODULE).length > 0, "Missing module");
            check(runtime.asset(rev, "greeting", PluginRuntime.Asset.STYLE).length > 0, "Missing style");
            runtime.release(release);
            check(!runtime.ready(rev) && runtime.installedBundles().isEmpty(), "Bundle still loaded");
        } finally {
            Files.deleteIfExists(work.resolve("uploads/" + release.main().sha256() + ".jar"));
            Files.deleteIfExists(work.resolve("uploads"));
            Files.deleteIfExists(work);
        }

        System.out.println("PASS  " + id + " " + version + "  ACTIVE -> 你好，Summer！ -> Hello, Summer! -> unloaded");
        System.out.println("JAR SHA-256     " + hash);
        System.out.println("Release digest  " + release.artifactDigest());
        System.out.println("Upload JAR      " + jar);
    }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }
}
