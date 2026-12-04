package com.abluepoint.summer.sample.connection;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ErrorCode;
import com.abluepoint.summer.common.error.SummerException;

enum ConnectionError implements ErrorCode {
    INVALID(ErrorCategory.INVALID_ARGUMENT),
    CONFLICT(ErrorCategory.CONFLICT),
    NOT_FOUND(ErrorCategory.NOT_FOUND),
    UNAUTHORIZED(ErrorCategory.UNAUTHORIZED),
    UNAVAILABLE(ErrorCategory.INTERNAL_ERROR);

    private final ErrorCategory category;

    ConnectionError(ErrorCategory category) {
        this.category = category;
    }

    public String code() { return "RATHOLE_" + name(); }
    public String defaultMessage() { return "Rathole " + name(); }
    public ErrorCategory category() { return category; }

    SummerException message(String text) { return SummerException.withMessage(this, text); }
}
