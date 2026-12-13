package com.abluepoint.summer.mvc.validate;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.ReturnCode;
import com.abluepoint.summer.common.error.SummerException;

import java.util.List;

/** A field-level failure using the shared error information and violation model. */
public final class FieldValidationException extends SummerException {

    /** A controller may retain its domain error contract while keeping the full list of field violations. */
    public interface Mapper {
        FieldValidationException mapFieldFailure(String action, FieldValidationException failure);
    }

    public FieldValidationException(List<SummerException.Violation> violations) {
        this(CommonReturnCode.INVALID_ARGUMENT, violations);
    }

    public FieldValidationException(ReturnCode returnCode, List<SummerException.Violation> violations) {
        this(returnCode, violations, null, null);
    }

    /** A null message uses the return code to resolve the text. Non-null messages are literal. */
    public FieldValidationException(
            ReturnCode returnCode, List<SummerException.Violation> violations,
            String message, Throwable cause, Object... messageArguments
    ) {
        super(returnCode, message, cause, messageArguments, violations);
    }
}
