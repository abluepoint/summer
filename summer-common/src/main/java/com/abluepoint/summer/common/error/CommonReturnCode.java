package com.abluepoint.summer.common.error;

public enum CommonReturnCode implements ReturnCode {
    INVALID_ARGUMENT(10000, "SUMMER_INVALID_ARGUMENT", "The request is invalid", ErrorCategory.INVALID_ARGUMENT),
    UNAUTHORIZED(20000, "SUMMER_UNAUTHORIZED", "Authentication is required", ErrorCategory.UNAUTHORIZED),
    FORBIDDEN(20001, "SUMMER_FORBIDDEN", "Access is denied", ErrorCategory.FORBIDDEN),
    NOT_FOUND(30000, "SUMMER_NOT_FOUND", "The requested resource was not found", ErrorCategory.NOT_FOUND),
    CONFLICT(30001, "SUMMER_CONFLICT", "The request conflicts with current state", ErrorCategory.CONFLICT),
    INTERNAL_ERROR(40000, "SUMMER_INTERNAL_ERROR", "An unexpected error occurred", ErrorCategory.INTERNAL_ERROR);

    private final int code;
    private final String messageKey;
    private final String defaultMessage;
    private final ErrorCategory category;

    CommonReturnCode(int code, String messageKey, String defaultMessage, ErrorCategory category) {
        this.code = code;
        this.messageKey = messageKey;
        this.defaultMessage = defaultMessage;
        this.category = category;
    }

    @Override
    public int code() {
        return code;
    }

    @Override
    public String messageKey() {
        return messageKey;
    }

    @Override
    public String defaultMessage() {
        return defaultMessage;
    }

    @Override
    public ErrorCategory category() {
        return category;
    }
}
