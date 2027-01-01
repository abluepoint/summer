package com.abluepoint.summer.plugin.api;

import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.Set;

/** Immutable description; contains neither live plugin objects nor local file locations. */
public record PluginSnapshot(String pluginId, String displayName, String domain, String declaration,
                             Set<String> endpoints, Map<String, Page> pages, Map<String,String> handlers) {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public PluginSnapshot {
        endpoints = Set.copyOf(endpoints);
        pages = Map.copyOf(pages);
        handlers = handlers == null ? Map.of() : Map.copyOf(handlers);
    }

    public record Page(String moduleDigest, String styleDigest) {}

    /** Only a prepared snapshot with a known controller for every operation can be republished. */
    public boolean hasSupportedHandlers() {
        if (!handlers.keySet().equals(endpoints)) return false;
        var backend = JSON.readTree(declaration).get("backend");
        return backend == null ? endpoints.isEmpty() : backend.isString() && "spring-mvc".equals(backend.asString());
    }

    public java.util.List<PluginTaskDefinition> tasks() {
        return declaration.contains(PluginTaskDefinition.KEY) ? PluginTaskDefinition.parse(declaration) : java.util.List.of();
    }

    public Map<String, PluginDetail> details() {
        return declaration.contains(PluginDetail.KEY) ? PluginDetail.parse(declaration) : Map.of();
    }

    public Map<String, PluginFileGrant> fileGrants() {
        return declaration.contains(PluginFileGrant.KEY) ? PluginFileGrant.parse(declaration) : Map.of();
    }

    public Set<String> trackedResources() {
        return details().values().stream().map(PluginDetail::resource).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    public Map<String, PluginConfigurationRead> configurationReads() {
        return declaration.contains(PluginConfigurationRead.KEY) ? PluginConfigurationRead.parse(declaration) : Map.of();
    }

    public java.util.List<PluginDataResource> dataResources() {
        return declaration.contains("summer.data.resource@") ? PluginDataResource.parse(declaration) : java.util.List.of();
    }

    public boolean versionedData() {
        return PluginDataResource.versioned(declaration);
    }

    public boolean journaled(String operation) {
        return dataResources().stream().anyMatch(t -> t.scope() != null && t.write().contains(operation));
    }

    public boolean hasJournal() {
        return dataResources().stream().anyMatch(t -> t.scope() != null && !t.write().isEmpty());
    }
}
