package com.abluepoint.summer.sample.testsupport;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Records only the random schemas owned by an explicitly instrumented native test run. */
public final class NativeDatabaseEvidence {
    private static final java.util.Set<String> CLAIMED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.Map<Class<?>, String> LOCAL = new java.util.concurrent.ConcurrentHashMap<>();
    private static final String URL = "jdbc:mysql://127.0.0.1:3306/";
    private NativeDatabaseEvidence() {}

    public static String claim(Class<?> owner, String schema) {
        record(schema, "owner=" + owner.getName() + "\nstate=claimed\n");
        CLAIMED.add(schema);
        return schema;
    }

    /** Called only immediately after this fixture's CREATE DATABASE has succeeded. */
    public static void created(Class<?> owner, String schema) {
        if (!CLAIMED.contains(schema)) throw new IllegalStateException("Native schema must be claimed before creation");
        record(schema, "owner=" + owner.getName() + "\nstate=create-succeeded\n");
    }

    @java.lang.annotation.Target(java.lang.annotation.ElementType.TYPE)
    @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
    @org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
    @org.springframework.test.context.TestExecutionListeners(listeners = ReleaseSchema.class,
            mergeMode = org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
    public @interface LocalMySql {}

    /** A failed CREATE does not authorize dropping an existing schema. */
    public static void createLocal(Class<?> owner, String schema) throws java.sql.SQLException {
        if (!owner.isAnnotationPresent(LocalMySql.class) || !claimed(schema)
                || !schema.matches("summer_[a-z0-9_]+_[0-9a-f]{32}"))
            throw new IllegalArgumentException("Expected a random local fixture schema");
        try (var c = java.sql.DriverManager.getConnection(URL, "root", System.getenv("T19_MYSQL_PASSWORD"));
             var statement = c.createStatement()) {
            statement.executeUpdate("CREATE DATABASE " + schema);
            LOCAL.put(owner, schema);
            created(owner, schema);
        }
    }

    /** TestExecutionListeners unwind in reverse order. Stop schedulers and pools before dropping their database. */
    public static final class ReleaseSchema extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return org.springframework.core.Ordered.HIGHEST_PRECEDENCE; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) throws java.sql.SQLException {
            Class<?> owner = context.getTestClass();
            String schema = LOCAL.get(owner);
            if (schema == null) return;
            try (var c = java.sql.DriverManager.getConnection(URL, "root", System.getenv("T19_MYSQL_PASSWORD"));
                 var statement = c.createStatement()) {
                statement.executeUpdate("DROP DATABASE " + schema);
                try (var rows = statement.executeQuery(
                        "select count(*) from information_schema.schemata where schema_name='" + schema + "'")) {
                    if (!rows.next() || rows.getInt(1) != 0) throw new IllegalStateException("Fixture schema remained");
                }
            }
            LOCAL.remove(owner, schema);
            removed(schema);
        }
    }

    /** Advance a seeded legacy fixture through V240, then use the project's 1.0.1 baseline procedure. */
    public static void baselineLegacyFixture(String schema) throws java.sql.SQLException {
        if (!LOCAL.containsValue(schema) || !schema.matches("summer_[a-z0-9_]+"))
            throw new IllegalStateException("A freshly created test schema is required");
        String url = URL + schema;
        String password = System.getenv("T19_MYSQL_PASSWORD");
        var legacy = org.flywaydb.core.Flyway.configure().dataSource(url, "root", password)
                .locations("classpath:db/fixtures/mysql").target("240").load();
        legacy.migrate();
        legacy.validate();
        if (!"240".equals(legacy.info().current().getVersion().getVersion()))
            throw new IllegalStateException("Incomplete legacy test migration");
        var baseline = org.flywaydb.core.Flyway.configure().dataSource(url, "root", password)
                .locations("classpath:db/migration/mysql").table("fixture_current_history")
                .baselineVersion("1.0.1").load();
        baseline.baseline();
        try (var connection = java.sql.DriverManager.getConnection(url, "root", password);
             var statement = connection.createStatement()) {
            try (var rows = statement.executeQuery("select type,version,success from fixture_current_history")) {
                if (!rows.next() || !"BASELINE".equals(rows.getString(1)) || !"1.0.1".equals(rows.getString(2))
                        || !rows.getBoolean(3) || rows.next())
                    throw new IllegalStateException("Unexpected fixture baseline");
            }
            statement.executeUpdate("rename table flyway_schema_history to fixture_legacy_history, "
                    + "fixture_current_history to flyway_schema_history");
        }
    }

    /** Restricts explicit current test installation to a schema claimed by this test JVM. */
    public static boolean claimed(String schema) {
        return schema != null && CLAIMED.contains(schema);
    }

    /** Called only after the fixture has dropped its schema and asserted that it is absent. */
    public static void removed(String schema) {
        record(schema, "state=removed-and-absence-verified\n");
        CLAIMED.remove(schema);
    }

    private static void record(String schema, String entry) {
        String directory = System.getProperty("summer.verification.nativeEvidenceDirectory");
        if (directory == null) return;
        if (!schema.matches("summer_[a-z0-9_]+")) {
            throw new IllegalArgumentException("Invalid native test schema identifier");
        }
        try {
            Path root = Path.of(directory);
            Files.createDirectories(root);
            Files.writeString(root.resolve(schema + ".txt"), entry,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException failure) {
            throw new UncheckedIOException("Cannot record native test database ownership", failure);
        }
    }
}
