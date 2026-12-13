package com.abluepoint.summer.sample.physicalconnection;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;

enum PhysicalExecutionReturnCode implements ReturnCode {
    INVALID(12501, "SUMMER_EXECUTION_INVALID", "Execution request is invalid", ErrorCategory.INVALID_ARGUMENT),
    CONFLICT(32502, "SUMMER_EXECUTION_CONFLICT", "Execution conflicts with the request", ErrorCategory.CONFLICT);

    private final int code;
    private final String messageKey;
    private final String defaultMessage;
    private final ErrorCategory category;

    PhysicalExecutionReturnCode(int code, String messageKey, String defaultMessage, ErrorCategory category) {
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
