package com.abluepoint.summer.cache;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/** All script keys share the namespace hash slot. No values or user identifiers in the stream. */
public final class RedisCacheStore {
    record Address(String region, String item, String entry, String domain) {}
    record Value(long region, long item, long verifiedAt, String json) {}

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> READ = new DefaultRedisScript<>("""
            local r=redis.call('GET',KEYS[1])
            local i=redis.call('GET',KEYS[2])
            if not r or not i then return {} end
            local value=redis.call('HMGET',KEYS[3],'r','i','at','body')
            if value[1]~=r or value[2]~=i then return {} end
            return value
            """, List.class);
    // Compare decimal BIGINT without converting to Lua doubles.
    private static final String COMPARE = """
            local function newer(v,w)
              return v and (#v>#w or (#v==#w and v>w))
            end
            """;
    private static final DefaultRedisScript<Long> WRITE = new DefaultRedisScript<>(COMPARE + """
            if newer(redis.call('GET',KEYS[1]),ARGV[1]) or newer(redis.call('GET',KEYS[2]),ARGV[2]) then return 0 end
            for k=1,2 do
              if ARGV[k]=='0' then
                -- Cold, never-mutated keys should not leave immortal per-entry metadata.
                redis.call('SET',KEYS[k],'0','PX',math.max(tonumber(ARGV[5]),1800000))
              else
                redis.call('SET',KEYS[k],ARGV[k])
              end
            end
            redis.call('HSET',KEYS[3],'r',ARGV[1],'i',ARGV[2],'at',ARGV[3],'body',ARGV[4])
            redis.call('PEXPIRE',KEYS[3],ARGV[5])
            return 1
            """, Long.class);
    private static final DefaultRedisScript<Long> ADVANCE = new DefaultRedisScript<>(COMPARE + """
            if newer(redis.call('GET',KEYS[1]),ARGV[1]) then return 0 end
            redis.call('SET',KEYS[1],ARGV[1])
            redis.call('XADD',KEYS[2],'MAXLEN','~',100000,'*','tag',ARGV[2],'version',ARGV[1],'time',ARGV[3])
            return 1
            """, Long.class);
    private static final DefaultRedisScript<Long> UNLOCK = new DefaultRedisScript<>("""
            if redis.call('GET',KEYS[1])==ARGV[1] then return redis.call('DEL',KEYS[1]) end
            return 0
            """, Long.class);

    private final StringRedisTemplate redis;
    private final String prefix;
    private final String stream;
    private final String group;
    private final String node;
    private boolean joined;

    public RedisCacheStore(StringRedisTemplate redis, String namespace, String node) {
        CacheScope.required(namespace);
        CacheScope.required(node);
        this.redis = redis;
        this.node = node;
        prefix = "summer:cache:v2:{" + CacheScope.digest(namespace) + "}:";
        stream = prefix + "invalidations";
        group = "node-" + node;
    }

    private String version(String tag) { return prefix + "version:" + tag; }
    private List<String> keys(Address a) {
        return List.of(version(a.region()), version(a.item()), prefix + "entry:" + a.entry());
    }

    Value read(Address a) {
        List<?> v = redis.execute(READ, keys(a));
        if (v == null || v.size() != 4) return null;
        return new Value(Long.parseLong((String) v.get(0)), Long.parseLong((String) v.get(1)),
                Long.parseLong((String) v.get(2)), (String) v.get(3));
    }

    boolean write(Address a, Value v, long ttlMs) {
        return Long.valueOf(1).equals(redis.execute(WRITE, keys(a), Long.toString(v.region()),
                Long.toString(v.item()), Long.toString(v.verifiedAt()), v.json(), Long.toString(ttlMs)));
    }

    boolean lock(Address a, String token) {
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(prefix + "lock:" + a.entry(), token, Duration.ofSeconds(5)));
    }

    void unlock(Address a, String token) {
        redis.execute(UNLOCK, List.of(prefix + "lock:" + a.entry()), token);
    }

    void publish(CacheVersions.Change event) {
        Long result = redis.execute(ADVANCE, List.of(version(event.tag()), stream),
                Long.toString(event.version()), event.tag(), Long.toString(event.changedAt()));
        if (result == null) throw new IllegalStateException("Redis publication not acknowledged");
    }

    /** One independent group per node. Reclaim this stable consumer's pending events first. */
    @SuppressWarnings("unchecked")
    synchronized void consume(Consumer<CacheVersions.Change> receiver) {
        try {
            if (!joined) {
                try {
                    redis.opsForStream().createGroup(stream, ReadOffset.from("0-0"), group);
                } catch (RuntimeException ex) {
                    Throwable root = ex;
                    while (root.getCause() != null) root = root.getCause();
                    if (!String.valueOf(root.getMessage()).contains("BUSYGROUP")) throw ex;
                }
                joined = true;
            }
            for (ReadOffset offset : List.of(ReadOffset.from("0"), ReadOffset.lastConsumed())) {
                var records = redis.<String, String>opsForStream().read(
                        org.springframework.data.redis.connection.stream.Consumer.from(group, node),
                        StreamReadOptions.empty().count(256), StreamOffset.create(stream, offset));
                if (records == null) continue;
                for (var record : records) {
                    Map<String, String> fields = record.getValue();
                    if (!fields.isEmpty()) {
                        receiver.accept(new CacheVersions.Change(fields.get("tag"),
                                Long.parseLong(fields.get("version")), Long.parseLong(fields.get("time"))));
                    }
                    redis.opsForStream().acknowledge(stream, group, record.getId());
                }
            }
        } catch (RuntimeException failure) {
            joined = false;
            throw failure;
        }
    }
}
