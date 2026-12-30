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

/** Development check for the single-bundle example. Never modifies the server's approval list. */
public final class VerifyPlugin {
    public static void main(String[] args) throws Exception {
        Path jar = Path.of(args[0]);
        Path build = Path.of(args[1]);
        String publisher = args[2], id = args[3], version = args[4], symbolicName = args[5], index = args[6];
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar)));
        var release = new PluginRelease(publisher, id, version,
                new PluginRelease.Artifact(symbolicName, version, hash), List.of(), Map.of());

        // Exercise real read-only Spring transactions without connecting to the management database.
        var manager = new DataSourceTransactionManager(new DriverManagerDataSource("jdbc:sqlite::memory:"));
        Path store = Files.createTempDirectory(build, "verify-");
        Path candidate = Files.copy(jar, store.resolve(hash + ".jar"));
        TomcatURLStreamHandlerFactory.register();
        try (var runtime = PluginRuntime.open(store, build.resolve("probe-work"), Duration.ofSeconds(15),
                TomcatURLStreamHandlerFactory.getInstance()::addUserFactory, new SpringPluginFactory(manager))) {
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
            Files.deleteIfExists(candidate);
            Files.deleteIfExists(store);
        }

        Path output = Files.createDirectories(build.resolve("review").resolve(version).resolve(hash));
        Path packaged = output.resolve(hash + ".jar");
        if (!Files.exists(packaged)) Files.copy(jar, packaged);
        check(Files.mismatch(jar, packaged) == -1, "Existing review file differs");
        Files.writeString(output.resolve("release.txt"), release.canonical());
        Files.writeString(output.resolve("registration.json"), """
                {"pluginId":"%s","version":"%s","artifactDigest":"%s"}
                """.formatted(id, version, release.artifactDigest()));
        Files.writeString(output.resolve("approved-entry.properties"), """
                summer.plugin.approved[%1$s].publisher=%2$s
                summer.plugin.approved[%1$s].plugin-id=%3$s
                summer.plugin.approved[%1$s].version=%4$s
                summer.plugin.approved[%1$s].main.symbolic-name=%5$s
                summer.plugin.approved[%1$s].main.version=%4$s
                summer.plugin.approved[%1$s].main.sha256=%6$s
                """.formatted(index, publisher, id, version, symbolicName, hash));
        System.out.println("PASS  " + id + " " + version + "  ACTIVE -> 你好，Summer！ -> Hello, Summer! -> unloaded");
        System.out.println("JAR SHA-256     " + hash);
        System.out.println("Release digest  " + release.artifactDigest());
        System.out.println("Review files    " + output);
    }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }
}
