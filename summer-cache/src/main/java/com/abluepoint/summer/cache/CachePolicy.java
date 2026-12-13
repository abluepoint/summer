package com.abluepoint.summer.cache;

import java.time.Duration;
import java.util.Objects;

/** Each region has a fixed security boundary. Deadlines are measured from verification, not access. */
public record CachePolicy(Scope scope, Consistency consistency, Duration localTtl, Duration redisTtl,
                          Duration maxStaleness, long maximumSize, int maxValueBytes,
                          boolean redis, boolean cacheNull, Duration nullTtl, boolean distributedLock,
                          int jitterPercent) {
    public enum Scope { GLOBAL, PLATFORM, TENANT, ORGANIZATION, USER, AUTHORIZATION }
    public enum Consistency { EVENTUAL, BOUNDED, STRICT }

    public CachePolicy {
        Objects.requireNonNull(scope);
        Objects.requireNonNull(consistency);
        for (Duration duration : new Duration[]{localTtl, redisTtl, maxStaleness, nullTtl}) {
            if (duration.toMillis() < 1) throw new IllegalArgumentException("Positive cache durations required");
        }
        if (maximumSize < 1 || maxValueBytes < 1 || jitterPercent < 0 || jitterPercent > 50)
            throw new IllegalArgumentException("Invalid cache limits");
        if (scope == Scope.AUTHORIZATION && (consistency != Consistency.STRICT || cacheNull))
            throw new IllegalArgumentException("Authorization projections require strict, positive-only caching");
    }
}
