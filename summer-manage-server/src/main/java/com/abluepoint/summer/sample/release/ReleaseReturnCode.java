package com.abluepoint.summer.sample.release;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;

/** Keeps the published application code independent of its HTTP transport policy. */
enum ReleaseReturnCode implements ReturnCode {
    INVALID;

    @Override public int code() { return 13201; }
    @Override public String messageKey() { return "IAM_RELEASE_INVALID"; }
    @Override public String defaultMessage() { return "The release request is invalid"; }
    @Override public ErrorCategory category() { return ErrorCategory.INVALID_ARGUMENT; }
}
