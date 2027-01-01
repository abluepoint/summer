package com.abluepoint.summer.sample.task;

import java.time.Instant;
import java.util.List;
import java.util.Map;

record TaskCreateRequest(String name, String taskType, String cronExpression,
                         Map<String, Object> parameters, Integer maxRetries, Long timeoutMs) {
    TaskCreateRequest(String name, String taskType, String cronExpression, Map<String, Object> parameters, Integer maxRetries) {
        this(name, taskType, cronExpression, parameters, maxRetries, 30_000L);
    }
}
record TaskUpdateRequest(String name, String cronExpression, Map<String, Object> parameters,
                         Integer maxRetries, Long timeoutMs) {
    TaskUpdateRequest(String name, String cronExpression, Map<String, Object> parameters, Integer maxRetries) {
        this(name, cronExpression, parameters, maxRetries, null);
    }
}
record TaskView(String taskId, String name, String taskType,
                String cronExpression, Map<String, Object> parameters, int maxRetries,
                long timeoutMs, String status, long version, Instant createdAt, Instant updatedAt, String businessCode,
                String typeName, String pluginName, boolean available, Instant nextRunAt,
                List<TaskRunSummary> recentRuns) {}
record TaskRunSummary(String status, Instant startedAt, Instant finishedAt, String failureCode) {}
record TaskExecutionView(String executionId, String taskId,
                         String fireInstanceId, String status, int attempt,
                         Instant startedAt, Instant finishedAt, String failureCode,
                         String idempotencyKey, boolean recovered, List<TaskAttemptView> attempts, String businessCode) {}
record TaskExecutionPage(List<TaskExecutionView> items, long totalElements) {}
record TrustedTaskTypeView(String taskType, String name, String description, String pluginId, String pluginName,
                           String version, List<com.abluepoint.summer.plugin.api.PluginTaskDefinition.Parameter> parameters) {}
record TaskAttemptView(int attempt, String status, Instant startedAt, Instant finishedAt,
                       String failureCode, String nodeId) {}
