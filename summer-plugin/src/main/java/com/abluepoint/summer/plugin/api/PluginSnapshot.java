package com.abluepoint.summer.plugin.api;

import java.util.Map;
import java.util.Set;

/** Immutable description; contains neither live plugin objects nor local file locations. */
public record PluginSnapshot(String pluginId, String displayName, String domain, String declaration,
                             Set<String> endpoints, Map<String, Page> pages, Map<String,String> handlers) {
    public PluginSnapshot {
        endpoints = Set.copyOf(endpoints);
        pages = Map.copyOf(pages);
        handlers = handlers == null ? Map.of() : Map.copyOf(handlers);
    }

    public record Page(String moduleDigest, String styleDigest) {}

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
