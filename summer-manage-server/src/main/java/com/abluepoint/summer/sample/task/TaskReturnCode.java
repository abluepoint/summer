package com.abluepoint.summer.sample.task;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;

enum TaskReturnCode implements ReturnCode {
    INVALID(11801, "SUMMER_TASK_INVALID", "Task request is invalid", ErrorCategory.INVALID_ARGUMENT),
    TYPE_UNTRUSTED(11802, "SUMMER_TASK_TYPE_UNTRUSTED", "Task type is not trusted", ErrorCategory.INVALID_ARGUMENT),
    CONFLICT(31803, "SUMMER_TASK_CONFLICT", "Task conflicts with the current state", ErrorCategory.CONFLICT),
    IDEMPOTENCY_CONFLICT(30002, "SUMMER_IDEMPOTENCY_CONFLICT", "Idempotency-Key was already used for another task trigger", ErrorCategory.CONFLICT),
    IDEMPOTENCY_REQUIRED(11805, "SUMMER_IDEMPOTENCY_REQUIRED", "Idempotency-Key is required", ErrorCategory.INVALID_ARGUMENT),
    SSE_LAST_EVENT_ID(11806, "SUMMER_TASK_SSE_LAST_EVENT_ID", "Last-Event-ID must be a non-negative integer", ErrorCategory.INVALID_ARGUMENT),
    TIMED_OUT(41807, "SAMPLE_TASK_TIMED_OUT", "Task execution timed out", ErrorCategory.INTERNAL_ERROR);

    private final int code;
    private final String messageKey;
    private final String message;
    private final ErrorCategory category;

    TaskReturnCode(int code, String messageKey, String message, ErrorCategory category) {
        this.code = code;
        this.messageKey = messageKey;
        this.message = message;
        this.category = category;
    }

    public int code() { return code; }
    public String messageKey() { return messageKey; }
    public String defaultMessage() { return message; }
    public ErrorCategory category() { return category; }
}
