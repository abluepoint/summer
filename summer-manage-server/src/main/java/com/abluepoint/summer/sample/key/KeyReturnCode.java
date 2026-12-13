package com.abluepoint.summer.sample.key;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;

/** Existing key-management and deployment-reference diagnostics. */
public enum KeyReturnCode implements ReturnCode {
    ROTATION_INVALID(12001, "SUMMER_KEY_ROTATION_INVALID", "Key rotation request is invalid", ErrorCategory.INVALID_ARGUMENT),
    REFERENCE_INVALID(12002, "SUMMER_KEY_REFERENCE_INVALID", "Signing key reference is invalid", ErrorCategory.INVALID_ARGUMENT),
    REFERENCE_UNAVAILABLE(42003, "SUMMER_KEY_REFERENCE_UNAVAILABLE", "Signing key reference is unavailable", ErrorCategory.INTERNAL_ERROR);

    private final int code;
    private final String messageKey;
    private final String defaultMessage;
    private final ErrorCategory category;

    KeyReturnCode(int code, String messageKey, String defaultMessage, ErrorCategory category) {
        this.code = code;
        this.messageKey = messageKey;
        this.defaultMessage = defaultMessage;
        this.category = category;
    }

    @Override public int code() { return code; }
    @Override public String messageKey() { return messageKey; }
    @Override public String defaultMessage() { return defaultMessage; }
    @Override public ErrorCategory category() { return category; }
}
