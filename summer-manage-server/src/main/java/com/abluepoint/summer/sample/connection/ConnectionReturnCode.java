package com.abluepoint.summer.sample.connection;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;

enum ConnectionReturnCode implements ReturnCode {
    INVALID(12201, "SUMMER_CONNECTION_INVALID", "Connection request is invalid", ErrorCategory.INVALID_ARGUMENT),
    CONFLICT(32202, "SUMMER_CONNECTION_CONFLICT", "Connection conflicts with the request", ErrorCategory.CONFLICT),
    IDEMPOTENCY_CONFLICT(30002, "SUMMER_IDEMPOTENCY_CONFLICT", "Idempotency key reused", ErrorCategory.CONFLICT);

    private final int code;
    private final String messageKey;
    private final String defaultMessage;
    private final ErrorCategory category;

    ConnectionReturnCode(int code, String messageKey, String defaultMessage, ErrorCategory category) {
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
