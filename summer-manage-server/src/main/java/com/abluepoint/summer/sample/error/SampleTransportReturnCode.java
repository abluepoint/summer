package com.abluepoint.summer.sample.error;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.RecoveryAction;
import com.abluepoint.summer.common.error.ReturnCode;

/** Application failures with specific HTTP status mappings. */
public enum SampleTransportReturnCode implements ReturnCode {
    AGENT_RESOURCE_MISSING(30112, "AGENT_RESOURCE_MISSING", "Execution resource no longer exists", ErrorCategory.NOT_FOUND),
    AGENT_EXECUTION_CONFLICT(30113, "AGENT_EXECUTION_CONFLICT", "Execution state conflicts with this request", ErrorCategory.CONFLICT),
    AGENT_EXECUTION_BUSY(30114, "AGENT_EXECUTION_BUSY", "Execution is already in progress", ErrorCategory.CONFLICT),
    AGENT_RUNTIME_OFFLINE(40112, "AGENT_RUNTIME_OFFLINE", "Execution runtime is offline", ErrorCategory.INTERNAL_ERROR),
    /** Reserved for readers of older servers. */
    @Deprecated
    AGENT_EXECUTION_REJECTED(10101, "AGENT_EXECUTION_REJECTED", "Execution request rejected", ErrorCategory.INVALID_ARGUMENT),
    PERMISSION_STALE(30102, "SAMPLE_PERMISSION_STALE", "The permission resource has changed", ErrorCategory.CONFLICT),
    PERMISSION_CONDITION_REQUIRED(10103, "SAMPLE_PERMISSION_CONDITION_REQUIRED", "If-Match is required", ErrorCategory.INVALID_ARGUMENT),
    PRECONDITION_FAILED(30104, "SUMMER_PRECONDITION_FAILED", "The resource has changed", ErrorCategory.CONFLICT),
    OAUTH_CLIENT_VERSION_CONFLICT(30105, "SUMMER_OAUTH_CLIENT_VERSION_CONFLICT", "Client version has changed; reload before retrying", ErrorCategory.CONFLICT),
    BFF_UNAVAILABLE(40106, "BFF_SUMMER_UNAVAILABLE", "Summer MCP adapter is not configured", ErrorCategory.INTERNAL_ERROR),
    BFF_UPSTREAM_ERROR(40107, "BFF_MCP_UPSTREAM_ERROR", "MCP execution is temporarily unavailable", ErrorCategory.INTERNAL_ERROR),
    SESSION_STORE_UNAVAILABLE(40108, "SUMMER_SESSION_STORE_UNAVAILABLE", "Shared session storage is unavailable", ErrorCategory.INTERNAL_ERROR),
    DEPENDENCY_UNAVAILABLE(40109, "SUMMER_DEPENDENCY_UNAVAILABLE", "The dependency is unavailable and no safe fallback is available", ErrorCategory.INTERNAL_ERROR),
    DICTIONARY_SSE_LIMIT(30110, "SUMMER_DICTIONARY_SSE_LIMIT", "Too many dictionary notification connections", ErrorCategory.CONFLICT),
    TASK_SSE_LIMIT(30111, "SUMMER_TASK_SSE_LIMIT", "Too many task progress connections", ErrorCategory.CONFLICT);

    private final int code;
    private final String messageKey;
    private final String defaultMessage;
    private final ErrorCategory category;

    SampleTransportReturnCode(int code, String messageKey, String defaultMessage, ErrorCategory category) {
        this.code = code;
        this.messageKey = messageKey;
        this.defaultMessage = defaultMessage;
        this.category = category;
    }

    public int code() { return code; }
    public String messageKey() { return messageKey; }
    public String defaultMessage() { return defaultMessage; }
    public ErrorCategory category() { return category; }

    @Override
    public RecoveryAction recoveryAction() {
        return switch (this) {
            case AGENT_RESOURCE_MISSING, PERMISSION_STALE, PRECONDITION_FAILED, OAUTH_CLIENT_VERSION_CONFLICT -> RecoveryAction.REFRESH;
            case AGENT_RUNTIME_OFFLINE, SESSION_STORE_UNAVAILABLE, DEPENDENCY_UNAVAILABLE, BFF_UPSTREAM_ERROR,
                    DICTIONARY_SSE_LIMIT, TASK_SSE_LIMIT -> RecoveryAction.RETRY_LATER;
            case AGENT_EXECUTION_REJECTED -> RecoveryAction.NONE;
            default -> ReturnCode.super.recoveryAction();
        };
    }
}
