package com.abluepoint.summer.plugin.spi;

import java.util.Map;

/** Supplied by the host for one authorized operation. No tenant, SQL or resource selector. */
@FunctionalInterface
public interface PluginAccess {
    Map<String, ?> read(String recordId);
}
