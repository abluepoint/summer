package com.abluepoint.summer.sample.numbering;

import com.abluepoint.summer.sample.numbering.NumberStore.Key;
import com.abluepoint.summer.sample.numbering.NumberStore.Range;
import com.abluepoint.summer.sample.numbering.NumberStore.Ticket;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "summer.numbering.redis-enabled", matchIfMissing = true)
class RedisNumberRanges {
    // Never convert the BIGINT base/version to Lua doubles. Only the bounded offset is numeric.
    private static final RedisScript<List> TAKE = RedisScript.of("""
            local key = KEYS[1]
            local row = redis.call('HMGET', key, 'state', 'token', 'version', 'base', 'size', 'used')
            if row[1] == 'LOADING' then return {'wait'} end
            if row[1] == 'READY' then
              local size, used = tonumber(row[5]), tonumber(row[6])
              if not (row[2] and row[3] and row[4] and size and used and
                      size > 0 and size <= 1000000 and used >= 0 and used <= size)
              then return {'invalid'} end
              if used < size then
                local offset = redis.call('HINCRBY', key, 'used', 1)
                return {'ok', row[2], row[3], row[4], tostring(offset)}
              end
            elseif row[1] then return {'invalid'} end
            redis.call('HSET', key, 'state', 'LOADING', 'token', ARGV[1])
            redis.call('PEXPIRE', key, 5000)
            return {'load'}
            """, List.class);

    private static final RedisScript<Long> PUBLISH = RedisScript.of("""
            local key = KEYS[1]
            if redis.call('HGET', key, 'state') ~= 'LOADING' or
               redis.call('HGET', key, 'token') ~= ARGV[1] then return 0 end
            redis.call('HSET', key, 'state', 'READY', 'version', ARGV[2],
                       'base', ARGV[3], 'size', ARGV[4], 'used', '0')
            redis.call('EXPIRE', key, ARGV[5])
            return 1
            """, Long.class);

    private static final RedisScript<Long> DISCARD = RedisScript.of("""
            if redis.call('HGET', KEYS[1], 'token') == ARGV[1] and
               redis.call('HGET', KEYS[1], 'version') == ARGV[2] then
              return redis.call('DEL', KEYS[1])
            end
            return 0
            """, Long.class);

    private final StringRedisTemplate redis;
    private final String namespace;

    RedisNumberRanges(StringRedisTemplate redis,
                      @Value("${summer.numbering.namespace:${spring.session.data.redis.namespace:summer}}") String namespace) {
        this.redis = redis;
        this.namespace = namespace;
    }

    record Take(String state, String token, Ticket ticket) {}

    Take take(Key key) {
        String token = UUID.randomUUID().toString();
        List<?> row = redis.execute(TAKE, List.of(key.cacheKey(namespace)), token);
        if (row == null || row.isEmpty()) return new Take("invalid", null, null);
        String state = row.getFirst().toString();
        if (!state.equals("ok")) return new Take(state, token, null);
        try {
            long serial = Math.addExact(Long.parseLong(row.get(3).toString()), Long.parseLong(row.get(4).toString()));
            long version = Long.parseLong(row.get(2).toString());
            if (serial > 0 && version > 0)
                return new Take(state, null, new Ticket(key, serial, version, row.get(1).toString()));
        } catch (NumberFormatException | ArithmeticException invalid) {
            // Invalid cache contents must never result in a candidate.
        }
        return new Take("invalid", null, null);
    }

    boolean publish(Key key, String token, Range range, int size) {
        return Long.valueOf(1).equals(redis.execute(PUBLISH, List.of(key.cacheKey(namespace)), token,
                Long.toString(range.version()), Long.toString(range.base()), Integer.toString(size),
                key.period().length() == 8 ? "172800" : "2592000"));
    }

    void discard(Ticket ticket) {
        redis.execute(DISCARD, List.of(ticket.key().cacheKey(namespace)), ticket.token(), Long.toString(ticket.version()));
    }
}
