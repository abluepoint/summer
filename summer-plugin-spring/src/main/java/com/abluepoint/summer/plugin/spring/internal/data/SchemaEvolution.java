package com.abluepoint.summer.plugin.spring.internal.data;

import com.abluepoint.summer.plugin.api.PluginDataResource;
import com.abluepoint.summer.plugin.api.PluginSnapshot;
import com.abluepoint.summer.plugin.spring.api.PluginDatabase;
import com.abluepoint.summer.plugin.spring.api.PluginSchema.Plan;
import com.abluepoint.summer.plugin.spring.api.PluginSchema.Ownership;
import com.abluepoint.summer.plugin.spring.api.PluginSchema.Step;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;

/** Re-derive every step from inspected types and actual columns. DDL may commit independently on MySQL. */
public final class SchemaEvolution {
    private SchemaEvolution() {}

    public static Plan inspect(PluginDatabase db, PluginSnapshot current, PluginSnapshot target, Ownership owners) {
        try (var connection = db.source().getConnection()) {
            var result = plan(connection, db, current, target, owners);
            if (result.executable() && !result.steps().isEmpty() && db.migrationSource() != db.source()) {
                try (var migration = db.migrationSource().getConnection()) {
                    if (!sameDatabase(connection, migration))
                        return new Plan(result.tables(), result.steps(), "MIGRATION_TARGET_MISMATCH");
                }
            }
            return result;
        } catch (SQLException failure) {
            throw new IllegalStateException("Cannot inspect plugin storage", failure);
        }
    }

    static boolean sameDatabase(Connection runtime, Connection migration) throws SQLException {
        var primary = runtime.getMetaData();
        var other = migration.getMetaData();
        if (!primary.getDatabaseProductName().equals(other.getDatabaseProductName())
                || primary.getURL() == null || other.getURL() == null) return false;
        // Strip connection options only. Never log or return a JDBC URL or credentials.
        return primary.getURL().split("[?;]", 2)[0].equals(other.getURL().split("[?;]", 2)[0]);
    }

    private static Plan plan(Connection c, PluginDatabase db, PluginSnapshot current, PluginSnapshot target, Ownership owners)
            throws SQLException {
        var tables = new PluginTables(c, db.namespace(), target);
        var locations = tables.resources.keySet().stream().map(tables::physical).sorted().toList();
        var changes = new ArrayList<Step>();
        var proofs = new TreeMap<String, String>();
        var installed = new PluginTables(c, db.namespace(), current);
        if (!target.pluginId().equals(current.pluginId()) || !current.domain().equals(target.domain())
                || !installed.resources.keySet().equals(tables.resources.keySet()) || tables.resources.isEmpty())
            return new Plan(locations, List.of(), "RESOURCE_SET_CHANGED");
        try {
            tables.verifyOwner(c, current);
        } catch (SQLException invalid) {
            return new Plan(locations, List.of(), "OWNER_UNVERIFIED");
        }
        if (target.hasJournal()) {
            if (!tables.exists(c, PluginTables.JOURNAL)) {
                changes.add(new Step("CREATE_JOURNAL", tables.physical(PluginTables.JOURNAL), "", "TABLE", 0));
            } else {
                try { tables.verifyJournal(c); }
                catch (SQLException invalid) { return new Plan(locations, changes, "INCOMPATIBLE_JOURNAL"); }
            }
        }
        for (String table : new TreeSet<>(tables.resources.keySet())) {
            var resource = tables.resources.get(table);
            var prior = installed.resources.get(table);
            Map<String, PluginDataResource.Column> fields = new HashMap<>();
            resource.columns().forEach(field -> fields.put(field.name(), field));
            if (prior.scope() != null && !prior.scope().equals(resource.scope()))
                return new Plan(locations, changes, "OWNERSHIP_MAPPING_CHANGED");
            if (!prior.primaryKey().equals(resource.primaryKey()))
                return new Plan(locations, changes, "PRIMARY_KEY_CHANGED");
            for (var old : prior.columns()) {
                var column = fields.remove(old.name());
                if (column == null || !old.type().equals(column.type()) || old.nullable() != column.nullable())
                    return new Plan(locations, changes, "EXISTING_COLUMN_CHANGED");
            }
            if (resource.scope() != null && prior.scope() == null &&
                    !(fields.containsKey(resource.scope().owner()) && fields.containsKey(resource.scope().department())))
                return new Plan(locations, changes, "OWNERSHIP_MAPPING_CHANGED");
            Set<String> existing;
            try {
                installed.verify(c, prior);
                existing = tables.existingColumns(c, resource);
            } catch (SQLException incompatible) {
                return new Plan(locations, changes, "INCOMPATIBLE_TABLE");
            }
            for (var added : resource.columns()) {
                if (!fields.containsKey(added.name())) continue;
                if (!target.versionedData() || !added.nullable())
                    return new Plan(locations, changes, "NOT_ADDITIVE");
                boolean missing = !existing.contains(added.name());
                String physical = tables.physical(table);
                if (missing) changes.add(new Step("ADD_COLUMN", physical, added.name(), added.type(), 0));
                if (added.backfill() != null) {
                    String where = missing ? "" : " WHERE " + tables.column(added.name()) + " IS NULL";
                    try (var statement = c.createStatement();
                         var rs = statement.executeQuery("SELECT COUNT(*) FROM " + tables.table(table) + where)) {
                        if (!rs.next()) throw new SQLException("Missing row count");
                        long count = rs.getLong(1);
                        if (count > 0) changes.add(new Step("BACKFILL", physical, added.name(), added.type(), count));
                    }
                }
            }
            if (resource.scope() != null) {
                var mapping = OwnershipBackfill.check(c, tables, target.pluginId(), resource, existing, owners, null);
                if (mapping.count() != 0) {
                    changes.add(new Step("ASSIGN_OWNERSHIP", tables.physical(table),
                            resource.scope().owner() + "," + resource.scope().department(), "IDENTITY", mapping.count()));
                    if (mapping.proof() == null) return new Plan(locations, changes, "OWNERSHIP_REQUIRED");
                    proofs.put(table, mapping.proof());
                }
            }
        }
        return new Plan(locations, changes, !changes.isEmpty() && !db.namespace().initialize() ? "VERIFY_ONLY" : null, proofs);
    }

    public static void apply(PluginDatabase db, PluginSnapshot current, PluginSnapshot target, Plan expected, Ownership owners) {
        if (!expected.executable() || !expected.equals(inspect(db, current, target, owners)))
            throw new IllegalStateException("Plugin schema plan is blocked or stale");
        if (expected.steps().isEmpty()) return;
        if (!db.namespace().initialize()) throw new IllegalStateException("Schema changes disabled");
        try (var c = db.migrationSource().getConnection()) {
            if (db.migrationSource() != db.source()) {
                try (var runtime = db.source().getConnection()) {
                    if (!sameDatabase(runtime, c)) throw new IllegalStateException("Migration target changed");
                }
            }
            if (!c.getAutoCommit() || !expected.equals(plan(c, db, current, target, owners)))
                throw new IllegalStateException("Migration connection does not match inspected storage");
            var tables = new PluginTables(c, db.namespace(), target);
            for (Step step : expected.steps()) {
                if ("CREATE_JOURNAL".equals(step.kind())) {
                    try (var ddl = c.createStatement()) { tables.createJournal(ddl); }
                    continue;
                }
                var resource = tables.resources.values().stream()
                        .filter(r -> tables.physical(r.id()).equals(step.table())).findFirst().orElseThrow();
                if ("ASSIGN_OWNERSHIP".equals(step.kind())) {
                    OwnershipBackfill.apply(c, tables, target.pluginId(), resource, owners,
                            new OwnershipBackfill.Result(step.rows(), expected.ownershipProofs().get(resource.id())));
                    continue;
                }
                var field = resource.columns().stream().filter(f -> f.name().equals(step.column())).findFirst().orElseThrow();
                String table = tables.table(resource.id());
                String column = tables.column(field.name());
                switch (step.kind()) {
                    case "ADD_COLUMN" -> {
                        try (var ddl = c.createStatement()) {
                            ddl.execute("ALTER TABLE " + table + " ADD COLUMN " + tables.definition(resource, field) + " NULL");
                        }
                    }
                    case "BACKFILL" -> {
                        c.setAutoCommit(false);
                        try (var write = c.prepareStatement("UPDATE " + table + " SET " + column + "=? WHERE "
                                + column + " IS NULL")) {
                            write.setString(1, field.backfill());
                            if (write.executeLargeUpdate() != step.rows())
                                throw new SQLException("Backfill count changed");
                            c.commit();
                        } catch (SQLException | RuntimeException failure) {
                            c.rollback();
                            throw failure;
                        }
                        c.setAutoCommit(true);
                    }
                    default -> throw new IllegalStateException("Unsupported plugin migration step");
                }
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Schema incomplete. Inspect again before retrying.", failure);
        }
        var after = inspect(db, current, target, owners);
        if (!after.executable() || !after.steps().isEmpty())
            throw new IllegalStateException("Plugin storage did not converge");
    }
}
