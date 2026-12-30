package com.abluepoint.summer.verification;

import com.abluepoint.summer.plugin.api.PluginInvocation;
import com.abluepoint.summer.plugin.api.PluginSnapshot;
import com.abluepoint.summer.plugin.spi.PluginRequest;
import com.abluepoint.summer.plugin.spi.PluginAccess;
import com.abluepoint.summer.plugin.spi.PublishedConfiguration;
import com.abluepoint.summer.plugin.spring.api.PluginDatabase;
import com.abluepoint.summer.plugin.spring.api.PluginJournal;
import com.abluepoint.summer.plugin.spring.api.PluginSchema;
import com.abluepoint.summer.plugin.spring.internal.data.PluginDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.jar.JarInputStream;

/** Local-only data-layer probe. Read fixture declarations without loading bundles or starting a server. */
public final class PluginMySqlCheck {
    private static final String URL = "jdbc:mysql://127.0.0.1:3306/";
    private static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";

    private PluginMySqlCheck() {}

    // This probe only exercises physical storage. Managed configuration access is tested at the HTTP boundary.
    private static final PluginAccess TEST_CALLER = new PluginAccess() {
        @Override public Map<String, ?> read(String id) { throw new AssertionError("Undeclared data access"); }
        @Override public PublishedConfiguration configuration() {
            return new PublishedConfiguration() {
                @Override public List<Option> dictionary(String code) {
                    check("asset-category".equals(code), "Unexpected dictionary");
                    return List.of(new Option("desk","Desk",1));
                }
                @Override public int integer(String key) {
                    check("asset.name.max-length".equals(key), "Unexpected parameter");
                    return 12;
                }
            };
        }
    };

    public static void main(String[] args) throws Exception {
        String user = System.getenv("SUMMER_PLUGIN_MYSQL_USER");
        String password = new String(System.in.readAllBytes(), StandardCharsets.UTF_8).stripTrailing();
        if (user == null || user.isBlank() || password.isBlank())
            throw new IllegalArgumentException("Set the local probe user and supply its password on stdin");
        var initial = declaration("plugin-data");
        var scoped = declaration("plugin-data-scoped");
        var root = new JdbcTemplate(new DriverManagerDataSource(URL + "mysql" + OPTIONS, user, password));
        String key = "ledger_test_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        for (String name : List.of(key, key + "_isolated")) {
            check(root.queryForObject("select count(*) from information_schema.schemata where schema_name=?",
                    Integer.class, name) == 0, "Namespace already exists");
        }
        var created = new ArrayList<String>();
        try {
            for (String name : List.of(key, key + "_isolated")) {
                root.execute("CREATE DATABASE " + name);
                created.add(name);
            }
            var source = new DriverManagerDataSource(URL + key + OPTIONS, user, password);
            var jdbc = new JdbcTemplate(source);
            verify(new PluginDatabase(source, source, new PluginDatabase.Namespace(
                    PluginDatabase.Mode.TABLE_PREFIX, "test_", null, true)), initial, scoped, jdbc, key + ".test_");
            verify(new PluginDatabase(source, source, new PluginDatabase.Namespace(
                    PluginDatabase.Mode.SCHEMA, null, key + "_isolated", true)), initial, scoped, jdbc, key + "_isolated.");
        } finally {
            for (String name : created) {
                String prefix = name.equals(key) ? "test_" : "";
                var objects = root.queryForList("select table_name from information_schema.tables where table_schema=?",
                        String.class, name);
                String marker = prefix + "_summer_owner";
                check(Set.of(marker, prefix + "_summer_write", prefix + "asset").containsAll(objects), "Unexpected object");
                if (!objects.isEmpty()) {
                    check(objects.contains(marker) && "plugin-data".equals(root.queryForObject(
                            "select plugin_id from " + name + "." + marker + " where slot=1 and domain_kind='TENANT'",
                            String.class)), "Test owner mismatch");
                }
                for (String catalog : List.of("routines","events","triggers")) {
                    String column = catalog.substring(0, catalog.length() - 1) + "_schema";
                    check(root.queryForObject("select count(*) from information_schema." + catalog + " where "
                            + column + "=?", Integer.class, name) == 0, "Unexpected stored program");
                }
                root.execute("DROP DATABASE " + name);
                check(root.queryForObject("select count(*) from information_schema.schemata where schema_name=?",
                        Integer.class, name) == 0, "Test storage not removed");
            }
            System.out.println("Removed owned test namespaces: " + created.size());
        }
    }

    private static PluginSnapshot declaration(String fixture) throws IOException {
        try (var stream = PluginMySqlCheck.class.getResourceAsStream("/fixtures/" + fixture + ".jar");
             var jar = new JarInputStream(Objects.requireNonNull(stream))) {
            for (var entry = jar.getNextJarEntry(); entry != null; entry = jar.getNextJarEntry()) {
                if (!"META-INF/summer-plugin.json".equals(entry.getName())) continue;
                return new PluginSnapshot("plugin-data","Asset Ledger","TENANT",
                        new String(jar.readAllBytes(), StandardCharsets.UTF_8),Set.of(),Map.of(),Map.of());
            }
        }
        throw new IOException("Missing declaration");
    }

    private static void verify(PluginDatabase db, PluginSnapshot before, PluginSnapshot after,
                               JdbcTemplate physical, String location) {
        new PluginDataSource(db,before);
        String table = location + "asset";
        physical.update("insert into " + table + " (tenant_id,id,name,version) values "
                + "('alpha','old','first',1),('beta','old','second',1),('alpha','case','third',1)");
        check("OWNERSHIP_REQUIRED".equals(PluginSchema.inspect(db,before,after).problem()), "Owner bypass");
        PluginSchema.Ownership ownership = row -> new PluginSchema.Assignment(
                row.tenant().equals("beta") ? "someone" : row.id().equals("case") ? "Jo" : "jo", "engineering");
        var plan = PluginSchema.inspect(db,before,after,ownership);
        check(plan.executable() && !plan.steps().isEmpty(), "No preflight");
        PluginSchema.apply(db,before,after,plan,ownership);
        check(PluginSchema.inspect(db,before,after,ownership).steps().isEmpty(), "Unfinished migration");
        var ds = new PluginDataSource(db, after);
        var sql = new JdbcTemplate(ds);
        PluginInvocation.RecordPolicy policy = (resource, action) ->
                new PluginInvocation.Records(1,false,true,"jo",Set.of(),"engineering");
        var request = new PluginRequest("mysql-check", Map.of("name","asset"),"alpha");
        var command = new PluginInvocation.Command("check","jo","2.0.0",1,"retry");
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        for (int i = 0; i < 2; i++) {
            Object result = ds.invoke("create","POST",request,TEST_CALLER,policy,() -> command,() -> {
                calls.incrementAndGet();
                sql.update("insert into asset(id,name,category,version) values(?,?,?,1)","new","asset","desk");
                return Map.of("id","new");
            });
            check(Map.of("id","new").equals(result), "Receipt mismatch");
        }
        check(calls.get() == 1, "Duplicate write");
        try {
            ds.invoke("create","POST",request,TEST_CALLER,policy,() ->
                    new PluginInvocation.Command("check","jo","2.0.0",1,"rollback"),() -> {
                sql.update("insert into asset(id,name,version) values(?,?,1)","rollback","invalid");
                throw new IllegalArgumentException("rollback test");
            });
            throw new AssertionError("Expected rollback");
        } catch (IllegalArgumentException expected) {
            check("rollback test".equals(expected.getMessage()), "Unexpected write failure");
        }
        var ids = ds.during("list","alpha",() -> {},policy,() ->
                sql.queryForList("select id from asset where id=? or id<>? order by name limit ? offset ?",
                        String.class,"new","none",2,0));
        check(ids.equals(List.of("new","old")), "Case, tenant, scope or pagination mismatch");
        check(physical.queryForObject("select count(*) from " + table, Integer.class) == 4, "Unexpected rows");
        check(PluginJournal.inspect(db,after,"check").equals(new PluginJournal.Summary(1,1)), "Journal mismatch");
        PluginJournal.deliver(db,after,"check", event -> check("jo".equals(event.actor())
                && event.version().equals("2.0.0") && event.tenant().equals("alpha"), "Wrong audit identity"));
        check(PluginJournal.inspect(db,after,"check").pending() == 0, "Delivery missing");
        new PluginDataSource(db,before);
        check("unclassified".equals(physical.queryForObject("select category from " + table
                + " where tenant_id='alpha' and id='old'",String.class)), "Rollback dropped a column");
        System.out.println("PASS " + db.namespace().mode() + " migration, isolation, permissions, replay, rollback and delivery");
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
