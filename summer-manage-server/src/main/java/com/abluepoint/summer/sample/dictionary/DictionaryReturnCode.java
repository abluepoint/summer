package com.abluepoint.summer.sample.dictionary;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.RecoveryAction;
import com.abluepoint.summer.common.error.ReturnCode;

enum DictionaryReturnCode implements ReturnCode {
    INVALID(11601, "SUMMER_DICTIONARY_INVALID", "The dictionary request is invalid", ErrorCategory.INVALID_ARGUMENT),
    CONFLICT(31602, "SUMMER_DICTIONARY_CONFLICT", "The dictionary request conflicts with current state", ErrorCategory.CONFLICT),
    VERSION_CONFLICT(31603, "SUMMER_DICTIONARY_VERSION_CONFLICT", "The dictionary version is stale", ErrorCategory.CONFLICT),
    INVALID_STATE(31604, "SUMMER_DICTIONARY_INVALID_STATE", "The dictionary state transition is invalid", ErrorCategory.CONFLICT);

    private final int code;
    private final String messageKey;
    private final String message;
    private final ErrorCategory category;

    DictionaryReturnCode(int code, String messageKey, String message, ErrorCategory category) {
        this.code = code;
        this.messageKey = messageKey;
        this.message = message;
        this.category = category;
    }

    @Override public int code() { return code; }
    @Override public String messageKey() { return messageKey; }
    @Override public String defaultMessage() { return message; }
    @Override public ErrorCategory category() { return category; }

    @Override
    public RecoveryAction recoveryAction() {
        return this == VERSION_CONFLICT ? RecoveryAction.REFRESH : ReturnCode.super.recoveryAction();
    }
}
