package com.abluepoint.summer.sample.realtime;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;

public enum RealtimeReturnCode implements ReturnCode {
    INVALID(11901, "SUMMER_MESSAGE_INVALID", "Message is invalid", ErrorCategory.INVALID_ARGUMENT),
    CURSOR_INVALID(11902, "SUMMER_MESSAGE_CURSOR_INVALID", "Message cursor must be a non-negative integer", ErrorCategory.INVALID_ARGUMENT),
    CONNECTION_LIMIT(31903, "SAMPLE_REALTIME_CONNECTION_LIMIT", "connection limit", ErrorCategory.CONFLICT);

    private final int code;
    private final String messageKey;
    private final String defaultMessage;
    private final ErrorCategory category;

    RealtimeReturnCode(int code, String messageKey, String defaultMessage, ErrorCategory category) {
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
