package com.abluepoint.summer.sample.application;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;

enum ApplicationReturnCode implements ReturnCode {
    INVALID(10701, "SUMMER_APPLICATION_INVALID", "Application request is invalid", ErrorCategory.INVALID_ARGUMENT),
    CONFLICT(30702, "SUMMER_APPLICATION_CONFLICT", "Application conflicts with the request", ErrorCategory.CONFLICT),
    IDEMPOTENCY_CONFLICT(30002, "SUMMER_IDEMPOTENCY_CONFLICT", "Idempotency key reused", ErrorCategory.CONFLICT);

    private final int code;
    private final String messageKey;
    private final String defaultMessage;
    private final ErrorCategory category;

    ApplicationReturnCode(int code, String messageKey, String defaultMessage, ErrorCategory category) {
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
