package com.abluepoint.summer.sample.error;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class IdempotencyKeyTest {
    @Test void absentMalformedAndAlreadyUsedKeysHaveDifferentCodes() {
        for (String missing : new String[]{null, "", " "}) {
            var failure = assertThrows(SummerException.class, () -> IdempotencyKey.require(missing, 120));
            assertThat(failure.returnCode()).isEqualTo(CommonReturnCode.IDEMPOTENCY_REQUIRED);
        }
        for (int limit : new int[]{120, 128, 255}) {
            IdempotencyKey.require("a".repeat(limit), limit);
            var failure = assertThrows(SummerException.class, () -> IdempotencyKey.require("a".repeat(limit + 1), limit));
            assertThat(failure.returnCode()).isEqualTo(CommonReturnCode.INVALID_ARGUMENT);
            assertThat(failure.violations()).extracting(SummerException.Violation::field).containsExactly("Idempotency-Key");
        }
        assertThat(CommonReturnCode.IDEMPOTENCY_CONFLICT.code()).isEqualTo(30002);
        assertThat(CommonReturnCode.IDEMPOTENCY_IN_PROGRESS.code()).isEqualTo(30003);
    }
}
