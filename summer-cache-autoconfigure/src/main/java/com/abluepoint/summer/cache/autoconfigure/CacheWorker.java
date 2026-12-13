package com.abluepoint.summer.cache.autoconfigure;

import com.abluepoint.summer.cache.SummerCacheManager;
import org.springframework.context.SmartLifecycle;
import java.util.concurrent.*;

/** Dedicated workers: an unavailable Redis must not suppress authoritative reconciliation. */
final class CacheWorker implements SmartLifecycle {
    private final SummerCacheManager manager;
    private final SummerCacheProperties properties;
    private ScheduledExecutorService workers;

    CacheWorker(SummerCacheManager manager, SummerCacheProperties properties) {
        this.manager = manager;
        this.properties = properties;
    }

    @Override public synchronized void start() {
        if (isRunning() || properties.mode() != SummerCacheProperties.Mode.TWO_LEVEL) return;
        workers = Executors.newScheduledThreadPool(3, Thread.ofPlatform().daemon().name("summer-cache-",0).factory());
        schedule(manager::reconcile, properties.syncInterval().toMillis());
        schedule(manager::consume, properties.pollInterval().toMillis());
        schedule(manager::dispatch, Math.max(1000, properties.pollInterval().toMillis()));
    }
    private void schedule(Runnable operation,long millis) {
        workers.scheduleWithFixedDelay(() -> manager.maintain(operation), 0, millis, TimeUnit.MILLISECONDS);
    }
    @Override public synchronized void stop() {
        if (workers != null) workers.shutdownNow();
    }
    @Override public synchronized boolean isRunning() { return workers != null && !workers.isShutdown(); }
}
