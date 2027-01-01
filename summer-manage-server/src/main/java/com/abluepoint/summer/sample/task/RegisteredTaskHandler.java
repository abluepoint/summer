package com.abluepoint.summer.sample.task;

import java.util.Map;
import java.util.function.IntConsumer;

/**
 * Application-owned task implementation, registered as a Spring bean.
 * The scheduler supplies _summerTaskId and _summerTaskIdempotencyKey.
 * The business handler
 * must atomically deduplicate its side effect using that key and task ID.
 */
public interface RegisteredTaskHandler {
    String taskType();
    void execute(Map<String, Object> parameters, IntConsumer progress);
}
