package com.abluepoint.summer.sample.identity;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;

public enum IdentityReturnCode implements ReturnCode {
    USER_CONFLICT(30201, "SUMMER_USER_CONFLICT", "Username already exists", ErrorCategory.CONFLICT),
    SESSION_REFERENCE_INVALID(10202, "SUMMER_SESSION_REFERENCE_INVALID", "The session reference must be a 64-character hexadecimal value", ErrorCategory.INVALID_ARGUMENT),
    SESSION_NOT_FOUND(30203, "SUMMER_SESSION_NOT_FOUND", "The session was not found", ErrorCategory.NOT_FOUND),
    SESSION_REVOKED(20204, "SUMMER_SESSION_REVOKED", "The server session has been revoked", ErrorCategory.UNAUTHORIZED);

    private final int code;
    private final String messageKey;
    private final String defaultMessage;
    private final ErrorCategory category;

    IdentityReturnCode(int code, String messageKey, String defaultMessage, ErrorCategory category) {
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
