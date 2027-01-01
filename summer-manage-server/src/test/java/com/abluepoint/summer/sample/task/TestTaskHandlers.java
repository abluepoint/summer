package com.abluepoint.summer.sample.task;

import java.util.Map;
import java.util.function.IntConsumer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Deterministic handlers belong only to the test application. */
@Configuration(proxyBeanMethods = false)
class TestTaskHandlers {
    private static final Map<String, Handler> FIXTURES = Map.of(
            "system.noop", (parameters, progress) -> { },
            "system.fail", (parameters, progress) -> { throw new IllegalStateException("task handler failed"); },
            "system.sleep", (parameters, progress) -> {
                Object millis = parameters.get("millis");
                long duration = millis instanceof Number n ? n.longValue() : 60_000L;
                if (duration < 0) throw new IllegalArgumentException("Task duration must be non-negative");
                long remaining = duration;
                while (remaining > 0) {
                    long interval = Math.min(1000, remaining);
                    try { Thread.sleep(interval); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return; }
                    remaining -= interval;
                    progress.accept((int) (100.0 * (duration - remaining) / duration));
                }
            }
    );

    @FunctionalInterface interface Handler { void execute(Map<String, Object> parameters, IntConsumer progress); }

    static RegisteredTaskHandler fixture(String type) {
        return new RegisteredTaskHandler() {
            public String taskType() { return type; }
            public void execute(Map<String, Object> parameters, IntConsumer progress) {
                FIXTURES.get(type).execute(parameters, progress);
            }
        };
    }

    @Bean RegisteredTaskHandler noopTask() { return fixture("system.noop"); }
    @Bean RegisteredTaskHandler failureTask() { return fixture("system.fail"); }
    @Bean RegisteredTaskHandler sleepTask() { return fixture("system.sleep"); }
}
