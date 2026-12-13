package com.abluepoint.summer.common.error;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

public class SummerException extends RuntimeException {

    private final ReturnCode returnCode;
    private final String explicitMessage;
    private final Object[] messageArguments;
    private final List<Violation> violations;

    public SummerException(ReturnCode returnCode, Object... messageArguments) {
        this(returnCode, null, messageArguments);
    }

    public SummerException(ReturnCode returnCode, Throwable cause, Object... messageArguments) {
        this(returnCode, null, cause, messageArguments, List.of());
    }

    public SummerException(ReturnCode returnCode, List<Violation> violations) {
        this(returnCode, null, null, new Object[0], violations);
    }

    /** Creates an error with a literal message; null resolves the message from the return code. */
    public static SummerException withMessage(ReturnCode returnCode, String message, Object... messageArguments) {
        return withMessage(returnCode, message, null, messageArguments);
    }

    public static SummerException withMessage(
            ReturnCode returnCode, String message, Throwable cause, Object... messageArguments) {
        return new SummerException(returnCode, message, cause, messageArguments, List.of());
    }

    /** Shared initialization for field-validation subclasses, including application return codes. */
    protected SummerException(ReturnCode returnCode, String message, Throwable cause,
                              Object[] messageArguments, List<Violation> violations) {
        super(message == null ? Objects.requireNonNull(returnCode, "returnCode").defaultMessage() : message, cause);
        this.returnCode = ReturnCode.requireValid(returnCode);
        this.explicitMessage = message;
        this.messageArguments = Arrays.copyOf(messageArguments, messageArguments.length);
        this.violations = List.copyOf(violations);
    }

    /** Null means absent; empty and blank strings are explicitly supplied messages. */
    public String explicitMessage() {
        return explicitMessage;
    }

    public ReturnCode returnCode() {
        return returnCode;
    }

    public Object[] messageArguments() {
        return Arrays.copyOf(messageArguments, messageArguments.length);
    }

    public List<Violation> violations() {
        return violations;
    }

    public record Violation(String field, String message) {
    }
}
