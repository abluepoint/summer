package com.abluepoint.summer.sample.organization;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;

public enum OrganizationReturnCode implements ReturnCode {
    CONFLICT(30901, "SUMMER_ORGANIZATION_CONFLICT", "The organization mutation conflicts with current state", ErrorCategory.CONFLICT),
    INVALID(10902, "SUMMER_ORGANIZATION_INVALID", "The organization request is invalid", ErrorCategory.INVALID_ARGUMENT);

    private final int code;
    private final String messageKey;
    private final String defaultMessage;
    private final ErrorCategory category;

    OrganizationReturnCode(int code, String messageKey, String defaultMessage, ErrorCategory category) {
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
