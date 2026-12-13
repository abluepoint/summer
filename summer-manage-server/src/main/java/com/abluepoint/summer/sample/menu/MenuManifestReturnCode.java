package com.abluepoint.summer.sample.menu;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;

public enum MenuManifestReturnCode implements ReturnCode {
    INVALID(11301, "SUMMER_MENU_MANIFEST_INVALID", "Menu manifest is invalid", ErrorCategory.INVALID_ARGUMENT),
    CONFLICT(31302, "SUMMER_MENU_MANIFEST_CONFLICT", "Menu manifest conflicts with the request", ErrorCategory.CONFLICT);

    private final int code;
    private final String messageKey;
    private final String defaultMessage;
    private final ErrorCategory category;

    MenuManifestReturnCode(int code, String messageKey, String defaultMessage, ErrorCategory category) {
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
