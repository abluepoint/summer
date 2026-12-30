package com.abluepoint.summer.plugin.api;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.*;

/** Logical, immutable table contract. Physical database names and credentials belong to the host. */
public record PluginDataResource(String id, List<Column> columns, String primaryKey,
                                 Set<String> read, Set<String> write, Scope scope) {
    public static final String KEY = "summer.data.resource@1";
    public static final String V2 = "summer.data.resource@2";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public PluginDataResource(String id, List<Column> columns, String primaryKey,
                              Set<String> read, Set<String> write) {
        this(id, columns, primaryKey, read, write, null);
    }

    public record Scope(String owner, String department) {
        public Scope {
            identifier(owner);
            identifier(department);
            require(!owner.equals(department));
        }
        public boolean controls(String name) { return owner.equals(name) || department.equals(name); }
    }

    public record Column(String name, String type, boolean nullable, String backfill) {
        public Column(String name, String type, boolean nullable) { this(name, type, nullable, null); }
        public Column {
            identifier(name);
            require(type != null && type.matches("BIGINT|INTEGER|BOOLEAN|DATE|TIMESTAMP|TEXT|VARCHAR\\([1-9][0-9]{0,2}\\)|DECIMAL\\([1-9][0-9]?,[0-9]\\)"));
            if (type.startsWith("DECIMAL")) {
                int precision = Integer.parseInt(type.substring(8, type.indexOf(',')));
                int scale = Integer.parseInt(type.substring(type.indexOf(',') + 1, type.length() - 1));
                require(precision <= 38 && scale <= precision);
            }
            if (backfill != null) {
                require(nullable && type.startsWith("VARCHAR(") && !backfill.isBlank()
                        && backfill.chars().noneMatch(Character::isISOControl)
                        && backfill.length() <= Integer.parseInt(type.substring(8, type.length() - 1)));
            }
        }
    }

    public PluginDataResource {
        identifier(id);
        columns = List.copyOf(columns);
        read = Set.copyOf(read);
        write = Set.copyOf(write);
        require(!columns.isEmpty() && columns.size() <= 64 && (!read.isEmpty() || !write.isEmpty()));
        var seen = new HashSet<String>();
        for (var col : columns) require(seen.add(col.name()));
        require(columns.stream().anyMatch(c -> c.name().equals(primaryKey) && !c.nullable()
                && !c.type().equals("TEXT")));
        if (scope != null) {
            require(!scope.controls(primaryKey));
            require(columns.stream().anyMatch(c -> c.name().equals(scope.owner()) &&
                    c.type().equals("VARCHAR(128)") && c.backfill() == null));
            require(columns.stream().anyMatch(c -> c.name().equals(scope.department()) &&
                    c.type().equals("VARCHAR(64)") && c.backfill() == null));
        }
    }

    static boolean versioned(String declaration) {
        return declaration.contains(V2) && JSON.readTree(declaration).path("extensions").has(V2);
    }

    public static List<PluginDataResource> parse(String declaration) {
        var doc = JSON.readTree(declaration);
        var extensions = doc.path("extensions");
        boolean v2 = extensions.has(V2);
        if (!extensions.has(KEY) && !v2) return List.of();
        require(!v2 || !extensions.has(KEY));
        var list = extensions.path(v2 ? V2 : KEY);
        require("spring-mvc".equals(doc.path("backend").asString("")) && list.isArray()
                && !list.isEmpty() && list.size() <= 64);
        var methods = new HashMap<String, String>();
        for (var op : extensions.path("summer.http.endpoint@1"))
            methods.put(op.path("id").asString(""), op.path("method").asString(""));
        var result = new TreeMap<String, PluginDataResource>();
        for (var entry : list) {
            require(entry.isObject() && Set.of("id","columns","primaryKey","read","write","scope").containsAll(entry.propertyNames()));
            Scope scope = null;
            if (entry.has("scope")) {
                var mapping = entry.path("scope");
                require(v2 && "TENANT".equals(doc.path("domain").asString("")) && mapping.isObject()
                        && Set.of("owner", "department").equals(mapping.propertyNames()));
                scope = new Scope(text(mapping, "owner"), text(mapping, "department"));
            }
            var columns = new ArrayList<Column>();
            require(entry.path("columns").isArray());
            for (var col : entry.path("columns")) {
                require(col.isObject() && Set.of("name","type","nullable","backfill").containsAll(col.propertyNames())
                        && (!col.has("backfill") || v2 && col.get("backfill").isString())
                        && (!col.has("nullable") || col.get("nullable").isBoolean()));
                columns.add(new Column(text(col,"name"), text(col,"type"), col.path("nullable").asBoolean(false),
                        col.has("backfill") ? col.get("backfill").asString() : null));
            }
            var resource = new PluginDataResource(text(entry,"id"), columns, text(entry,"primaryKey"),
                    operations(entry,"read"), operations(entry,"write"), scope);
            require(methods.keySet().containsAll(resource.read()) && resource.write().stream().allMatch(op ->
                    Set.of("POST","PUT","PATCH","DELETE").contains(methods.getOrDefault(op, ""))));
            require(result.putIfAbsent(resource.id(), resource) == null);
        }
        return List.copyOf(result.values());
    }

    private static Set<String> operations(JsonNode item, String name) {
        if (!item.has(name)) return Set.of();
        var keys = new HashSet<String>();
        require(item.get(name).isArray());
        for (var op : item.get(name)) require(op.isString() && keys.add(op.asString()));
        return keys;
    }

    private static String text(JsonNode item, String name) {
        require(item.path(name).isString());
        return item.path(name).asString();
    }

    private static void identifier(String value) {
        require(value != null && value.matches("[a-z][a-z0-9_]{0,47}") && !"tenant_id".equals(value));
    }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalArgumentException("Invalid plugin data resource");
    }
}
