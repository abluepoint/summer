package com.abluepoint.summer.common.response;

import com.abluepoint.summer.common.error.RecoveryAction;
import com.abluepoint.summer.common.error.ReturnCode;

/** Only stable, non-payload fields may cross the logging boundary. */
public record ResponseOutcome(int returnCode, String messageKey, RecoveryAction recoveryAction) {
    public static final String ATTRIBUTE = ResponseOutcome.class.getName();
    public static final ResponseOutcome SUCCESS = new ResponseOutcome(ReturnCode.SUCCESS, null, RecoveryAction.NONE);

    public static ResponseOutcome matching(Object attribute, boolean successful) {
        return attribute instanceof ResponseOutcome outcome
                && (outcome.returnCode() == ReturnCode.SUCCESS) == successful ? outcome : null;
    }

    public static ResponseOutcome of(ApiResponse<?> response) {
        if (response.success()) return SUCCESS;
        var error = response.error();
        return new ResponseOutcome(error.code(), error.messageKey(), error.recoveryAction());
    }
}
