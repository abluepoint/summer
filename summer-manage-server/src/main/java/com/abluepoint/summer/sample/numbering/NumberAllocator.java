package com.abluepoint.summer.sample.numbering;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.error.SampleTransportReturnCode;
import com.abluepoint.summer.sample.numbering.NumberStore.Key;
import com.abluepoint.summer.sample.numbering.NumberStore.Range;
import com.abluepoint.summer.sample.numbering.NumberStore.Ticket;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
class NumberAllocator {
    private static final Logger LOG = LoggerFactory.getLogger(NumberAllocator.class);
    private final NumberStore store;
    private final RedisNumberRanges redis;
    private final MeterRegistry metrics;
    private final RateLimiter fallback;
    private final Cache<Key, Long> bypassed = Caffeine.newBuilder()
            .maximumSize(10_000).expireAfterAccess(Duration.ofDays(2)).build();
    private volatile long retryAfter;

    NumberAllocator(NumberStore store, Optional<RedisNumberRanges> ranges, MeterRegistry metrics,
                    @Value("${summer.numbering.fallback-per-second:200}") int limit) {
        this.store = store;
        this.redis = ranges.orElse(null);
        this.metrics = metrics;
        this.fallback = RateLimiter.of("numbering", RateLimiterConfig.custom()
                .limitForPeriod(limit).limitRefreshPeriod(Duration.ofSeconds(1)).timeoutDuration(Duration.ZERO).build());
    }

    Ticket next(Key key, int size) {
        if (TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Reserve numbers before opening a business transaction");
        if (size < 1 || size > 1_000_000) throw new IllegalArgumentException("Invalid number range size");
        if (redis != null && System.currentTimeMillis() >= retryAfter) {
            for (int attempt = 0; attempt < 12; attempt++) {
                RedisNumberRanges.Take result;
                try {
                    result = redis.take(key);
                } catch (DataAccessException unavailable) {
                    pauseRedis();
                    break;
                }
                if (result.ticket() != null) {
                    Ticket ticket = result.ticket();
                    Long floor = bypassed.getIfPresent(key);
                    if (floor != null && ticket.version() <= floor) {
                        discard(ticket);
                        continue;
                    }
                    count("redis");
                    return ticket;
                }
                if ("load".equals(result.state())) {
                    // Database errors, including uncertain commits, must not be treated as cache misses.
                    Range range = store.reserve(key, size);
                    count("range");
                    try {
                        redis.publish(key, result.token(), range, size);
                    } catch (DataAccessException unavailable) {
                        pauseRedis();
                        break;
                    }
                } else if ("wait".equals(result.state())) {
                    try {
                        Thread.sleep(ThreadLocalRandom.current().nextInt(2, 12));
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                        throw new SummerException(SampleTransportReturnCode.DEPENDENCY_UNAVAILABLE);
                    }
                } else {
                    count("invalid");
                    break;
                }
            }
        }
        if (redis != null && !fallback.acquirePermission()) {
            count("limited");
            throw new SummerException(SampleTransportReturnCode.DEPENDENCY_UNAVAILABLE);
        }
        Range single = store.reserve(key, 1);
        if (redis != null) bypassed.asMap().merge(key, single.version(), Math::max);
        count("database");
        return new Ticket(key, single.base() + 1, single.version(), null);
    }

    void discard(Ticket ticket) {
        count("discarded");
        if (ticket.token() != null) {
            try {
                redis.discard(ticket);
            } catch (DataAccessException unavailable) {
                pauseRedis();
            }
        }
    }

    private void pauseRedis() {
        retryAfter = System.currentTimeMillis() + 3000;
        LOG.warn("Number allocation temporarily using database fallback");
    }

    private void count(String outcome) {
        metrics.counter("summer.number.allocation", "outcome", outcome).increment();
    }
}
