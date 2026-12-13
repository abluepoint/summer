package com.abluepoint.summer.common.response;

import com.abluepoint.summer.common.error.ReturnCode;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

public record ApiResponse<T>(boolean success, T data, ApiError error, String requestId, Instant timestamp) {

    public ApiResponse {
        if (success && error != null || !success && (data != null || error == null)) {
            throw new IllegalArgumentException("An API response must contain either a success or a failure");
        }
        if (timestamp == null) timestamp = Instant.now();
    }

    /** The instance accessor success() remains the boolean discriminator. */
    public static <T> ApiResponse<T> ok() {
        return success(null);
    }

    public static <T> ApiResponse<T> success(T data) {
        return success(data, null);
    }

    public static <T> ApiResponse<T> success(T data, String requestId) {
        return new ApiResponse<>(true, data, null, requestId, Instant.now());
    }

    public static <T> ApiResponse<T> failure(ReturnCode code) {
        return failure(code, null);
    }

    /** A non-null message is literal, including an empty or blank string. */
    public static <T> ApiResponse<T> failure(ReturnCode code, String message) {
        return failure(code, message, List.of());
    }

    public static <T> ApiResponse<T> failureWithArguments(ReturnCode code, Object... arguments) {
        return failure(code, null, List.of(), arguments);
    }

    public static <T> ApiResponse<T> failure(ReturnCode code, String message,
                                             List<ApiError.FieldViolation> violations, Object... arguments) {
        return failure(ApiError.from(code, message, violations, arguments), null);
    }

    /** For adapters that already have an error and a correlation identifier. */
    public static <T> ApiResponse<T> failure(ApiError error, String requestId) {
        return new ApiResponse<>(false, null, Objects.requireNonNull(error, "error"), requestId, Instant.now());
    }

    public ApiResponse<T> withRequestId(String id) {
        return Objects.equals(requestId, id) ? this : new ApiResponse<>(success, data, error, id, timestamp);
    }
}
