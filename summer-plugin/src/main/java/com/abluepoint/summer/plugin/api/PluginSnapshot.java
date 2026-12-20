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
}
