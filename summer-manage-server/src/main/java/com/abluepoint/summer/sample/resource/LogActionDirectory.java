package com.abluepoint.summer.sample.resource;

import java.util.List;
import java.util.Map;

/** Mutable logging configuration is separate from immutable discovery snapshots. */
public interface LogActionDirectory {
    record Entry(String resourceId, String table, String field, String action, long version) {}

    Map<String, Entry> entries(List<InterfaceResourceDescriptor> resources);

    void update(String resourceId, String action, long version);
}
