package com.abluepoint.summer.sample.runtimeconnection;

import com.abluepoint.summer.sample.development.ProjectFiles.ErrorCode;
import com.abluepoint.summer.sample.development.ProjectFiles.FileFailure;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

final class RuntimeFileRequests {
    private static final int MAX_PENDING = 8;
    private static final String PREFIX = "summer:{default:project-files}:";
    private static final Duration CLAIMED_LEASE = Duration.ofSeconds(65);
    private static final RedisScript<List> TRANSITION = RedisScript.of("""
            local op, id, owner, data = ARGV[1], ARGV[2], ARGV[3], ARGV[4]
            local slot, active = KEYS[1], KEYS[2]
            local function now()
              local time = redis.call('TIME')
              return time[1] * 1000 + math.floor(time[2] / 1000)
            end
            local function renew(ttl)
              redis.call('PEXPIRE', slot, ttl)
              redis.call('ZADD', active, now() + ttl, slot)
              redis.call('PEXPIRE', active, tonumber(ARGV[6]) * 2)
            end
            local function clear()
              redis.call('DEL', slot)
              redis.call('ZREM', active, slot)
            end
            if op == 'enqueue' then
              redis.call('ZREMRANGEBYSCORE', active, '-inf', now())
              if redis.call('EXISTS', slot) == 1 or redis.call('ZCARD', active) >= tonumber(ARGV[7]) then
                return {'busy'}
              end
              redis.call('HSET', slot, 'id', id, 'owner', owner, 'state', 'queued', 'payload', data)
              renew(tonumber(ARGV[5]))
              return {'ok'}
            end
            if op == 'invalidate' then
              clear()
              return {'ok'}
            end
            local work = redis.call('HMGET', slot, 'id', 'owner', 'state')
            if not work[1] or work[2] ~= owner or (op ~= 'claim' and work[1] ~= id) then
              return {'missing'}
            end
            if op == 'claim' and work[3] == 'queued' then
              local payload = redis.call('HGET', slot, 'payload')
              redis.call('HDEL', slot, 'payload')
              redis.call('HSET', slot, 'state', 'claimed')
              renew(tonumber(ARGV[6]))
              return {'ok', work[1], payload}
            end
            if op == 'expects' and work[3] == 'claimed' then return {'ok'} end
            if op == 'complete' and work[3] == 'claimed' then
              redis.call('HSET', slot, 'state', 'done', 'result', data)
              return {'ok'}
            end
            if op == 'take' then
              if work[3] ~= 'done' then return {'pending'} end
              local result = redis.call('HGET', slot, 'result')
              clear()
              return {'ok', result}
            end
            if op == 'cancel' and work[3] ~= 'claimed' then clear() end
            return {'missing'}
            """, List.class);

    private final StringRedisTemplate redis;
    private final Duration wait;

    RuntimeFileRequests(StringRedisTemplate redis, Duration wait) {
        this.redis = redis;
        this.wait = wait;
    }

    Work enqueue(RuntimeConnectionService.FileRuntime runtime, byte[] request) throws FileFailure {
        var work = new Work(runtime, UUID.randomUUID());
        try {
            if (!ok(run("enqueue", runtime, work.id(), new String(request, StandardCharsets.UTF_8)))) {
                throw unavailable("文件运行时正在处理请求");
            }
            return work;
        } catch (DataAccessException failed) {
            throw unavailable("文件任务协调服务不可用");
        }
    }

    byte[] await(Work work) throws FileFailure {
        long deadline = System.nanoTime() + wait.toNanos();
        try {
            while (System.nanoTime() - deadline < 0) {
                List<?> reply = run("take", work.runtime(), work.id(), "");
                if (ok(reply)) return Base64.getDecoder().decode((String) reply.get(1));
                if (!"pending".equals(reply.getFirst())) throw unavailable("文件运行时请求已失效");
                Thread.sleep(100);
            }
            throw unavailable("文件请求已超时，请核对文件状态后再试");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable("文件请求已中断，请核对文件状态后再试");
        } catch (DataAccessException failed) {
            throw unavailable("文件任务协调服务不可用");
        } finally {
            try {
                run("cancel", work.runtime(), work.id(), "");
            } catch (DataAccessException ignored) {
                // Redis expires abandoned requests even if the caller loses its connection.
            }
        }
    }

    Claim claim(RuntimeConnectionService.FileRuntime runtime) {
        List<?> reply = transport("claim", runtime, null, "");
        return ok(reply) ? new Claim(UUID.fromString((String) reply.get(1)),
                ((String) reply.get(2)).getBytes(StandardCharsets.UTF_8)) : null;
    }

    boolean expects(RuntimeConnectionService.FileRuntime runtime, UUID id) {
        return ok(transport("expects", runtime, id, ""));
    }

    boolean complete(RuntimeConnectionService.FileRuntime runtime, UUID id, byte[] response) {
        return ok(transport("complete", runtime, id, Base64.getEncoder().encodeToString(response)));
    }

    void invalidate(String runtimeId) {
        transport("invalidate", new RuntimeConnectionService.FileRuntime(runtimeId, "", ""), null, "");
    }

    private List<?> transport(String op, RuntimeConnectionService.FileRuntime runtime, UUID id, String data) {
        try {
            return run(op, runtime, id, data);
        } catch (DataAccessException failed) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "文件任务协调服务不可用");
        }
    }

    private List<?> run(String op, RuntimeConnectionService.FileRuntime runtime, UUID id, String data) {
        var keys = List.of(PREFIX + "runtime:" + runtime.id(), PREFIX + "active");
        var result = redis.execute(TRANSITION, keys, op, id == null ? "" : id.toString(),
                runtime.enterpriseId() + "/" + runtime.credentialHash(), data,
                Long.toString(wait.toMillis()), Long.toString(CLAIMED_LEASE.toMillis()), Integer.toString(MAX_PENDING));
        if (result == null || result.isEmpty()) throw new IllegalStateException("Missing Redis file request result");
        return result;
    }

    private static boolean ok(List<?> reply) {
        return "ok".equals(reply.getFirst());
    }

    private static FileFailure unavailable(String message) {
        return new FileFailure(ErrorCode.RUNTIME_UNAVAILABLE, message);
    }

    record Claim(UUID id, byte[] payload) {}
    record Work(RuntimeConnectionService.FileRuntime runtime, UUID id) {}
}
