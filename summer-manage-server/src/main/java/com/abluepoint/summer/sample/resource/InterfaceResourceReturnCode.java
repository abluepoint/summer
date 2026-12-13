package com.abluepoint.summer.sample.resource;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;

public enum InterfaceResourceReturnCode implements ReturnCode {
    REVISION_NOT_FOUND(31401, "SUMMER_RESOURCE_REVISION_NOT_FOUND", "Interface resource revision was not found", ErrorCategory.NOT_FOUND),
    HISTORY_INVALID(11402, "SUMMER_RESOURCE_HISTORY_INVALID", "Invalid interface resource history request", ErrorCategory.INVALID_ARGUMENT),
    PAGE_INVALID(11403, "SUMMER_RESOURCE_PAGE_INVALID", "Invalid interface resource page", ErrorCategory.INVALID_ARGUMENT);

    private final int code;
    private final String messageKey;
    private final String defaultMessage;
    private final ErrorCategory category;
    InterfaceResourceReturnCode(int code, String messageKey, String defaultMessage, ErrorCategory category) {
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
