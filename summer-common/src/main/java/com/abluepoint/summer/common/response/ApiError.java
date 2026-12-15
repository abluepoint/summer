package com.abluepoint.summer.common.response;

import com.abluepoint.summer.common.error.RecoveryAction;
import com.abluepoint.summer.common.error.ReturnCode;
import com.abluepoint.summer.common.message.MessageResolver;
import com.fasterxml.jackson.annotation.JsonIgnore;

import java.util.List;
import java.util.Locale;

public record ApiError(int code, String message, List<FieldViolation> violations, @JsonIgnore Source source,
                       RecoveryAction recoveryAction, @JsonIgnore String messageKey) {

    public ApiError(int code, String message, List<FieldViolation> violations, Source source, RecoveryAction recoveryAction) {
        this(code, message, violations, source, recoveryAction, source == null ? null : source.returnCode().messageKey());
    }

    public ApiError(int code, String message, List<FieldViolation> violations, Source source) {
        this(code, message, violations, source, source == null ? RecoveryAction.NONE : source.returnCode().recoveryAction());
    }

    public ApiError(int code, String message, List<FieldViolation> violations) {
        this(code, message, violations, null);
    }

    public ApiError {
        if (code <= ReturnCode.SUCCESS || code > 49999) {
            throw new IllegalArgumentException("Return code must be between 10001 and 49999");
        }
        if (source != null && source.returnCode().code() != code) {
            throw new IllegalArgumentException("Inconsistent return code");
        }
        if (recoveryAction == null) recoveryAction = RecoveryAction.NONE;
        violations = violations == null ? List.of() : List.copyOf(violations);
    }

    static ApiError from(ReturnCode code, String message, List<FieldViolation> violations, Object[] arguments) {
        ReturnCode.requireValid(code);
        return new ApiError(code.code(), message == null ? code.defaultMessage() : message, violations,
                new Source(code, message != null, arguments));
    }

    /** Resolve once at the transport boundary, then discard the internal arguments. */
    public ApiError resolve(MessageResolver resolver, Locale locale) {
        if (source == null) return this;
        String text = source.literal ? message : resolver.resolve(source.returnCode, source.arguments.clone(), locale);
        return new ApiError(code, text, violations, null, recoveryAction, messageKey);
    }

    /** Retains the exact enum for per-application status policies. Never part of the response JSON. */
    public static final class Source {
        private final ReturnCode returnCode;
        private final boolean literal;
        private final Object[] arguments;

        private Source(ReturnCode returnCode, boolean literal, Object[] arguments) {
            this.returnCode = returnCode;
            this.literal = literal;
            this.arguments = arguments.clone();
        }

        public ReturnCode returnCode() {
            return returnCode;
        }
    }

    public record FieldViolation(String field, String message) {
    }
}
