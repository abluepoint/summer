package com.abluepoint.summer.common.response;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.*;

class ApiResponseTest {

    @Test
    void supportsEmptyAndPopulatedSuccessWithoutARequest() {
        ApiResponse<Void> empty = ApiResponse.ok();
        assertThat(empty.success()).isTrue();
        assertThat(empty.data()).isNull();
        assertThat(empty.error()).isNull();
        assertThat(empty.requestId()).isNull();
        assertThat(empty.timestamp()).isNotNull();
        var value = ApiResponse.success("done");
        var bound = value.withRequestId("r1");
        assertThat(bound.data()).isEqualTo("done");
        assertThat(bound.requestId()).isEqualTo("r1");
        assertThat(bound.timestamp()).isEqualTo(value.timestamp());
        assertThat(value.requestId()).isNull();
    }

    @Test
    void retainsOnlyTheInformationNeededToResolveTheMessage() {
        Object[] arguments = {"original"};
        var failure = ApiResponse.failureWithArguments(CommonReturnCode.NOT_FOUND, arguments);
        arguments[0] = "mutated";
        assertThat(failure.success()).isFalse();
        assertThat(failure.data()).isNull();
        assertThat(failure.error().code()).isEqualTo(30000);
        assertThat(failure.error().message()).isEqualTo(CommonReturnCode.NOT_FOUND.defaultMessage());
        for (var locale : List.of(Locale.FRENCH, Locale.ENGLISH)) {
            var resolved = failure.error().resolve((code, args, language) -> {
                assertThat(code).isSameAs(CommonReturnCode.NOT_FOUND);
                assertThat(args).containsExactly("original");
                args[0] = "changed by resolver";
                return language.getLanguage();
            }, locale);
            assertThat(resolved.message()).isEqualTo(locale.getLanguage());
            assertThat(resolved.source()).isNull();
        }
    }

    @Test
    void keepsLiteralTextAndSnapshotsOrderedViolations() {
        var violation = new ApiError.FieldViolation("items[0].name", "required");
        for (String text : List.of("", "  ", "literal {0}")) {
            var fields = new ArrayList<>(List.of(violation, violation));
            var result = ApiResponse.failure(CommonReturnCode.INVALID_ARGUMENT, text, fields);
            fields.clear();
            var error = result.error().resolve((code, args, locale) -> {
                throw new AssertionError("Explicit text must not be translated");
            }, Locale.ENGLISH);
            assertThat(error.message()).isEqualTo(text);
            assertThat(error.violations()).containsExactly(violation, violation);
            assertThatThrownBy(() -> error.violations().clear()).isInstanceOf(UnsupportedOperationException.class);
        }
    }

    @Test
    void rejectsInvalidCodesAndContradictoryBranches() {
        record InvalidCode() implements ReturnCode {
            public int code() { return 20001; }
            public String defaultMessage() { return "invalid"; }
            public ErrorCategory category() { return ErrorCategory.CONFLICT; }
        }
        assertThatIllegalArgumentException().isThrownBy(() -> ApiResponse.failure(new InvalidCode()));
        ApiError error = new ApiError(10003, "invalid", List.of());
        assertThatIllegalArgumentException().isThrownBy(() -> new ApiResponse<>(false, "data", error, null, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new ApiResponse<>(true, null, error, null, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new ApiResponse<>(false, null, null, null, null));
    }
}
