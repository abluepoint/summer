package com.abluepoint.summer.sample.connection;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;
import com.abluepoint.summer.common.error.SummerException;

enum ConnectionError implements ReturnCode {
    INVALID(12701, ErrorCategory.INVALID_ARGUMENT),
    CONFLICT(32702, ErrorCategory.CONFLICT),
    NOT_FOUND(32703, ErrorCategory.NOT_FOUND),
    UNAUTHORIZED(22704, ErrorCategory.UNAUTHORIZED),
    UNAVAILABLE(42705, ErrorCategory.INTERNAL_ERROR);

    private final int code;
    private final ErrorCategory category;

    ConnectionError(int code, ErrorCategory category) {
        this.code = code;
        this.category = category;
    }

    public int code() { return code; }
    public String messageKey() { return "RATHOLE_" + name(); }
    public String defaultMessage() { return "Rathole " + name(); }
    public ErrorCategory category() { return category; }

    SummerException message(String text) { return SummerException.withMessage(this, text); }
}
