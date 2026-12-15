package com.abluepoint.summer.mvc.error;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.RecoveryAction;
import com.abluepoint.summer.common.error.ReturnCode;

public enum MvcReturnCode implements ReturnCode {
    REQUEST_BODY_TOO_LARGE(10001, "Request body too large"),
    METHOD_NOT_ALLOWED(10002, "Method not allowed"),
    UNSUPPORTED_MEDIA_TYPE(10004, "Unsupported media type"),
    TOO_MANY_REQUESTS(30004, "Too many requests"),
    BAD_GATEWAY(40001, "Invalid upstream response"),
    SERVICE_UNAVAILABLE(40002, "Service unavailable");

    private final int code;
    private final String defaultMessage;

    MvcReturnCode(int code, String defaultMessage) {
        this.code = code;
        this.defaultMessage = defaultMessage;
    }

    public int code() { return code; }
    public String messageKey() { return "SUMMER_" + name(); }
    public String defaultMessage() { return defaultMessage; }
    public ErrorCategory category() {
        return switch (this) {
            case TOO_MANY_REQUESTS -> ErrorCategory.CONFLICT;
            case SERVICE_UNAVAILABLE, BAD_GATEWAY -> ErrorCategory.INTERNAL_ERROR;
            default -> ErrorCategory.INVALID_ARGUMENT;
        };
    }

    public RecoveryAction recoveryAction() {
        return switch (this) {
            case TOO_MANY_REQUESTS, BAD_GATEWAY, SERVICE_UNAVAILABLE -> RecoveryAction.RETRY_LATER;
            default -> ReturnCode.super.recoveryAction();
        };
    }

    /** Fallback only for an HTTP error without a typed application failure. */
    public static ReturnCode forStatus(int status) {
        return switch (status) {
            case 401 -> CommonReturnCode.UNAUTHORIZED;
            case 403 -> CommonReturnCode.FORBIDDEN;
            case 404 -> CommonReturnCode.NOT_FOUND;
            case 405 -> METHOD_NOT_ALLOWED;
            case 409, 412 -> CommonReturnCode.CONFLICT;
            case 413 -> REQUEST_BODY_TOO_LARGE;
            case 415 -> UNSUPPORTED_MEDIA_TYPE;
            case 429 -> TOO_MANY_REQUESTS;
            case 502 -> BAD_GATEWAY;
            case 503 -> SERVICE_UNAVAILABLE;
            default -> status >= 500 ? CommonReturnCode.INTERNAL_ERROR : CommonReturnCode.INVALID_ARGUMENT;
        };
    }
}
