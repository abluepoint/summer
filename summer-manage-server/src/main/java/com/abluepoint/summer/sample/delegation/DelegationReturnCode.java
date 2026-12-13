package com.abluepoint.summer.sample.delegation;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;

public enum DelegationReturnCode implements ReturnCode {
    CONFLICT(31201, "SUMMER_DELEGATION_CONFLICT", "The delegation mutation conflicts with current state", ErrorCategory.CONFLICT),
    INVALID(11202, "SUMMER_DELEGATION_INVALID", "The delegation request is invalid", ErrorCategory.INVALID_ARGUMENT);

    private final int code;
    private final String messageKey;
    private final String defaultMessage;
    private final ErrorCategory category;

    DelegationReturnCode(int code, String messageKey, String defaultMessage, ErrorCategory category) {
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
