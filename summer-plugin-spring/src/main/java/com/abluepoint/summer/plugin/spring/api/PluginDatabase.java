package com.abluepoint.summer.plugin.spring.api;

import javax.sql.DataSource;
import java.util.*;

/** Host-only binding. A bundle cannot select a database, namespace, credentials or DDL privilege. */
public record PluginDatabase(DataSource source, DataSource migrationSource, Namespace namespace) {
    public enum Mode { TABLE_PREFIX, SCHEMA }

    public record Namespace(Mode mode, String tablePrefix, String schema, boolean initialize) {
        public Namespace {
            Objects.requireNonNull(mode, "Plugin database mode is required");
            if (mode == Mode.TABLE_PREFIX) {
                if (schema != null || tablePrefix == null || !tablePrefix.matches("[a-z][a-z0-9_]{0,30}_")
                        || tablePrefix.startsWith("summer_") || tablePrefix.startsWith("flyway_"))
                    throw new IllegalArgumentException("Invalid or reserved plugin table prefix");
            } else if (tablePrefix != null || schema == null || !schema.matches("[a-z][a-z0-9_]{0,47}")
                    || schema.startsWith("pg_") || Set.of("mysql", "information_schema", "sys",
                        "performance_schema", "public").contains(schema)) {
                throw new IllegalArgumentException("Invalid or reserved plugin schema");
            }
        }
    }

    public PluginDatabase {
        Objects.requireNonNull(source);
        Objects.requireNonNull(namespace);
        if (namespace.initialize()) Objects.requireNonNull(migrationSource, "Plugin schema initializer is required");
    }

    public static void validate(Map<String, PluginDatabase> bindings) {
        var allocated = new ArrayList<Namespace>();
        bindings.forEach((id, db) -> {
            if (!id.matches("[a-z][a-z0-9-]{2,119}")) throw new IllegalArgumentException("Invalid plugin ID");
            Namespace n = db.namespace;
            for (Namespace old : allocated) {
                if (old.mode != n.mode) continue;
                if (n.mode == Mode.SCHEMA ? old.schema.equals(n.schema)
                        : old.tablePrefix.startsWith(n.tablePrefix) || n.tablePrefix.startsWith(old.tablePrefix))
                    throw new IllegalArgumentException("Overlapping plugin database namespaces");
            }
            allocated.add(n);
        });
        // Never allow a schema binding to name the shared database of a prefixed application.
        var schemas = allocated.stream().filter(n -> n.mode == Mode.SCHEMA).map(Namespace::schema).toList();
        if (schemas.isEmpty()) return;
        var checked = Collections.newSetFromMap(new IdentityHashMap<DataSource, Boolean>());
        for (PluginDatabase db : bindings.values()) {
            if (db.namespace.mode != Mode.TABLE_PREFIX || !checked.add(db.source)) continue;
            try (var connection = db.source.getConnection()) {
                String shared = "MySQL".equals(connection.getMetaData().getDatabaseProductName())
                        ? connection.getCatalog() : connection.getSchema();
                if (schemas.stream().anyMatch(s -> s.equalsIgnoreCase(shared)))
                    throw new IllegalArgumentException("Plugin schema overlaps shared prefix database");
            } catch (java.sql.SQLException ex) {
                throw new IllegalStateException("Cannot establish plugin database separation", ex);
            }
        }
    }
}
