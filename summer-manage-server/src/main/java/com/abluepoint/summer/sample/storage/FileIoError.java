package com.abluepoint.summer.sample.storage;

import com.abluepoint.summer.common.error.ErrorCode;
import com.abluepoint.summer.common.error.SummerException;
import java.io.IOException;

/** Carries an application error through file APIs which promise checked I/O failures. */
public interface FileIoError extends ErrorCode {
    default IOException failure(String message) {
        return new IOException(message, SummerException.withMessage(this, message));
    }

    static ErrorCode reason(IOException failure) {
        return failure.getCause() instanceof SummerException application ? application.errorCode() : null;
    }
}
