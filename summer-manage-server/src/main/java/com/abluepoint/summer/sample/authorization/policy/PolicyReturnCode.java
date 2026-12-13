package com.abluepoint.summer.sample.authorization.policy;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;

public enum PolicyReturnCode implements ReturnCode {
    INVALID(10501, "SUMMER_POLICY_INVALID", "Policy request is invalid", ErrorCategory.INVALID_ARGUMENT),
    CONFLICT(30502, "SUMMER_POLICY_CONFLICT", "Policy conflicts with the request", ErrorCategory.CONFLICT);

    private final int code;
    private final String messageKey;
    private final String defaultMessage;
    private final ErrorCategory category;

    PolicyReturnCode(int code, String messageKey, String defaultMessage, ErrorCategory category) {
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
