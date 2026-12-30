package com.abluepoint.summer.plugin.spi;

import java.util.Map;

/** Supplied by the host for one authorized operation. No tenant, SQL or resource selector. */
@FunctionalInterface
public interface PluginAccess {
    Map<String, ?> read(String recordId);
    default PublishedConfiguration configuration() {
        throw new UnsupportedOperationException("Published configuration unavailable");
    }
    /** Called from the host's transaction synchronization just before a plugin write commits. */
    default void requireActive() {}
}
