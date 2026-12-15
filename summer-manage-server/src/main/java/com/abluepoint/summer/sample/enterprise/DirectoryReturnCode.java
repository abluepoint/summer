package com.abluepoint.summer.sample.enterprise;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;

/** Stable legacy failures shared by enterprise directory operations. */
public enum DirectoryReturnCode implements ReturnCode {
    ENTERPRISE_INVALID(10801, "SUMMER_ENTERPRISE_INVALID", "Invalid enterprise", ErrorCategory.INVALID_ARGUMENT),
    ENTERPRISE_CONFLICT(30802, "SUMMER_ENTERPRISE_CONFLICT", "Enterprise conflict", ErrorCategory.CONFLICT),
    REQUEST_REJECTED(10803, "SUMMER_DIRECTORY_REQUEST_REJECTED", "Directory request rejected", ErrorCategory.INVALID_ARGUMENT),
    ENTERPRISE_NOT_FOUND(30804, "SUMMER_ENTERPRISE_NOT_FOUND", "Enterprise not found", ErrorCategory.NOT_FOUND),
    INVALID_ENTERPRISE_ACTION(10805, "SUMMER_INVALID_ENTERPRISE_ACTION", "Invalid enterprise action", ErrorCategory.INVALID_ARGUMENT),
    @Deprecated
    IDEMPOTENCY_CONFLICT(CommonReturnCode.IDEMPOTENCY_CONFLICT.code(), CommonReturnCode.IDEMPOTENCY_CONFLICT.messageKey(),
            CommonReturnCode.IDEMPOTENCY_CONFLICT.defaultMessage(), CommonReturnCode.IDEMPOTENCY_CONFLICT.category()),
    INVALID_REVIEW(10807, "SUMMER_INVALID_REVIEW", "Invalid enterprise review", ErrorCategory.INVALID_ARGUMENT);

    private final int code;
    private final String messageKey;
    private final String defaultMessage;
    private final ErrorCategory category;
    DirectoryReturnCode(int code, String messageKey, String defaultMessage, ErrorCategory category) {
        this.code = code;
        this.messageKey = messageKey; this.defaultMessage = defaultMessage; this.category = category;
    }
    public int code() { return code; }
    public String messageKey() { return messageKey; }
    public String defaultMessage() { return defaultMessage; }
    public ErrorCategory category() { return category; }
}
