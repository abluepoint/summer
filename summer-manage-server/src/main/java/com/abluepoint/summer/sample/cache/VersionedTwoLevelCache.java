package com.abluepoint.summer.sample.cache;

import com.abluepoint.summer.cache.CachePolicy;
import com.abluepoint.summer.cache.CacheScope;
import com.abluepoint.summer.cache.SummerCacheManager;
import java.util.function.Supplier;

/** Management adapter. Configuration definitions and their published snapshots belong to the platform. */
public final class VersionedTwoLevelCache {
    private final SummerCacheManager manager;

    VersionedTwoLevelCache(SummerCacheManager manager) { this.manager = manager; }

    private static CacheScope platform(String proof) {
        return new CacheScope(CachePolicy.Scope.PLATFORM,"PLATFORM:platform",null,null,proof);
    }

    public <T> T get(String region, String key, String proof, Class<T> type, Supplier<T> loader) {
        return manager.get(platform(proof),region,key,type,loader);
    }

    public void changed(String region, String key) {
        manager.evict(platform("mutation"), region, key);
    }

    public void evictLocal(String domain, String resource) {
        manager.dropLocal(resource, "platform".equals(domain) ? "PLATFORM:platform" : domain);
    }

    public SummerCacheManager.Statistics statistics() { return manager.statistics(); }
    public long redisFailureCount() { return statistics().failures(); }
}
