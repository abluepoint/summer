package com.abluepoint.summer.sample.runtimeconnection;

import com.abluepoint.summer.sample.development.ProjectFiles.ReturnCode;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Direct handoff for legacy standalone agents. No work survives the calling request. */
final class RuntimeFileRequests {
    private final Map<String, Call> active = new HashMap<>();
    // Standalone agents poll every second, including when their execution bridge is online.
    private final Cache<String, RuntimeConnectionService.FileRuntime> pollers = Caffeine.newBuilder()
            .maximumSize(1024).expireAfterWrite(Duration.ofSeconds(5)).build();
    private final Duration pickupTimeout;
    private final Duration resultTimeout;

    RuntimeFileRequests(Duration pickupTimeout, Duration resultTimeout) {
        this.pickupTimeout = pickupTimeout;
        this.resultTimeout = resultTimeout;
    }

    synchronized byte[] exchange(RuntimeConnectionService.FileRuntime runtime, byte[] request) throws IOException {
        var call = new Call(runtime, request);
        if (active.size() >= 8 || active.putIfAbsent(runtime.id(), call) != null)
            throw unavailable("文件运行时正在处理请求");
        try {
            long deadline = System.nanoTime() + pickupTimeout.toNanos();
            while (call.payload != null && active.get(runtime.id()) == call) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) throw unavailable("请在 Summer Client 中开启项目文件访问并确认连接在线");
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            }
            deadline = System.nanoTime() + resultTimeout.toNanos();
            while (call.result == null && active.get(runtime.id()) == call) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) throw unavailable("客户端未返回文件操作结果，请核对文件状态后再试");
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            }
            if (call.result == null) throw unavailable("运行时连接已变更，请重新连接");
            return call.result;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable("文件请求已中断，请核对文件状态后再试");
        } finally {
            active.remove(runtime.id(), call);
        }
    }

    boolean hasPoller(RuntimeConnectionService.FileRuntime runtime) {
        return runtime.equals(pollers.getIfPresent(runtime.id()));
    }

    synchronized Claim claim(RuntimeConnectionService.FileRuntime runtime) {
        pollers.put(runtime.id(), runtime);
        var call = active.get(runtime.id());
        if (call == null || !call.runtime.equals(runtime) || call.payload == null) return null;
        var claim = new Claim(call.id, call.payload);
        call.payload = null;
        notifyAll();
        return claim;
    }

    synchronized boolean expects(RuntimeConnectionService.FileRuntime runtime, UUID id) {
        var call = active.get(runtime.id());
        return call != null && call.runtime.equals(runtime) && call.payload == null
                && call.id.equals(id) && call.result == null;
    }

    synchronized boolean complete(RuntimeConnectionService.FileRuntime runtime, UUID id, byte[] response) {
        if (!expects(runtime, id)) return false;
        active.get(runtime.id()).result = response;
        notifyAll();
        return true;
    }

    synchronized void invalidate(String runtimeId) {
        pollers.invalidate(runtimeId);
        if (active.remove(runtimeId) != null) notifyAll();
    }

    private static IOException unavailable(String message) {
        return ReturnCode.RUNTIME_UNAVAILABLE.failure(message);
    }

    record Claim(UUID id, byte[] payload) {}

    private static final class Call {
        final RuntimeConnectionService.FileRuntime runtime;
        final UUID id = UUID.randomUUID();
        byte[] payload;
        byte[] result;

        Call(RuntimeConnectionService.FileRuntime runtime, byte[] payload) {
            this.runtime = runtime;
            this.payload = payload;
        }
    }
}
