package com.abluepoint.summer.sample.authorization.domain.permission;

import com.abluepoint.summer.common.error.*;

public enum PermissionReturnCode implements ReturnCode {
    INVALID(10401, ErrorCategory.INVALID_ARGUMENT),
    NOT_FOUND(30402, ErrorCategory.NOT_FOUND),
    CONFLICT(30403, ErrorCategory.CONFLICT);
    private final int code;
    private final ErrorCategory category;

    PermissionReturnCode(int code, ErrorCategory category) {
        this.code = code;
        this.category = category;
    }

    public int code() { return code; }
    public String messageKey() {
        return "SAMPLE_PERMISSION_" + name();
    }

    public String defaultMessage() {
        return "Permission management request failed";
    }

    public ErrorCategory category() {
        return category;
    }
}
