package com.abluepoint.summer.plugin.spring.internal.data;

import com.abluepoint.summer.plugin.api.PluginDataResource;
import com.abluepoint.summer.plugin.api.PluginSnapshot;
import com.abluepoint.summer.plugin.spring.api.PluginDatabase;

import java.sql.*;
import java.util.*;
import java.util.stream.Collectors;

/** The host owns physical names. Every emitted query is qualified, including in prefix mode. */
final class PluginTables {
    private final boolean mysql;
    private final boolean upper;
    private final String schema;
    private final String prefix;
    static final String INSTANCE = "_summer_instance";
    static final String CHANGE = "_summer_change";
    // Populated during preparation only. A previous controller build must maintain newer physical stamps too.
    final Set<String> tracked;
    final boolean tenant;
    final Map<String, PluginDataResource> resources;

    PluginTables(Connection connection, PluginDatabase.Namespace mapping, PluginSnapshot descriptor)
            throws SQLException {
        String product = connection.getMetaData().getDatabaseProductName();
        mysql = product.equals("MySQL");
        if (!mysql && !product.equals("H2") && !product.equals("PostgreSQL"))
            throw new SQLException("Unsupported plugin database");
        upper = connection.getMetaData().storesUpperCaseIdentifiers();
        String database = mysql ? connection.getCatalog() : connection.getSchema();
        schema = mapping.schema() != null ? fold(mapping.schema()) : database;
        if (schema == null || !schema.matches("[a-zA-Z0-9_-]{1,64}"))
            throw new SQLException("Expected a named plugin database");
        prefix = mapping.tablePrefix() == null ? "" : mapping.tablePrefix();
        tenant = "TENANT".equals(descriptor.domain());
        tracked = new HashSet<>(descriptor.trackedResources());
        resources = descriptor.dataResources().stream().collect(
                Collectors.toUnmodifiableMap(PluginDataResource::id, r -> r));
        for (String name : resources.keySet())
            if ((prefix + name).length() > 63) throw new SQLException("Plugin table name too long");
    }

    static PluginTables prepare(PluginDatabase db, PluginSnapshot descriptor) {
        try {
            PluginTables tables;
            try (var connection = db.source().getConnection()) {
                tables = new PluginTables(connection, db.namespace(), descriptor);
            }
            if (db.namespace().initialize()) {
                try (var connection = db.migrationSource().getConnection()) {
                    if (db.source() != db.migrationSource()) {
                        try (var runtime = db.source().getConnection()) {
                            if (!SchemaEvolution.sameDatabase(runtime, connection))
                                throw new SQLException("Plugin migration datasource target mismatch");
                        }
                    }
                    tables.initialize(connection, descriptor);
                }
            }
            try (var connection = db.source().getConnection()) {
                if (descriptor.hasJournal() || tables.exists(connection, OWNER)) tables.verifyOwner(connection, descriptor);
                if (descriptor.hasJournal()) tables.verifyJournal(connection);
                for (var resource : tables.resources.values()) {
                    tables.verify(connection, resource);
                    if (resource.scope() != null) tables.verifyOwnership(connection, resource);
                }
            }
            return tables;
        } catch (SQLException e) {
            throw new IllegalStateException("Plugin data resource unavailable or incompatible", e);
        }
    }

    private static final String OWNER = "_summer_owner";
    static final String JOURNAL = "_summer_write";
    private String fold(String name) { return upper ? name.toUpperCase(Locale.ROOT) : name; }
    private String quote(String name) { return mysql ? "`" + name + "`" : "\"" + name + "\""; }
    String column(String name) { return quote(fold(name)); }
    String table(String name) { return quote(schema) + "." + column(prefix + name); }
    String physical(String name) { return schema + "." + fold(prefix + name); }

    private void initialize(Connection c, PluginSnapshot descriptor) throws SQLException {
        if (!c.getAutoCommit()) throw new SQLException("Plugin initialization requires an independent connection");
        if (mysql != "MySQL".equals(c.getMetaData().getDatabaseProductName())
                || upper != c.getMetaData().storesUpperCaseIdentifiers())
            throw new SQLException("Plugin migration database dialect mismatch");
        try (Statement ddl = c.createStatement()) {
            if (prefix.isEmpty()) ddl.execute("CREATE SCHEMA IF NOT EXISTS " + quote(schema));
            if (!exists(c, OWNER)) {
                if (descriptor.hasJournal() && exists(c, JOURNAL)) throw new SQLException("Unowned plugin journal");
                for (var resource : resources.values())
                    if (exists(c, resource.id())) throw new SQLException("Cannot claim existing plugin tables");
                ddl.execute("CREATE TABLE " + table(OWNER) + " (slot INTEGER PRIMARY KEY, "
                        + "plugin_id VARCHAR(120) NOT NULL, domain_kind VARCHAR(16) NOT NULL)");
                try (var insert = c.prepareStatement("INSERT INTO " + table(OWNER)
                        + " (slot,plugin_id,domain_kind) VALUES (1,?,?)")) {
                    insert.setString(1, descriptor.pluginId());
                    insert.setString(2, descriptor.domain());
                    insert.executeUpdate();
                }
            }
            verifyOwner(c, descriptor);
            if (descriptor.hasJournal() && !exists(c, JOURNAL)) createJournal(ddl);
            for (var resource : resources.values()) {
                if (exists(c, resource.id())) {
                    verify(c, resource);
                    continue;
                }
                var columns = new ArrayList<String>();
                if (tenant) columns.add(column("tenant_id") + " VARCHAR(80)"
                        + (mysql ? " CHARACTER SET ascii COLLATE ascii_bin" : "") + " NOT NULL");
                for (var field : resource.columns())
                    columns.add(definition(resource, field) + (field.nullable() ? "" : " NOT NULL"));
                if (tracked.contains(resource.id())) {
                    columns.add(column(INSTANCE) + " VARCHAR(36) NOT NULL");
                    columns.add(column(CHANGE) + " BIGINT NOT NULL");
                }
                columns.add("PRIMARY KEY (" + (tenant ? column("tenant_id") + "," : "")
                        + column(resource.primaryKey()) + ")");
                ddl.execute("CREATE TABLE " + table(resource.id()) + " (" + String.join(",", columns) + ")"
                        + (mysql ? " ENGINE=InnoDB" : ""));
            }
        }
    }

    void createJournal(Statement ddl) throws SQLException {
        ddl.execute("CREATE TABLE " + table(JOURNAL) + """
                (receipt_id VARCHAR(64) PRIMARY KEY, fingerprint VARCHAR(64) NOT NULL, scope_proof VARCHAR(64) NOT NULL,
                 event_id VARCHAR(36) NOT NULL UNIQUE, plugin_id VARCHAR(120) NOT NULL, install_id VARCHAR(64) NOT NULL,
                 plugin_version VARCHAR(40) NOT NULL, plugin_revision BIGINT NOT NULL, tenant_id VARCHAR(80) NOT NULL,
                 actor VARCHAR(128) NOT NULL, operation_id VARCHAR(80) NOT NULL, request_id VARCHAR(128) NOT NULL,
                 occurred_at BIGINT NOT NULL, outcome VARCHAR(16) NOT NULL, response_json TEXT, delivered INTEGER NOT NULL)
                """ + (mysql ? " ENGINE=InnoDB" : ""));
    }

    void verifyJournal(Connection c) throws SQLException {
        if (!exists(c, JOURNAL)) throw new SQLException("Missing plugin write journal");
        try (var keys = c.getMetaData().getPrimaryKeys(mysql ? schema : c.getCatalog(), mysql ? null : schema,
                fold(prefix + JOURNAL))) {
            if (!keys.next() || !"receipt_id".equalsIgnoreCase(keys.getString("COLUMN_NAME")) || keys.next())
                throw new SQLException("Invalid journal primary key");
        }
        try (var query = c.createStatement(); var meta = query.executeQuery("SELECT receipt_id,fingerprint,scope_proof,"
                + "event_id,plugin_id,install_id,plugin_version,plugin_revision,tenant_id,actor,operation_id,request_id,"
                + "occurred_at,outcome,response_json,delivered FROM " + table(JOURNAL) + " WHERE 1=0")) {
            if (meta.getMetaData().getColumnCount() != 16) throw new SQLException("Invalid journal columns");
        }
    }

    String definition(PluginDataResource resource, PluginDataResource.Column field) {
        boolean identity = resource.scope() != null && resource.scope().controls(field.name());
        return column(field.name()) + " " + field.type()
                + (mysql && identity ? " CHARACTER SET utf8mb4 COLLATE utf8mb4_bin" : "");
    }

    void verifyOwnership(Connection c, PluginDataResource resource) throws SQLException {
        String owner = column(resource.scope().owner());
        String dept = column(resource.scope().department());
        try (var check = c.createStatement(); var rows = check.executeQuery("SELECT 1 FROM " + table(resource.id())
                + " WHERE " + owner + " IS NULL OR TRIM(" + owner + ")='' OR " + dept
                + " IS NULL OR TRIM(" + dept + ")='' LIMIT 1")) {
            if (rows.next()) throw new SQLException("Record ownership must be completed before activation");
        }
        if (mysql) for (String name : List.of(resource.scope().owner(), resource.scope().department())) {
            try (var check = c.prepareStatement("SELECT COLLATION_NAME FROM information_schema.columns "
                    + "WHERE TABLE_SCHEMA=? AND TABLE_NAME=? AND COLUMN_NAME=?")) {
                check.setString(1, schema);
                check.setString(2, fold(prefix + resource.id()));
                check.setString(3, name);
                try (var row = check.executeQuery()) {
                    if (!row.next() || !row.getString(1).endsWith("_bin"))
                        throw new SQLException("Record identity needs a binary collation");
                }
            }
        }
    }

    void verifyOwner(Connection c, PluginSnapshot descriptor) throws SQLException {
        try (var stmt = c.createStatement();
             var rows = stmt.executeQuery("SELECT plugin_id,domain_kind FROM " + table(OWNER) + " WHERE slot=1")) {
            if (!rows.next() || !descriptor.pluginId().equals(rows.getString(1))
                    || !descriptor.domain().equals(rows.getString(2)))
                throw new SQLException("Plugin namespace belongs to another application or domain");
        }
    }

    boolean exists(Connection c, String name) throws SQLException {
        String physical = fold(prefix + name);
        try (var rows = c.getMetaData().getTables(mysql ? schema : c.getCatalog(), mysql ? null : schema, physical, null)) {
            while (rows.next()) {
                if (!physical.equals(rows.getString("TABLE_NAME"))
                        || !schema.equals(rows.getString(mysql ? "TABLE_CAT" : "TABLE_SCHEM"))) continue;
                if (!Set.of("TABLE","BASE TABLE").contains(rows.getString("TABLE_TYPE")))
                    throw new SQLException("Expected a physical table");
                return true;
            }
        }
        return false;
    }

    void verify(Connection c, PluginDataResource r) throws SQLException {
        if (!exists(c, r.id())) throw new SQLException("Plugin table missing");
        String physical = fold(prefix + r.id());
        var key = new TreeMap<Integer, String>();
        try (var rs = c.getMetaData().getPrimaryKeys(mysql ? schema : c.getCatalog(), mysql ? null : schema, physical)) {
            while (rs.next()) key.put(rs.getInt("KEY_SEQ"), rs.getString("COLUMN_NAME"));
        }
        List<String> expected = tenant ? List.of(fold("tenant_id"), fold(r.primaryKey())) : List.of(fold(r.primaryKey()));
        if (!List.copyOf(key.values()).equals(expected)) throw new SQLException("Plugin primary key mismatch");
        try (var stmt = c.createStatement(); var rs = stmt.executeQuery("SELECT * FROM " + table(r.id()) + " WHERE 1=0")) {
            var metadata = rs.getMetaData();
            var fields = new HashMap<String,Integer>();
            for (int i=1; i<=metadata.getColumnCount(); i++) fields.put(metadata.getColumnName(i), i);
            if (tracked.contains(r.id()) || fields.containsKey(fold(INSTANCE)) || fields.containsKey(fold(CHANGE))) {
                verifyColumn(metadata, fields.get(fold(INSTANCE)), "VARCHAR(36)", false);
                verifyColumn(metadata, fields.get(fold(CHANGE)), "BIGINT", false);
                tracked.add(r.id());
            }
            if (tenant) verifyColumn(metadata, fields.get(fold("tenant_id")), "VARCHAR(80)", false);
            for (var field : r.columns())
                verifyColumn(metadata, fields.get(fold(field.name())), field.type(), field.nullable());
        }
        if (tenant && mysql) {
            try (var check = c.prepareStatement("SELECT COLLATION_NAME FROM information_schema.columns "
                    + "WHERE TABLE_SCHEMA=? AND TABLE_NAME=? AND COLUMN_NAME='tenant_id'")) {
                check.setString(1, schema);
                check.setString(2, physical);
                try (var rs = check.executeQuery()) {
                    if (!rs.next() || !rs.getString(1).endsWith("_bin"))
                        throw new SQLException("Tenant identity needs a binary collation");
                }
            }
        }
    }

    Set<String> existingColumns(Connection c, PluginDataResource resource) throws SQLException {
        var result = new HashSet<String>();
        try (var statement = c.createStatement();
             var rows = statement.executeQuery("SELECT * FROM " + table(resource.id()) + " WHERE 1=0")) {
            var metadata = rows.getMetaData();
            for (var field : resource.columns()) {
                for (int i = 1; i <= metadata.getColumnCount(); i++) {
                    if (!fold(field.name()).equals(metadata.getColumnName(i))) continue;
                    verifyColumn(metadata, i, field.type(), field.nullable());
                    result.add(field.name());
                }
            }
        }
        return result;
    }

    private static void verifyColumn(ResultSetMetaData meta, Integer position, String type, boolean nullable)
            throws SQLException {
        if (position == null) throw new SQLException("Missing plugin column");
        int kind = meta.getColumnType(position);
        boolean matches = switch (type.split("\\(")[0]) {
            case "VARCHAR" -> kind == Types.VARCHAR && meta.getPrecision(position) >=
                    Integer.parseInt(type.substring(8, type.length()-1));
            case "BIGINT" -> kind == Types.BIGINT;
            case "INTEGER" -> kind == Types.INTEGER;
            case "BOOLEAN" -> kind == Types.BOOLEAN || kind == Types.BIT || kind == Types.TINYINT;
            case "DATE" -> kind == Types.DATE;
            case "TIMESTAMP" -> kind == Types.TIMESTAMP;
            case "TEXT" -> kind == Types.VARCHAR || kind == Types.LONGVARCHAR || kind == Types.CLOB;
            case "DECIMAL" -> (kind == Types.DECIMAL || kind == Types.NUMERIC) &&
                    type.equals("DECIMAL(" + meta.getPrecision(position) + "," + meta.getScale(position) + ")");
            default -> false;
        };
        if (!matches || nullable != (meta.isNullable(position) == ResultSetMetaData.columnNullable))
            throw new SQLException("Plugin column type or nullability mismatch");
    }
}
