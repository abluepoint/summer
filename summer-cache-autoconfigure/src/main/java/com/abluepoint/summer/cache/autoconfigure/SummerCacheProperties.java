package com.abluepoint.summer.cache.autoconfigure;

import com.abluepoint.summer.cache.CachePolicy;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import java.time.Duration;
import java.util.Map;

@ConfigurationProperties("summer.cache")
public record SummerCacheProperties(
        @DefaultValue("local") Mode mode, @DefaultValue("summer") String namespace, String nodeId,
        @DefaultValue("10s") Duration syncInterval, @DefaultValue("250ms") Duration pollInterval,
        @DefaultValue("true") boolean metrics, @DefaultValue("true") boolean worker,
        Map<String,Region> regions) {
    public enum Mode { LOCAL, TWO_LEVEL }
    public record Region(CachePolicy.Scope scope, @DefaultValue("bounded") CachePolicy.Consistency consistency,
                         @DefaultValue("5m") Duration localTtl, @DefaultValue("30m") Duration redisTtl,
                         @DefaultValue("30s") Duration maxStaleness, @DefaultValue("10000") long maximumSize,
                         @DefaultValue("1048576") int maxValueBytes, @DefaultValue("true") boolean redis,
                         @DefaultValue("false") boolean cacheNull, @DefaultValue("30s") Duration nullTtl,
                         @DefaultValue("false") boolean distributedLock, @DefaultValue("10") int jitterPercent) {
        CachePolicy policy() {
            return new CachePolicy(scope,consistency,localTtl,redisTtl,maxStaleness,maximumSize,
                    maxValueBytes,redis,cacheNull,nullTtl,distributedLock,jitterPercent);
        }
    }
}
