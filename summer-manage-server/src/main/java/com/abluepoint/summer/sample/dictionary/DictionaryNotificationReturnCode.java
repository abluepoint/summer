package com.abluepoint.summer.sample.dictionary;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;

public enum DictionaryNotificationReturnCode implements ReturnCode {
    LAST_EVENT_ID(11701, "SUMMER_DICTIONARY_SSE_LAST_EVENT_ID", "Last-Event-ID must be a non-negative integer", ErrorCategory.INVALID_ARGUMENT);

    private final int code;
    private final String messageKey;
    private final String defaultMessage;
    private final ErrorCategory category;
    DictionaryNotificationReturnCode(int code, String messageKey, String defaultMessage, ErrorCategory category) {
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
