package com.abluepoint.summer.plugin.spi;

import java.util.Map;
import java.util.function.IntConsumer;

/** One synchronous, platform attempt. Do not retain the callback or start detached work. */
@FunctionalInterface
public interface PluginTask {
    void execute(Context context);

    /** Deduplicate business writes by task and idempotency key, including retries and recovery. */
    record Context(String taskId, String typeId, String idempotencyKey,
                   Map<String, Object> parameters, IntConsumer progress) {
        public Context {
            parameters = Map.copyOf(parameters);
        }
        @Override public String toString() { return "Plugin task (redacted)"; }
    }
}
