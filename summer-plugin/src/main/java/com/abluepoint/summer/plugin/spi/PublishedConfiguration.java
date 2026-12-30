package com.abluepoint.summer.plugin.spi;

import java.util.List;

/** Effective, authorized configuration for this invocation. No credentials, tenant or draft selectors. */
public interface PublishedConfiguration {
    record Option(String value, String label, int sortOrder) {}
    List<Option> dictionary(String code);
    int integer(String key);
}
