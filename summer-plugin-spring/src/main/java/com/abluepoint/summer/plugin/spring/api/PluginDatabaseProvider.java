package com.abluepoint.summer.plugin.spring.api;

import java.util.Optional;

/** Resolve the current platform binding at preparation time. No request-supplied lookup keys. */
@FunctionalInterface
public interface PluginDatabaseProvider {
    PluginDatabase find(String pluginId);

    default Optional<PluginDatabase.Mode> mode(String pluginId) {
        return Optional.ofNullable(find(pluginId)).map(db -> db.namespace().mode());
    }
}
