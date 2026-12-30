package example.check;

import com.abluepoint.summer.plugin.api.PluginRelease;
import com.abluepoint.summer.plugin.api.PluginRuntime;
import com.abluepoint.summer.plugin.spi.PluginRequest;
import com.abluepoint.summer.plugin.api.PluginInvocation;
import com.abluepoint.summer.plugin.spring.api.PluginJournal;
import com.abluepoint.summer.plugin.spi.PublishedConfiguration;
import com.abluepoint.summer.plugin.spring.api.SpringPluginFactory;
import com.abluepoint.summer.plugin.spring.api.PluginDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import javax.sql.DataSource;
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
import java.util.UUID;

/** Development check for the single-bundle example. Never modifies the server's approval list. */
public final class VerifyPlugin {
    // Isolated packaging probe. Host authorization and actual publication versions are covered by MockMvc.
    private static final PluginInvocation FIXTURE = new PluginInvocation() {
        @Override public Records records(String table, String action) {
            check("asset".equals(table), "Unregistered logical table");
            return new Records(1, false, true, "probe", Set.of(), "engineering");
        }
        @Override public Command command() {
            return new Command("probe-installation", "probe", "2.0.0", 1, UUID.randomUUID().toString());
        }
        public Map<String, ?> read(String id) { throw new AssertionError("Unexpected host read"); }
        public PublishedConfiguration configuration() {
            return new PublishedConfiguration() {
                public List<Option> dictionary(String code) {
                    check(code.equals("asset-category"), "Unknown dictionary");
                    return List.of(new Option("desk", "Desk", 1));
                }
                public int integer(String key) {
                    check(key.equals("asset.name.max-length"), "Unknown parameter");
                    return 20;
                }
            };
        }
    };
    public static void main(String[] args) throws Exception {
        Path jar = Path.of(args[0]);
        Path build = Path.of(args[1]);
        String publisher = args[2], id = args[3], version = args[4], symbolicName = args[5], index = args[6];
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar)));
        var release = new PluginRelease(publisher, id, version,
                new PluginRelease.Artifact(symbolicName, version, hash), List.of(), Map.of());

        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        verify(jar, build, release, source, "check_a_", "check_b");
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
        System.out.println("PASS  " + id + " " + version + "  TABLE_PREFIX + SCHEMA -> CRUD -> tenant isolation -> unloaded");
        System.out.println("JAR SHA-256     " + hash);
        System.out.println("Release digest  " + release.artifactDigest());
        System.out.println("Review files    " + output);
    }

    public static void verify(Path jar, Path build, PluginRelease release, DataSource source,
                              String prefix, String schema) throws Exception {
        TomcatURLStreamHandlerFactory.register();
        String id = release.pluginId();
        Path store = Files.createTempDirectory(build, "verify-");
        Path candidate = Files.copy(jar, store.resolve(release.main().sha256() + ".jar"));
        try {
            for (var ns : List.of(new PluginDatabase.Namespace(PluginDatabase.Mode.TABLE_PREFIX, prefix, null, true),
                    new PluginDatabase.Namespace(PluginDatabase.Mode.SCHEMA, null, schema, true))) {
                var app = new PluginDatabase(source, source, ns);
                var factory = new SpringPluginFactory(null, Map.of(id, app));
                try (var runtime = PluginRuntime.open(store, build.resolve("probe-work"), Duration.ofSeconds(15),
                        TomcatURLStreamHandlerFactory.getInstance()::addUserFactory, factory)) {
                    var snapshot = runtime.prepare(release);
                    boolean configured = !snapshot.configurationReads().isEmpty();
                    check(snapshot.endpoints().equals(configured ? Set.of("list","create","rename","remove","settings")
                            : Set.of("list","create","rename","remove")), "Unexpected operations");
                    var rev = new PluginRuntime.Revision(id, release.artifactDigest(), 1);
                    runtime.activate(rev);
                    check(runtime.asset(rev,"inventory",PluginRuntime.Asset.MODULE).length > 0, "Missing page");
                    check(list(runtime,rev,"alpha").isEmpty(), "Unexpected existing data");
                    if (configured) {
                        var settings = runtime.invoke(rev, "settings", new PluginRequest("read", Map.of(), "alpha"), FIXTURE);
                        check(Integer.valueOf(20).equals(settings.values().get("maxLength")), "Published length");
                    }
                    var input = configured ? Map.of("name", ns.mode().name(), "category", "desk")
                            : Map.of("name", ns.mode().name());
                    if (snapshot.hasJournal()) {
                        var changed = new PluginInvocation() {
                            int reads;
                            public Map<String, ?> read(String id) { throw new AssertionError(); }
                            public Records records(String resource, String action) { return FIXTURE.records(resource, action); }
                            public Command command() { return FIXTURE.command(); }
                            public PublishedConfiguration configuration() {
                                return new PublishedConfiguration() {
                                    public List<Option> dictionary(String code) { return FIXTURE.configuration().dictionary(code); }
                                    public int integer(String key) { return reads++ == 0 ? 20 : 1; }
                                };
                            }
                        };
                        try {
                            runtime.invoke(rev, "create", new PluginRequest("publication-change", input, "alpha"), changed);
                            throw new AssertionError("Changed configuration must invalidate the write");
                        } catch (RuntimeException rejected) {
                            check(changed.reads == 2 && list(runtime, rev, "alpha").isEmpty()
                                    && PluginJournal.inspect(app, snapshot, "probe-installation").committed() == 0,
                                    "Configuration change leaked a committed record");
                        }
                    }
                    var item = runtime.invoke(rev, "create", new PluginRequest("create", input, "alpha"), FIXTURE).values();
                    Object key = item.get("id");
                    check(list(runtime,rev,"alpha").size()==1 && list(runtime,rev,"beta").isEmpty(), "Tenant read");
                    check(!rename(runtime, rev, key, "beta", 1), "Cross-tenant write");
                    check(rename(runtime,rev,key,"alpha",1) && !rename(runtime,rev,key,"alpha",1), "Version check");
                    runtime.release(release);
                    runtime.prepare(release);
                    runtime.activate(rev);
                    check(list(runtime,rev,"alpha").size()==1, "Reload lost data");
                    var remove = Map.of("id",key,"version",2L);
                    check(Boolean.FALSE.equals(runtime.invoke(rev,"remove",new PluginRequest("deny",remove,"beta"),
                            FIXTURE).values().get("changed")), "Cross-tenant delete");
                    check(Boolean.TRUE.equals(runtime.invoke(rev,"remove",new PluginRequest("delete",remove,"alpha"),
                            FIXTURE).values().get("changed")), "Delete failed");
                    check(list(runtime,rev,"alpha").isEmpty(), "Deleted asset still visible");
                    runtime.invoke(rev,"create",new PluginRequest("save",input,"alpha"), FIXTURE);
                    if (snapshot.hasJournal()) {
                        var before = PluginJournal.inspect(app, snapshot, "probe-installation");
                        check(before.committed() == 7 && before.pending() == 7, "Journal count");
                        PluginJournal.deliver(app, snapshot, "probe-installation", event -> {
                            check(event.actor().equals("probe") && event.version().equals(release.version()), "Audit metadata");
                        });
                        check(PluginJournal.inspect(app, snapshot, "probe-installation").pending() == 0, "Delivery failed");
                    }
                    runtime.release(release);
                    check(runtime.installedBundles().isEmpty(),"Bundle leaked");
                }
            }
            var jdbc = new JdbcTemplate(source);
            check("TABLE_PREFIX".equals(jdbc.queryForObject("select name from " + prefix + "asset",String.class)),
                    "Missing prefixed asset");
            check("SCHEMA".equals(jdbc.queryForObject("select name from " + schema + ".asset",String.class)),
                    "Missing schema asset");
        } finally {
            Files.deleteIfExists(candidate);
            Files.deleteIfExists(store);
        }
    }

    private static List<?> list(PluginRuntime runtime, PluginRuntime.Revision rev, String tenant) {
        var result = runtime.invokeHttp(rev,"list",new PluginRequest("list",Map.of(),tenant), FIXTURE);
        if (result instanceof Map<?,?> page) {
            var items = (List<?>) page.get("items");
            check(((Number) page.get("total")).intValue() == items.size(), "Count and page differ");
            return items;
        }
        return (List<?>) result;
    }

    private static boolean rename(PluginRuntime runtime, PluginRuntime.Revision rev, Object id, String tenant, long version) {
        return Boolean.TRUE.equals(runtime.invoke(rev,"rename",new PluginRequest("rename",
                Map.of("id",id,"name","changed","version",version),tenant), FIXTURE).values().get("changed"));
    }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }
}
