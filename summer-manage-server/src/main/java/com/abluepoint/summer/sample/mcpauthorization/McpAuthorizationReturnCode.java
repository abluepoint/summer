package com.abluepoint.summer.sample.mcpauthorization;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;

public enum McpAuthorizationReturnCode implements ReturnCode {
    INVALID(12401, "SUMMER_MCP_AUTH_INVALID", "Execution decision is invalid", ErrorCategory.INVALID_ARGUMENT),
    CONFLICT(32402, "SUMMER_MCP_AUTH_CONFLICT", "Execution permit conflicts with the request", ErrorCategory.CONFLICT);

    private final int code;
    private final String messageKey;
    private final String defaultMessage;
    private final ErrorCategory category;

    McpAuthorizationReturnCode(int code, String messageKey, String defaultMessage, ErrorCategory category) {
        this.code = code;
        this.messageKey = messageKey;
        this.defaultMessage = defaultMessage;
        this.category = category;
    }

    public int code() { return code; }
    public String messageKey() { return messageKey; }
    public String defaultMessage() { return defaultMessage; }
    public ErrorCategory category() { return category; }
}
