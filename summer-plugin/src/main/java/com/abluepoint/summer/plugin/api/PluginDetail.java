package com.abluepoint.summer.plugin.api;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.*;

/** A fixed, scoped detail projection. Only the host supplies cache identities, revisions and policy. */
public record PluginDetail(String id, String resource, String version, List<String> columns) {
    public static final String KEY = "summer.cache.detail@1";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public PluginDetail {
        columns = List.copyOf(columns);
    }

    public String canonical() {
        return String.join(":", id, resource, version, String.join(",", columns));
    }

    public static Map<String, PluginDetail> parse(String declaration) {
        var extensions = JSON.readTree(declaration).path("extensions");
        var list = extensions.get(KEY);
        if (list == null) return Map.of();
        require(list.isArray() && !list.isEmpty() && list.size() <= 64);
        var resources = PluginDataResource.parse(declaration);
        var result = new LinkedHashMap<String,PluginDetail>();
        for (var entry : list) {
            require(entry.isObject() && entry.propertyNames().equals(Set.of("id","resource","version","columns")));
            String id = text(entry, "id");
            String version = text(entry, "version");
            var table = resource(resources, text(entry,"resource"), id);
            var route = operation(extensions, id);
            require("GET".equals(text(route, "method")) && route.path("fields").size() == 1);
            require(entry.path("columns").isArray() && entry.path("columns").size() <= 16);
            var fields = new LinkedHashSet<String>();
            for (var name : entry.path("columns")) {
                require(name.isString() && fields.add(name.asString()));
                require(table.columns().stream().anyMatch(c -> c.name().equals(name.asString())
                        && (c.type().startsWith("VARCHAR(") || Set.of("BIGINT","INTEGER","BOOLEAN").contains(c.type()))));
            }
            require(fields.containsAll(List.of(table.primaryKey(),version)));
            require(table.columns().stream().anyMatch(c -> c.name().equals(version) && !c.nullable()
                    && "BIGINT".equals(c.type())));
            require(result.putIfAbsent(id,new PluginDetail(id,table.id(),version,List.copyOf(fields))) == null);
        }
        return Map.copyOf(result);
    }

    static PluginDataResource resource(List<PluginDataResource> tables, String table, String operation) {
        var match = tables.stream().filter(r -> r.id().equals(table)).findFirst().orElseThrow(PluginDetail::invalid);
        require(match.scope() != null && match.read().contains(operation) && !match.write().contains(operation));
        require(match.columns().stream().anyMatch(c -> c.name().equals(match.primaryKey()) && c.type().equals("VARCHAR(64)")));
        return match;
    }

    static JsonNode operation(JsonNode extensions, String id) {
        for (var route : extensions.path("summer.http.endpoint@1")) {
            if (!id.equals(route.path("id").asString(""))) continue;
            if (!text(route,"path").contains("/{id}")) throw invalid();
            for (var field : route.path("fields"))
                if ("id".equals(field.path("param").asString("")) && "PATH".equals(field.path("source").asString(""))
                        && "pluginRecordId".equals(field.path("style").asString(""))) return route;
            throw invalid();
        }
        throw invalid();
    }

    static String text(JsonNode node, String field) {
        if (!node.path(field).isString() || node.path(field).asString().isBlank()) throw invalid();
        return node.path(field).asString();
    }

    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid scoped record projection"); }
    private static void require(boolean ok) { if (!ok) throw invalid(); }
}
