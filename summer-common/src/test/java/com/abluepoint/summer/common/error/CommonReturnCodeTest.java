package com.abluepoint.summer.common.error;

import com.abluepoint.summer.common.response.ApiError;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class CommonReturnCodeTest {

    @Test
    void enforcesTheAssignedRangeIncludingBothBoundaries() {
        for (ErrorCategory category : ErrorCategory.values()) {
            int first = switch (category) {
                case INVALID_ARGUMENT -> 10000;
                case UNAUTHORIZED, FORBIDDEN -> 20000;
                case NOT_FOUND, CONFLICT -> 30000;
                case INTERNAL_ERROR -> 40000;
            };
            assertThat(category.accepts(first - 1)).isFalse();
            assertThat(category.accepts(first)).isEqualTo(first != ReturnCode.SUCCESS);
            assertThat(category.accepts(first + 1)).isTrue();
            assertThat(category.accepts(first + 9999)).isTrue();
            assertThat(category.accepts(first + 10000)).isFalse();
        }
    }

    @Test
    void rejectsInvalidCustomCodesAndOutOfRangeResponses() {
        record CustomCode(int code, ErrorCategory category) implements ReturnCode {
            public String defaultMessage() { return "Custom failure"; }
        }
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new SummerException(new CustomCode(20000, ErrorCategory.CONFLICT)));
        assertThatIllegalArgumentException().isThrownBy(() -> new ApiError(9999, "Invalid", null));
        assertThatIllegalArgumentException().isThrownBy(() -> new ApiError(50000, "Invalid", null));
        assertThatIllegalArgumentException().isThrownBy(() -> new ApiError(10000, "Invalid", null));
        assertThatIllegalArgumentException().isThrownBy(() -> new SummerException(
                new CustomCode(10000, ErrorCategory.INVALID_ARGUMENT)));
        assertThat(new ApiError(10001, "Invalid", null).code()).isEqualTo(10001);
        assertThat(new ApiError(49999, "Unavailable", null).code()).isEqualTo(49999);
    }

    @Test
    void exposesSemanticFrameworkCodesAndTransportIndependentCategories() {
        assertThat(CommonReturnCode.values()).extracting(CommonReturnCode::code)
                .containsExactly(10003, 20000, 20001, 30000, 30001, 11805, 30002, 30003, 40000);
        assertThat(CommonReturnCode.values()).extracting(CommonReturnCode::messageKey).containsExactly(
                "SUMMER_INVALID_ARGUMENT",
                "SUMMER_UNAUTHORIZED",
                "SUMMER_FORBIDDEN",
                "SUMMER_NOT_FOUND",
                "SUMMER_CONFLICT",
                "SUMMER_IDEMPOTENCY_REQUIRED",
                "SUMMER_IDEMPOTENCY_CONFLICT",
                "SUMMER_IDEMPOTENCY_IN_PROGRESS",
                "SUMMER_INTERNAL_ERROR"
        );
        assertThat(CommonReturnCode.values()).extracting(CommonReturnCode::category).containsExactly(
                ErrorCategory.INVALID_ARGUMENT,
                ErrorCategory.UNAUTHORIZED,
                ErrorCategory.FORBIDDEN,
                ErrorCategory.NOT_FOUND,
                ErrorCategory.CONFLICT,
                ErrorCategory.INVALID_ARGUMENT,
                ErrorCategory.CONFLICT,
                ErrorCategory.CONFLICT,
                ErrorCategory.INTERNAL_ERROR
        );
    }
}
