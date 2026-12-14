package com.abluepoint.summer.sample.systemparameter;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.RecoveryAction;
import com.abluepoint.summer.common.error.ReturnCode;

public enum SystemParameterReturnCode implements ReturnCode {
    INVALID(11501, "SUMMER_PARAMETER_INVALID", "System parameter validation failed", ErrorCategory.INVALID_ARGUMENT),
    CONFLICT(31502, "SUMMER_PARAMETER_CONFLICT", "System parameter key is already in use", ErrorCategory.CONFLICT),
    VERSION_CONFLICT(31503, "SUMMER_PARAMETER_VERSION_CONFLICT", "The system parameter was changed by another request", ErrorCategory.CONFLICT);

    private final int code;
    private final String messageKey;
    private final String defaultMessage;
    private final ErrorCategory category;
    SystemParameterReturnCode(int code, String messageKey, String defaultMessage, ErrorCategory category) {
        this.code = code;
        this.messageKey = messageKey;
        this.defaultMessage = defaultMessage;
        this.category = category;
    }
    public int code() { return code; }
    public String messageKey() { return messageKey; }
    public String defaultMessage() { return defaultMessage; }
    public ErrorCategory category() { return category; }

    @Override
    public RecoveryAction recoveryAction() {
        return this == VERSION_CONFLICT ? RecoveryAction.REFRESH : ReturnCode.super.recoveryAction();
    }
}
