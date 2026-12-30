package example.check;

import com.abluepoint.summer.plugin.api.PluginRelease;
import com.abluepoint.summer.plugin.api.PluginRuntime;
import com.abluepoint.summer.plugin.spi.PluginRequest;
import com.abluepoint.summer.plugin.api.PluginInvocation;
import com.abluepoint.summer.plugin.spring.api.PluginJournal;
import com.abluepoint.summer.plugin.spring.api.PluginRows;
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

/** Exercise the upload, Spring MVC invocation and unload paths with the actual example JAR. */
public final class VerifyPlugin {
    // Isolated packaging probe. Host authorization and actual publication versions are covered by MockMvc.
    private record Fixture(String version) implements PluginInvocation {
        @Override public Records records(String table, String action) {
            check("asset".equals(table), "Unregistered logical table");
            return new Records(1, false, true, "probe", Set.of(), "engineering");
        }
        @Override public Command command() {
            return new Command("probe-installation", "probe", version, 1, UUID.randomUUID().toString());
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
    }
    public static void main(String[] args) throws Exception {
        Path jar = Path.of(args[0]);
        Path build = Path.of(args[1]);
        String publisher = args[2], id = args[3], version = args[4], symbolicName = args[5];
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar)));
        var release = new PluginRelease(publisher, id, version,
                new PluginRelease.Artifact(symbolicName, version, hash), List.of(), Map.of());

        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        verify(jar, build, release, source, "check_a_", "check_b");
        System.out.println("PASS  " + id + " " + version + "  TABLE_PREFIX + SCHEMA -> CRUD -> tenant isolation -> unloaded");
        System.out.println("JAR SHA-256     " + hash);
        System.out.println("Release digest  " + release.artifactDigest());
        System.out.println("Upload JAR      " + jar);
    }

    public static void verify(Path jar, Path build, PluginRelease release, DataSource source,
                              String prefix, String schema) throws Exception {
        TomcatURLStreamHandlerFactory.register();
        String id = release.pluginId();
        var caller = new Fixture(release.version());
        Path work = Files.createTempDirectory(build, "verify-");
        try {
            for (var ns : List.of(new PluginDatabase.Namespace(PluginDatabase.Mode.TABLE_PREFIX, prefix, null, true),
                    new PluginDatabase.Namespace(PluginDatabase.Mode.SCHEMA, null, schema, true))) {
                var app = new PluginDatabase(source, source, ns);
                var factory = new SpringPluginFactory(null, Map.of(id, app));
                try (var runtime = PluginRuntime.open(null, work, Duration.ofSeconds(15),
                        TomcatURLStreamHandlerFactory.getInstance()::addUserFactory, factory)) {
                    try (var input = Files.newInputStream(jar); var upload = runtime.inspectUpload(input)) {
                        check(upload.release().equals(release), "The manifest does not match the expected plugin");
                        check(runtime.installedBundles().isEmpty(), "Preview executed the plugin");
                        upload.retain();
                    }
                    var snapshot = runtime.prepare(release);
                    boolean configured = !snapshot.configurationReads().isEmpty();
                    var expected = new java.util.HashSet<>(Set.of("list","create","rename","remove"));
                    if (configured) expected.add("settings");
                    if (!snapshot.details().isEmpty()) {
                        expected.add("detail");
                        expected.addAll(Set.of("uploadAttachment","linkAttachment","listAttachments",
                                "downloadAttachment","deleteAttachment"));
                        check(snapshot.fileGrants().size()==5,"Missing file declarations");
                    }
                    check(snapshot.endpoints().equals(expected), "Unexpected operations");
                    var rev = new PluginRuntime.Revision(id, release.artifactDigest(), 1);
                    runtime.activate(rev);
                    check(runtime.asset(rev,"inventory",PluginRuntime.Asset.MODULE).length > 0, "Missing page");
                    check(list(caller,runtime,rev,"alpha").isEmpty(), "Unexpected existing data");
                    if (configured) {
                        var settings = runtime.invoke(rev, "settings", new PluginRequest("read", Map.of(), "alpha"), caller);
                        check(Integer.valueOf(20).equals(settings.values().get("maxLength")), "Published length");
                    }
                    var input = configured ? Map.of("name", ns.mode().name(), "category", "desk")
                            : Map.of("name", ns.mode().name());
                    if (snapshot.hasJournal()) {
                        var changed = new PluginInvocation() {
                            int reads;
                            public Map<String, ?> read(String id) { throw new AssertionError(); }
                            public Records records(String resource, String action) { return caller.records(resource, action); }
                            public Command command() { return caller.command(); }
                            public PublishedConfiguration configuration() {
                                return new PublishedConfiguration() {
                                    public List<Option> dictionary(String code) { return caller.configuration().dictionary(code); }
                                    public int integer(String key) { return reads++ == 0 ? 20 : 1; }
                                };
                            }
                        };
                        try {
                            runtime.invoke(rev, "create", new PluginRequest("publication-change", input, "alpha"), changed);
                            throw new AssertionError("Changed configuration must invalidate the write");
                        } catch (RuntimeException rejected) {
                            check(changed.reads == 2 && list(caller,runtime, rev, "alpha").isEmpty()
                                    && PluginJournal.inspect(app, snapshot, "probe-installation").committed() == 0,
                                    "Configuration change leaked a committed record");
                        }
                    }
                    var item = runtime.invoke(rev, "create", new PluginRequest("create", input, "alpha"), caller).values();
                    Object key = item.get("id");
                    if (!snapshot.details().isEmpty()) {
                        var rows = PluginRows.open(app,snapshot,"detail","detail");
                        var range = caller.records("asset","read");
                        var visible = rows.stamp("alpha",key.toString(),range);
                        var response = runtime.invoke(rev,"detail",
                                new PluginRequest("detail", Map.of("id",key),"alpha"),
                                current -> rows.projection("alpha",current,range,visible)).values();
                        check(ns.mode().name().equals(response.get("name")), "Detail differs from scoped row");
                        check(!response.containsKey("_summer_instance"), "Host row identity leaked");
                    }
                    check(list(caller,runtime,rev,"alpha").size()==1 && list(caller,runtime,rev,"beta").isEmpty(), "Tenant read");
                    check(!rename(caller,runtime, rev, key, "beta", 1), "Cross-tenant write");
                    check(rename(caller,runtime,rev,key,"alpha",1) && !rename(caller,runtime,rev,key,"alpha",1), "Version check");
                    runtime.release(release);
                    runtime.prepare(release);
                    runtime.activate(rev);
                    check(list(caller,runtime,rev,"alpha").size()==1, "Reload lost data");
                    var remove = Map.of("id",key,"version",2L);
                    check(Boolean.FALSE.equals(runtime.invoke(rev,"remove",new PluginRequest("deny",remove,"beta"),
                            caller).values().get("changed")), "Cross-tenant delete");
                    check(Boolean.TRUE.equals(runtime.invoke(rev,"remove",new PluginRequest("delete",remove,"alpha"),
                            caller).values().get("changed")), "Delete failed");
                    check(list(caller,runtime,rev,"alpha").isEmpty(), "Deleted asset still visible");
                    runtime.invoke(rev,"create",new PluginRequest("save",input,"alpha"), caller);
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
            Files.deleteIfExists(work.resolve("uploads/" + release.main().sha256() + ".jar"));
            Files.deleteIfExists(work.resolve("uploads"));
            Files.deleteIfExists(work);
        }
    }

    private static List<?> list(PluginInvocation caller, PluginRuntime runtime, PluginRuntime.Revision rev, String tenant) {
        var result = runtime.invokeHttp(rev,"list",new PluginRequest("list",Map.of(),tenant), caller);
        if (result instanceof Map<?,?> page) {
            var items = (List<?>) page.get("items");
            check(((Number) page.get("total")).intValue() == items.size(), "Count and page differ");
            return items;
        }
        return (List<?>) result;
    }

    private static boolean rename(PluginInvocation caller, PluginRuntime runtime, PluginRuntime.Revision rev, Object id, String tenant, long version) {
        return Boolean.TRUE.equals(runtime.invoke(rev,"rename",new PluginRequest("rename",
                Map.of("id",id,"name","changed","version",version),tenant), caller).values().get("changed"));
    }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }
}
