package com.abluepoint.summer.sample.auditledger;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;

/** Stable audit failures consumed by the ledger and its execution boundary. */
public enum AuditLedgerReturnCode implements ReturnCode {
    INVALID(12301, "IAM_AUDIT_INVALID", "Audit request is invalid", ErrorCategory.INVALID_ARGUMENT),
    CONFLICT(32302, "IAM_AUDIT_CONFLICT", "Audit state conflicts with the request", ErrorCategory.CONFLICT),
    @Deprecated
    IDEMPOTENCY_CONFLICT(CommonReturnCode.IDEMPOTENCY_CONFLICT.code(), CommonReturnCode.IDEMPOTENCY_CONFLICT.messageKey(),
            CommonReturnCode.IDEMPOTENCY_CONFLICT.defaultMessage(), CommonReturnCode.IDEMPOTENCY_CONFLICT.category()),
    EVENT_IMMUTABLE(32304, "IAM_AUDIT_EVENT_IMMUTABLE", "Event is immutable", ErrorCategory.CONFLICT),
    CONTRADICTORY_RECEIPT(32305, "IAM_AUDIT_CONTRADICTORY_RECEIPT", "Conflicting result digest", ErrorCategory.CONFLICT);

    private final int code;
    private final String messageKey;
    private final String defaultMessage;
    private final ErrorCategory category;

    AuditLedgerReturnCode(int code, String messageKey, String defaultMessage, ErrorCategory category) {
        this.code = code;
        this.messageKey = messageKey;
        this.defaultMessage = defaultMessage;
        this.category = category;
    }

    @Override public int code() { return code; }
    @Override public String messageKey() { return messageKey; }
    @Override public String defaultMessage() { return defaultMessage; }
    @Override public ErrorCategory category() { return category; }
}
