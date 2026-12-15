package com.abluepoint.summer.sample.authorization;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;

public enum AuthorizationReturnCode implements ReturnCode {
    INVALID(10301, "SUMMER_AUTHORIZATION_INVALID", "Authorization request is invalid", ErrorCategory.INVALID_ARGUMENT),
    CONFLICT(30302, "SUMMER_AUTHORIZATION_CONFLICT", "Authorization resource conflicts with the request", ErrorCategory.CONFLICT),
    @Deprecated
    IDEMPOTENCY_CONFLICT(CommonReturnCode.IDEMPOTENCY_CONFLICT.code(), CommonReturnCode.IDEMPOTENCY_CONFLICT.messageKey(),
            CommonReturnCode.IDEMPOTENCY_CONFLICT.defaultMessage(), CommonReturnCode.IDEMPOTENCY_CONFLICT.category());

    private final int code;
    private final String messageKey;
    private final String defaultMessage;
    private final ErrorCategory category;

    AuthorizationReturnCode(int code, String messageKey, String defaultMessage, ErrorCategory category) {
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
