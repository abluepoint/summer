package com.abluepoint.summer.sample.cache;

import org.junit.jupiter.api.Test;
import com.abluepoint.summer.cache.*;
import java.util.Map;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class VersionedTwoLevelCacheTest {
    private SummerCacheManager cache() {
        var policy = CacheObservationTest.policy(Duration.ofMinutes(1));
        return new SummerCacheManager("test",Map.of("system-parameter",policy,"dictionary",policy),
                ignored -> CacheScope.tenant("ent-acme"), new ObjectMapper(),null,null);
    }

    @Test
    void readsFromL1AfterTheFirstLoadWithinTheSameVersion() {
        var cache = cache();
        AtomicInteger loads = new AtomicInteger();

        assertThat(cache.get("system-parameter", "orders.page-size", String.class,
                () -> "value-" + loads.incrementAndGet())).isEqualTo("value-1");
        assertThat(cache.get("system-parameter", "orders.page-size", String.class,
                () -> "value-" + loads.incrementAndGet())).isEqualTo("value-1");
        assertThat(loads).hasValue(1);
    }

    @Test
    void protectsAColdEntryFromAConcurrentCacheStampede() throws Exception {
        var cache = cache();
        AtomicInteger loads = new AtomicInteger();
        ExecutorService workers = Executors.newFixedThreadPool(8);
        try {
            for (int index = 0; index < 8; index++) {
                workers.submit(() -> cache.get("dictionary", "customer-segment",
                        String.class, () -> {
                            loads.incrementAndGet();
                            try {
                                Thread.sleep(25);
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                            }
                            return "ready";
                        }));
            }
        } finally {
            workers.shutdown();
            assertThat(workers.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(loads).hasValue(1);
    }

    @Test void versionChangeMakesOldEntriesUnreachable() {
        var cache = cache();
        assertThat(cache.get("system-parameter","secret.value",String.class,()->"old")).isEqualTo("old");
        cache.evictAll("system-parameter");
        assertThat(cache.get("system-parameter","secret.value",String.class,()->"fresh")).isEqualTo("fresh");
        assertThat(cache.statistics().loads()).isEqualTo(2);
    }
}
