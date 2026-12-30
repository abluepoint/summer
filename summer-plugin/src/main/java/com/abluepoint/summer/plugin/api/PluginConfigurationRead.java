package com.abluepoint.summer.plugin.api;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.*;

/** A request for access, never a grant. The host must also authorize the actor and the resource. */
public record PluginConfigurationRead(Set<String> dictionaries, Set<String> parameters) {
    public static final String KEY = "summer.configuration.read@1";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public PluginConfigurationRead {
        dictionaries = Set.copyOf(dictionaries);
        parameters = Set.copyOf(parameters);
        require(!dictionaries.isEmpty() || !parameters.isEmpty());
    }

    public String canonical() {
        return "dict:" + String.join(",", new TreeSet<>(dictionaries))
                + "|param:" + String.join(",", new TreeSet<>(parameters));
    }

    public static Map<String, PluginConfigurationRead> parse(String document) {
        var extensions = JSON.readTree(document).path("extensions");
        if (!extensions.has(KEY)) return Map.of();
        var entries = extensions.path(KEY);
        require(entries.isArray() && !entries.isEmpty() && entries.size() <= 128);
        var operations = new HashSet<String>();
        for (var op : extensions.path("summer.http.endpoint@1")) operations.add(op.path("id").asString(""));
        var result = new HashMap<String, PluginConfigurationRead>();
        for (var entry : entries) {
            require(entry.isObject() && Set.of("id","dictionaries","parameters").containsAll(entry.propertyNames())
                    && entry.path("id").isString());
            var id = entry.path("id").asString();
            require(operations.contains(id) && !result.containsKey(id));
            result.put(id, new PluginConfigurationRead(
                    keys(entry, "dictionaries", "[a-z][a-z0-9-]{1,78}[a-z0-9]"),
                    keys(entry, "parameters", "[a-z][a-z0-9._-]{2,119}")));
        }
        return Map.copyOf(result);
    }

    private static Set<String> keys(JsonNode item, String name, String pattern) {
        if (!item.has(name)) return Set.of();
        var keys = new HashSet<String>();
        var list = item.get(name);
        require(list.isArray() && !list.isEmpty() && list.size() <= 64);
        for (var value : list)
            require(value.isString() && value.asString().matches(pattern) && keys.add(value.asString()));
        return keys;
    }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalArgumentException("Invalid configuration read declaration");
    }
}
