package com.abluepoint.summer.sample.error;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;

/** Call after access checks, before the receipt lookup. Keep each endpoint's existing key limits. */
public final class IdempotencyKey {
    private IdempotencyKey() {}

    public static void require(String key) {
        if (key == null || key.isBlank()) throw new SummerException(CommonReturnCode.IDEMPOTENCY_REQUIRED);
    }

    public static void require(String key, int maxLength) {
        require(key);
        if (key.length() > maxLength) throw invalid();
    }

    public static SummerException invalid() {
        return new SummerException(CommonReturnCode.INVALID_ARGUMENT, java.util.List.of(
                new SummerException.Violation("Idempotency-Key", "Invalid key length or format")));
    }
}
