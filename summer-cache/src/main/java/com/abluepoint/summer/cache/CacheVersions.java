package com.abluepoint.summer.cache;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/** Implementations advance versions and enqueue publication in the mutation transaction. */
public interface CacheVersions {
    record Change(String tag, long version, long changedAt) {}
    Map<String, Long> current(Collection<String> tags);
    Change advance(String tag);
    List<Change> pending(int limit);
    void published(Change change);
    long backlog();
}
