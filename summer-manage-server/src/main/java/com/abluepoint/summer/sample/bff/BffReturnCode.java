package com.abluepoint.summer.sample.bff;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;

enum BffReturnCode implements ReturnCode {
    SESSION_REQUIRED(22601, "BFF_SESSION_REQUIRED", "Product session is missing or expired", ErrorCategory.UNAUTHORIZED),
    ENTERPRISE_CONTEXT_DENIED(22602, "BFF_ENTERPRISE_CONTEXT_DENIED", "Enterprise context is not available in the Product Session", ErrorCategory.FORBIDDEN),
    MCP_REQUEST_INVALID(12603, "BFF_MCP_REQUEST_INVALID", "connectionId and tool are required", ErrorCategory.INVALID_ARGUMENT),
    AGENT_ID_FORBIDDEN(12604, "BFF_AGENT_ID_FORBIDDEN", "agentId is derived by the server and cannot be supplied by the browser", ErrorCategory.INVALID_ARGUMENT);

    private final int code;
    private final String messageKey;
    private final String defaultMessage;
    private final ErrorCategory category;

    BffReturnCode(int code, String messageKey, String defaultMessage, ErrorCategory category) {
        this.code = code;
        this.messageKey = messageKey;
        this.defaultMessage = defaultMessage;
        this.category = category;
    }

    @Override public int code() { return code; }
    @Override public String messageKey() { return messageKey; }
    @Override public String defaultMessage() { return defaultMessage; }
    @Override public ErrorCategory category() { return category; }
}
