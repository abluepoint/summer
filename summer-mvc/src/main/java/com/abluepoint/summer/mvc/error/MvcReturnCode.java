package com.abluepoint.summer.mvc.error;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;

public enum MvcReturnCode implements ReturnCode {
    REQUEST_BODY_TOO_LARGE(10001, "Request body too large"),
    METHOD_NOT_ALLOWED(10002, "Method not allowed");

    private final int code;
    private final String defaultMessage;

    MvcReturnCode(int code, String defaultMessage) {
        this.code = code;
        this.defaultMessage = defaultMessage;
    }

    public int code() { return code; }
    public String messageKey() { return "SUMMER_" + name(); }
    public String defaultMessage() { return defaultMessage; }
    public ErrorCategory category() { return ErrorCategory.INVALID_ARGUMENT; }
}
