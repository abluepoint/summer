package com.abluepoint.summer.sample.invitation;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;

/** Stable failures for invitation operations. */
public enum InvitationReturnCode implements ReturnCode {
    UNUSABLE(31101, "SUMMER_INVITATION_UNUSABLE", "Invitation is not usable", ErrorCategory.CONFLICT),
    CONTEXT_MISMATCH(31102, "SUMMER_INVITATION_CONTEXT_MISMATCH", "Invitation enterprise context does not match token", ErrorCategory.CONFLICT),
    INVALID(11103, "SUMMER_INVITATION_INVALID", "Invalid invitation", ErrorCategory.INVALID_ARGUMENT),
    JOIN_APPLICATION_CONFLICT(31104, "SUMMER_JOIN_APPLICATION_CONFLICT", "Join application cannot be changed in current state", ErrorCategory.CONFLICT);

    private final int code;
    private final String messageKey;
    private final String defaultMessage;
    private final ErrorCategory category;
    InvitationReturnCode(int code, String messageKey, String defaultMessage, ErrorCategory category) {
        this.code = code;
        this.messageKey = messageKey; this.defaultMessage = defaultMessage; this.category = category;
    }
    public int code() { return code; }
    public String messageKey() { return messageKey; }
    public String defaultMessage() { return defaultMessage; }
    public ErrorCategory category() { return category; }
}
