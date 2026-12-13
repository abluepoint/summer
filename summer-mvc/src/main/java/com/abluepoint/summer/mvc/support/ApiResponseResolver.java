package com.abluepoint.summer.mvc.support;

import com.abluepoint.summer.common.message.MessageResolver;
import com.abluepoint.summer.common.response.ApiError;
import com.abluepoint.summer.common.response.ApiResponse;
import com.abluepoint.summer.mvc.error.ErrorStatusResolver;
import com.abluepoint.summer.mvc.filter.RequestCorrelationFilter;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/** HTTP adapter for explicit ResponseEntity endpoints, direct returns and exception handlers. */
public final class ApiResponseResolver {
    private final MessageResolver messages;
    private final ErrorStatusResolver statuses;
    private final RequestIdAccessor requestIds;

    public ApiResponseResolver(MessageResolver messages, ErrorStatusResolver statuses, RequestIdAccessor requestIds) {
        this.messages = messages;
        this.statuses = statuses;
        this.requestIds = requestIds;
    }

    public <T> ResponseEntity<ApiResponse<T>> resolve(ApiResponse<T> response) {
        if (!response.success()) return resolveFailure(response);
        String id = requestIds.currentRequestId();
        return entity(HttpStatus.OK, response.withRequestId(id));
    }

    /** Forward a failure when a controller projects the success value into a different DTO. */
    public <T> ResponseEntity<ApiResponse<T>> resolveFailure(ApiResponse<?> response) {
        ApiError error = response.error();
        if (error == null || error.source() == null) {
            throw new IllegalArgumentException("A failure must retain its ReturnCode for HTTP status resolution");
        }
        HttpStatus status = statuses.resolve(error.source().returnCode());
        if (!status.isError()) {
            throw new IllegalStateException("A failure must resolve to a 4xx or 5xx status");
        }
        ApiError resolved = error.resolve(messages, LocaleContextHolder.getLocale());
        return entity(status, new ApiResponse<>(false, null, resolved, requestIds.currentRequestId(), response.timestamp()));
    }

    private static <T> ResponseEntity<ApiResponse<T>> entity(HttpStatus status, ApiResponse<T> body) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON)
                .header(RequestCorrelationFilter.REQUEST_ID_HEADER, body.requestId()).body(body);
    }
}
