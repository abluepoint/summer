package com.abluepoint.summer.common.error;

public enum ErrorCategory {
    INVALID_ARGUMENT(10000),
    UNAUTHORIZED(20000),
    FORBIDDEN(20000),
    NOT_FOUND(30000),
    CONFLICT(30000),
    INTERNAL_ERROR(40000);

    private final int firstCode;

    ErrorCategory(int firstCode) {
        this.firstCode = firstCode;
    }

    public boolean accepts(int code) {
        return code > ReturnCode.SUCCESS && code >= firstCode && code < firstCode + 10000;
    }
}
