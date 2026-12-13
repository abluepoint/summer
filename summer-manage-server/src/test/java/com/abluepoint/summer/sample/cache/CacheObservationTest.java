package com.abluepoint.summer.sample.cache;

import com.abluepoint.summer.cache.*;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class CacheObservationTest {
    static CachePolicy policy(Duration ttl) {
        return new CachePolicy(CachePolicy.Scope.TENANT, CachePolicy.Consistency.BOUNDED, ttl, ttl, ttl,
                100, 10000, true, false, ttl, false, 0);
    }

    @Test void aggregateStatisticsCountHitsAndBypassWithoutChangingCacheBehavior() {
        var redis = mock(StringRedisTemplate.class);
        var store = new RedisCacheStore(redis,"test","node");
        var manager = new SummerCacheManager("test", Map.of("resource",policy(Duration.ofMinutes(1))),
                name -> CacheScope.tenant("tenant"), new ObjectMapper(),store,mock(CacheVersions.class));
        // Redis rejects writes while the cache is cold. A bypass is counted once.
        when(redis.execute(any(org.springframework.data.redis.core.script.RedisScript.class),anyList(),any(Object[].class)))
                .thenThrow(new IllegalStateException("unavailable"));
        assertThat(manager.get("resource","entry",String.class,()->"fresh")).isEqualTo("fresh");
        assertThat(manager.statistics().requests()).isOne();
        assertThat(manager.statistics().loads()).isOne();
        assertThat(manager.statistics().failures()).isOne();
    }
}
