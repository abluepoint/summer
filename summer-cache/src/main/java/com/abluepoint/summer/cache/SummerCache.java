package com.abluepoint.summer.cache;

import java.util.function.Supplier;

/** Values must be deeply immutable projections. Load a committed snapshot, never a managed entity. */
public interface SummerCache {
    <T> T get(String name, String key, Class<T> type, Supplier<T> loader);
    <T> T get(CacheScope scope, String name, String key, Class<T> type, Supplier<T> loader);
    void evict(String name, String key);
    void evictAll(String name);
    void evict(CacheScope scope, String name, String key);
    void evictAll(CacheScope scope, String name);
}
