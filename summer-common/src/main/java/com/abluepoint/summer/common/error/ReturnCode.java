package com.abluepoint.summer.common.error;

import java.util.Objects;

/** Return code shared across Summer modules. */
public interface ReturnCode {

    /** Reserved for successful responses. Never valid as a failure. */
    int SUCCESS = 10000;

    default RecoveryAction recoveryAction() {
        return switch (category()) {
            case INVALID_ARGUMENT -> RecoveryAction.CORRECT_INPUT;
            case UNAUTHORIZED -> RecoveryAction.RELOGIN;
            case FORBIDDEN -> RecoveryAction.CONTACT_ADMIN;
            default -> RecoveryAction.NONE;
        };
    }

    /** Stable five-digit identifier in the range assigned to {@link #category()}. */
    int code();

    /** Locale lookup key. Implementations may retain existing translation keys. */
    default String messageKey() {
        return Integer.toString(code());
    }

    static ReturnCode requireValid(ReturnCode code) {
        Objects.requireNonNull(code, "returnCode");
        if (!code.category().accepts(code.code())) {
            throw new IllegalArgumentException("Return code " + code.code()
                    + " is outside the range for " + code.category());
        }
        return code;
    }

    String defaultMessage();

    ErrorCategory category();
}
