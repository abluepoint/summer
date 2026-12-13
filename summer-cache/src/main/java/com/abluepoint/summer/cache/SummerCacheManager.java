package com.abluepoint.summer.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.abluepoint.summer.cache.RedisCacheStore.Address;
import com.abluepoint.summer.cache.RedisCacheStore.Value;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

import static com.abluepoint.summer.cache.CacheScope.digest;

public final class SummerCacheManager implements SummerCache {
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(SummerCacheManager.class);
    private static final Object ABSENT = new Object();
    private record Epoch(long number, long verified) {}
    private record Entry(Object value, long region, long item, long expires) {}
    public record Statistics(long requests, long localHits, long remoteHits, long loads,
                             long localEntries, long failures, long rejected) {}

    private static final class Region {
        final CachePolicy policy;
        final Cache<Address, Entry> values;
        final Cache<String, Epoch> epochs;
        final LongAdder requests = new LongAdder(), localHits = new LongAdder(), remoteHits = new LongAdder(),
                loads = new LongAdder(), failures = new LongAdder(), rejected = new LongAdder();
        final LongAdder remoteReads = new LongAdder();
        Timer localTime, remoteTime, loadTime;

        Region(CachePolicy policy) {
            this.policy = policy;
            values = Caffeine.newBuilder().maximumSize(policy.maximumSize())
                    .expireAfterWrite(policy.localTtl()).build();
            epochs = Caffeine.newBuilder().maximumSize(policy.maximumSize() * 3 + 16)
                    .expireAfterAccess(policy.localTtl().multipliedBy(2)).build();
        }

        Epoch update(String tag, long number, long verified) {
            return epochs.asMap().compute(tag, (k, previous) -> {
                if (previous == null || number > previous.number()) return new Epoch(number, verified);
                if (number == previous.number() && verified > previous.verified()) return new Epoch(number, verified);
                return previous;
            });
        }

        boolean current(Address a, Entry entry, long now) {
            if (entry == null || entry.expires() <= now) return false;
            Epoch r = epochs.getIfPresent(a.region()), i = epochs.getIfPresent(a.item());
            if (r == null || i == null || r.number() != entry.region() || i.number() != entry.item()) return false;
            return policy.consistency() != CachePolicy.Consistency.BOUNDED
                    || now - Math.min(r.verified(), i.verified()) < policy.maxStaleness().toNanos();
        }

        void bind(String name, MeterRegistry registry) {
            var tags = Tags.of("area", name);
            FunctionCounter.builder("summer.cache.region.requests", requests, LongAdder::sum).tags(tags).register(registry);
            FunctionCounter.builder("summer.cache.region.hits", localHits, LongAdder::sum).tags(tags).tag("tier","local").register(registry);
            FunctionCounter.builder("summer.cache.region.hits", remoteHits, LongAdder::sum).tags(tags).tag("tier","redis").register(registry);
            FunctionCounter.builder("summer.cache.region.loads", loads, LongAdder::sum).tags(tags).register(registry);
            FunctionCounter.builder("summer.cache.region.failures", failures, LongAdder::sum).tags(tags).register(registry);
            FunctionCounter.builder("summer.cache.region.rejected", rejected, LongAdder::sum).tags(tags).register(registry);
            Gauge.builder("summer.cache.region.entries", values, Cache::estimatedSize).tags(tags).register(registry);
            Gauge.builder("summer.cache.region.hit.ratio", this, r -> ratio(r.localHits.sum(), r.requests.sum()))
                    .tags(tags).tag("tier", "local").register(registry);
            Gauge.builder("summer.cache.region.hit.ratio", this, r -> ratio(r.remoteHits.sum(), r.remoteReads.sum()))
                    .tags(tags).tag("tier", "redis").register(registry);
            Gauge.builder("summer.cache.region.hit.ratio", this,
                            r -> ratio(r.localHits.sum()+r.remoteHits.sum(),r.requests.sum()))
                    .tags(tags).tag("tier", "combined").register(registry);
            localTime = timer(registry, name, "local");
            remoteTime = timer(registry, name, "redis");
            loadTime = timer(registry, name, "loader");
        }
        static double ratio(long hits, long total) {
            return total == 0 ? 0 : (double) hits / total;
        }

        static Timer timer(MeterRegistry registry, String name, String tier) {
            return Timer.builder("summer.cache.region.duration").tag("area", name).tag("tier", tier)
                    .publishPercentiles(.5,.95,.99).register(registry);
        }
    }

    private final String namespace;
    private final CacheScopeResolver resolver;
    private final RedisCacheStore redis;
    private final CacheVersions versions;
    private final ObjectMapper mapper;
    private final Map<String,Region> regions = new LinkedHashMap<>();
    private final Object[] locks = new Object[1024];
    private final LongAdder syncFailures = new LongAdder();
    private final java.util.concurrent.BlockingQueue<CacheVersions.Change> delivered =
            new java.util.concurrent.ArrayBlockingQueue<>(1024);
    private volatile long backlog, lastSync;
    private Timer propagation;

    public SummerCacheManager(String namespace, Map<String,CachePolicy> policies, CacheScopeResolver resolver,
                              ObjectMapper mapper, RedisCacheStore redis, CacheVersions versions) {
        CacheScope.required(namespace);
        this.namespace = namespace;
        this.resolver = Objects.requireNonNull(resolver);
        this.mapper = Objects.requireNonNull(mapper);
        this.redis = redis;
        this.versions = versions;
        if (redis != null && versions == null)
            throw new IllegalArgumentException("Cluster caching requires a durable version store");
        policies.forEach((name,policy) -> {
            if (!name.matches("[a-zA-Z0-9_.:-]{1,80}")) throw new IllegalArgumentException("Invalid cache region");
            regions.put(name, new Region(policy));
        });
        Arrays.setAll(locks, i -> new Object());
    }

    /** Explicit rollback mode for applications that require a cache bean even with caching disabled. */
    public static SummerCacheManager disabled() {
        return new SummerCacheManager("disabled", Map.of(), name -> CacheScope.global(),
                new ObjectMapper(), null, null);
    }

    public void bindTo(MeterRegistry registry) {
        regions.forEach((name, region) -> region.bind(name, registry));
        Gauge.builder("summer.cache.pending", this, m -> m.backlog).register(registry);
        Gauge.builder("summer.cache.last.sync", this, m -> m.lastSync / 1000d).register(registry);
        FunctionCounter.builder("summer.cache.sync.failures", syncFailures, LongAdder::sum).register(registry);
        propagation = Timer.builder("summer.cache.invalidation.delay").publishPercentiles(.5,.95,.99).register(registry);
    }

    public Statistics statistics() {
        long requests=0, local=0, remote=0, loads=0, entries=0, failures=0, rejected=0;
        for (Region r : regions.values()) {
            requests+=r.requests.sum(); local+=r.localHits.sum(); remote+=r.remoteHits.sum();
            loads+=r.loads.sum(); entries+=r.values.estimatedSize(); failures+=r.failures.sum(); rejected+=r.rejected.sum();
        }
        return new Statistics(requests,local,remote,loads,entries,failures,rejected);
    }

    private Region require(String name) {
        var region = regions.get(name);
        if (region == null) throw new IllegalArgumentException("Unregistered cache region: " + name);
        return region;
    }

    private String group(CacheScope scope, String name) {
        return digest(namespace, name, scope.kind().name(), scope.domain(), scope.organization(), scope.subject());
    }

    @Override public <T> T get(String name, String key, Class<T> type, Supplier<T> loader) {
        return get(resolver.resolve(name), name, key, type, loader);
    }

    @Override public <T> T get(CacheScope scope, String name, String key, Class<T> type, Supplier<T> loader) {
        if (regions.isEmpty()) return loader.get();
        long start = System.nanoTime();
        Region r = require(name);
        scope.check(r.policy);
        CacheScope.required(key);
        Objects.requireNonNull(loader);
        r.requests.increment();
        // A writable transaction may see uncommitted data and must read its own writes.
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && !TransactionSynchronizationManager.isCurrentTransactionReadOnly()) return load(r,loader);
        String group = group(scope,name);
        String item = digest(group,key);
        Address a = new Address(group, item, digest("v2", item, scope.proof(), type.getName()),scope.domain());
        Entry local = r.values.getIfPresent(a);
        if (r.current(a,local,System.nanoTime())) return hit(r,type,local,start);
        // Bounded stripes keep lock identity stable even if the previous loader failed.
        synchronized (locks[a.hashCode() & (locks.length-1)]) {
            local = r.values.getIfPresent(a);
            if (r.current(a,local,System.nanoTime())) return hit(r,type,local,start);
            for (int attempt=0; attempt<3; attempt++) {
                Entry loaded = resolve(r,a,type,loader);
                if (loaded != null) return loaded.value() == ABSENT ? null : type.cast(loaded.value());
                r.rejected.increment();
            }
            return load(r,loader);
        }
    }

    private static <T> T hit(Region r, Class<T> type, Entry entry, long start) {
        r.localHits.increment();
        record(r.localTime,start);
        return entry.value() == ABSENT ? null : type.cast(entry.value());
    }

    private static void record(Timer timer, long start) {
        if (timer != null) timer.record(System.nanoTime()-start, java.util.concurrent.TimeUnit.NANOSECONDS);
    }

    private static <T> T load(Region r, Supplier<T> loader) {
        r.loads.increment();
        long start = System.nanoTime();
        try { return loader.get(); }
        finally { record(r.loadTime,start); }
    }

    private <T> Entry remote(Region r, Address a, Class<T> type) {
        long start = System.nanoTime();
        try {
            r.remoteReads.increment();
            Value v = redis.read(a);
            if (v == null || v.json().getBytes(StandardCharsets.UTF_8).length > r.policy.maxValueBytes()) return null;
            long age = System.currentTimeMillis() - v.verifiedAt();
            if (age < 0 || (r.policy.consistency() == CachePolicy.Consistency.BOUNDED
                    && age >= r.policy.maxStaleness().toMillis())) return null;
            T decoded = mapper.readValue(v.json(), type);
            if (decoded == null && (!r.policy.cacheNull() || age >= r.policy.nullTtl().toMillis())) return null;
            long verified = start - Duration.ofMillis(age).toNanos();
            Entry entry = install(r,a,v.region(),v.item(),verified,decoded);
            if (entry != null) r.remoteHits.increment();
            return entry;
        } finally { record(r.remoteTime,start); }
    }

    private <T> Entry resolve(Region r, Address a, Class<T> type, Supplier<T> loader) {
        // Register both tags before the first remote read so racing notifications fence this load.
        r.epochs.get(a.region(), k -> new Epoch(0, System.nanoTime()-r.policy.maxStaleness().toNanos()));
        r.epochs.get(a.item(), k -> new Epoch(0, System.nanoTime()-r.policy.maxStaleness().toNanos()));
        boolean shared = redis != null && r.policy.redis();
        String token = null;
        try {
            if (shared) {
                try {
                    Entry value = remote(r,a,type);
                    if (value != null) return value;
                    if (r.policy.distributedLock()) {
                        String attempt = UUID.randomUUID().toString();
                        for (int i=0;i<20;i++) {
                            if (redis.lock(a,attempt)) {
                                token = attempt;
                                value = remote(r,a,type);
                                if (value != null) return value;
                                break;
                            }
                            Thread.sleep(10);
                            value = remote(r,a,type);
                            if (value != null) return value;
                        }
                        if (token == null) return direct(r,loader);
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted waiting for cache load", interrupted);
                } catch (RuntimeException unavailable) {
                    r.failures.increment();
                    return direct(r,loader);
                }
            }
            long start = System.nanoTime(), wall = System.currentTimeMillis();
            List<String> tags = List.of(a.region(),a.item());
            Map<String,Long> before;
            try { before = revisions(r,tags); }
            catch (RuntimeException unavailable) { r.failures.increment(); return direct(r,loader); }
            T value = load(r,loader);
            if (value == null && !r.policy.cacheNull()) return uncached(null);
            try {
                if (!before.equals(revisions(r,tags))) return null;
                long group = before.getOrDefault(a.region(),0L), item = before.getOrDefault(a.item(),0L);
                String json = mapper.writeValueAsString(value);
                if (json.getBytes(StandardCharsets.UTF_8).length > r.policy.maxValueBytes()) return uncached(value);
                if (shared) {
                    long ttl = (value == null ? r.policy.nullTtl() : r.policy.redisTtl()).toMillis();
                    ttl -= ThreadLocalRandom.current().nextLong(1 + ttl*r.policy.jitterPercent()/100);
                    if (!redis.write(a,new Value(group,item,wall,json),Math.max(1,ttl))) return null;
                }
                return install(r,a,group,item,start,value);
            } catch (RuntimeException unavailable) {
                r.failures.increment();
                return uncached(value);
            }
        } finally {
            if (token != null) {
                try { redis.unlock(a,token); } catch (RuntimeException ignored) { r.failures.increment(); }
            }
        }
    }

    private static Entry direct(Region r, Supplier<?> loader) { return uncached(load(r,loader)); }
    private static Entry uncached(Object value) { return new Entry(value == null ? ABSENT : value,0,0,0); }

    private Map<String,Long> revisions(Region r, List<String> tags) {
        if (versions != null) return versions.current(tags);
        Map<String,Long> result = new HashMap<>();
        for (String tag:tags) result.put(tag,r.epochs.get(tag,k -> new Epoch(0,System.nanoTime())).number());
        return result;
    }

    private Entry install(Region r, Address a, long group, long item, long verified, Object value) {
        r.update(a.region(),group,verified);
        r.update(a.item(),item,verified);
        long expires = value == null ? verified + r.policy.nullTtl().toNanos() : System.nanoTime()+r.policy.localTtl().toNanos();
        Entry candidate = new Entry(value == null ? ABSENT : value,group,item,expires);
        if (!r.current(a,candidate,System.nanoTime())) return null;
        r.values.put(a,candidate);
        if (r.current(a,candidate,System.nanoTime())) return candidate;
        r.values.asMap().remove(a,candidate);
        return null;
    }

    @Override public void evict(String name, String key) { evict(resolver.resolve(name),name,key); }
    @Override public void evictAll(String name) { evictAll(resolver.resolve(name),name); }
    @Override public void evict(CacheScope scope,String name,String key) {
        CacheScope.required(key);
        invalidate(scope,name,digest(group(scope,name),key));
    }
    @Override public void evictAll(CacheScope scope,String name) { invalidate(scope,name,group(scope,name)); }

    private void invalidate(CacheScope scope,String name,String tag) {
        if (regions.isEmpty()) return;
        Region region = require(name);
        scope.check(region.policy);
        CacheVersions.Change change = versions == null ? null : versions.advance(tag);
        Runnable committed = () -> {
            if (change == null) {
                region.epochs.asMap().compute(tag,(k,v) -> new Epoch(v == null ? 1 : v.number()+1,System.nanoTime()));
            } else {
                accept(change);
                // Acknowledgement is performed by the background dispatcher outside the completed transaction.
                if (redis != null) {
                    try {
                        redis.publish(change);
                        // Full queue or crash only causes safe duplicate delivery from the durable outbox.
                        delivered.offer(change);
                    } catch (RuntimeException failure) {
                        region.failures.increment();
                    }
                }
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { committed.run(); }
            });
        } else committed.run();
    }

    private void accept(CacheVersions.Change event) {
        for (Region region : regions.values()) {
            // The tag already includes the region. Do not create cache state for cold tenants.
            region.epochs.asMap().computeIfPresent(event.tag(), (tag, old) ->
                    old.number() >= event.version() ? old : new Epoch(event.version(),System.nanoTime()));
        }
        if (propagation != null) propagation.record(Math.max(0,System.currentTimeMillis()-event.changedAt()),
                java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    /** Legacy domain notifications are additional local eviction hints, never version evidence. */
    public void dropLocal(String name, String domain) {
        if (regions.isEmpty()) return;
        Region region = require(name);
        region.values.asMap().keySet().removeIf(address -> domain.equals(address.domain()));
    }

    public void dispatch() {
        if (versions == null || redis == null) return;
        for (int i = 0; i < 1024; i++) {
            var ack = delivered.poll();
            if (ack == null) break;
            versions.published(ack);
        }
        for (CacheVersions.Change event : versions.pending(128)) {
            redis.publish(event);
            versions.published(event);
        }
        backlog = versions.backlog();
    }

    public void consume() { if (redis != null) redis.consume(this::accept); }

    /** Reconcile only resident tags, in bounded batches. A failed check never extends a lease. */
    public void reconcile() {
        if (versions == null) return;
        for (Region r:regions.values()) {
            var tags = new ArrayList<>(r.epochs.asMap().keySet());
            for (int pos=0;pos<tags.size();pos+=256) {
                var batch = tags.subList(pos,Math.min(pos+256,tags.size()));
                long start = System.nanoTime();
                var current = versions.current(batch);
                for (String tag:batch) r.update(tag,current.getOrDefault(tag,0L),start);
            }
        }
        lastSync = System.currentTimeMillis();
    }

    public void maintain(Runnable operation) {
        try { operation.run(); }
        catch (RuntimeException unavailable) {
            syncFailures.increment();
            if (syncFailures.sum() % 100 == 1) LOG.warn("Cache synchronization failed; will retry");
        }
    }
}
