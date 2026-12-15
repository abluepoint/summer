package com.abluepoint.summer.mvc.support;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.common.message.MessageResolver;
import com.abluepoint.summer.common.response.ApiError;
import com.abluepoint.summer.common.response.ApiResponse;
import com.abluepoint.summer.mvc.error.ErrorStatusResolver;
import com.abluepoint.summer.mvc.error.MvcReturnCode;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import com.abluepoint.summer.mvc.validate.FieldValidationException;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.method.HandlerMethod;
import com.abluepoint.summer.mvc.api.RawResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.List;

@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    private final ApiResponseResolver responses;

    public ApiExceptionHandler(
            MessageResolver messageResolver,
            ErrorStatusResolver errorStatusResolver,
            RequestIdAccessor requestIdAccessor
    ) {
        this(new ApiResponseResolver(messageResolver, errorStatusResolver, requestIdAccessor), requestIdAccessor);
    }

    public ApiExceptionHandler(ApiResponseResolver responses, RequestIdAccessor requestIdAccessor) {
        this.responses = responses;
    }

    /** Retains direct callers; HTTP dispatch uses the shared SummerException handler. */
    public ResponseEntity<ApiResponse<Void>> handleFieldValidation(FieldValidationException exception) {
        return handleSummerException(exception);
    }

    @ExceptionHandler(SummerException.class)
    public ResponseEntity<ApiResponse<Void>> handleSummerException(
            SummerException exception, HttpServletResponse response
    ) {
        if (response.isCommitted()) {
            throw exception;
        }
        return handleSummerException(exception);
    }

    public ResponseEntity<ApiResponse<Void>> handleSummerException(SummerException exception) {
        List<ApiError.FieldViolation> violations = exception.violations().stream()
                .map(violation -> new ApiError.FieldViolation(violation.field(), violation.message()))
                .toList();
        return responses.resolve(ApiResponse.failure(exception.returnCode(), exception.explicitMessage(),
                violations, exception.messageArguments()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidation(MethodArgumentNotValidException exception) {
        List<ApiError.FieldViolation> violations = exception.getBindingResult().getAllErrors().stream()
                .map(error -> new ApiError.FieldViolation(
                        error instanceof FieldError fieldError ? fieldError.getField() : error.getObjectName(),
                        error.getDefaultMessage() == null ? "Invalid value" : error.getDefaultMessage()
                ))
                .toList();
        return invalid(violations);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnreadableBody(HttpMessageNotReadableException exception) {
        return invalid(List.of(new ApiError.FieldViolation("$", "must be valid JSON")));
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingHeader(MissingRequestHeaderException exception) {
        var code = "Idempotency-Key".equalsIgnoreCase(exception.getHeaderName())
                ? CommonReturnCode.IDEMPOTENCY_REQUIRED : CommonReturnCode.INVALID_ARGUMENT;
        return responses.resolve(ApiResponse.failure(code, null,
                List.of(new ApiError.FieldViolation(exception.getHeaderName(), "is required"))));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiResponse<Void>> missingParameter(MissingServletRequestParameterException exception) {
        return invalid(List.of(new ApiError.FieldViolation(exception.getParameterName(), "is required")));
    }

    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<ApiResponse<Void>> missingPart(MissingServletRequestPartException exception) {
        return invalid(List.of(new ApiError.FieldViolation(exception.getRequestPartName(), "is required")));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> typeMismatch(MethodArgumentTypeMismatchException exception) {
        return invalid(List.of(new ApiError.FieldViolation(exception.getName(), "has an invalid format")));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> unsupportedMedia(HttpMediaTypeNotSupportedException exception) {
        var result = responses.<Void>resolve(ApiResponse.failure(MvcReturnCode.UNSUPPORTED_MEDIA_TYPE));
        return ResponseEntity.status(result.getStatusCode()).headers(exception.getHeaders())
                .headers(result.getHeaders()).body(result.getBody());
    }

    private ResponseEntity<ApiResponse<Void>> invalid(List<ApiError.FieldViolation> violations) {
        return responses.resolve(ApiResponse.failure(CommonReturnCode.INVALID_ARGUMENT, null, violations));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnsupportedMethod(HttpRequestMethodNotSupportedException exception) {
        HttpHeaders headers = new HttpHeaders();
        if (exception.getSupportedHttpMethods() != null) {
            headers.setAllow(exception.getSupportedHttpMethods());
        }
        var result = responses.<Void>resolve(ApiResponse.failure(MvcReturnCode.METHOD_NOT_ALLOWED));
        return ResponseEntity.status(result.getStatusCode()).headers(headers)
                .headers(result.getHeaders()).body(result.getBody());
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResponse<Void>> statusFailure(ResponseStatusException exception,
                                                          HttpServletResponse response, HandlerMethod handler) {
        // Protocol handlers, resources and redirects retain their own rendering.
        var status = exception.getStatusCode();
        if (!status.isError() || response.isCommitted() || handler.hasMethodAnnotation(RawResponse.class)
                || handler.getBeanType().isAnnotationPresent(RawResponse.class)) throw exception;
        var result = responses.<Void>resolve(ApiResponse.failure(MvcReturnCode.forStatus(status.value())));
        return ResponseEntity.status(status).headers(exception.getHeaders())
                .headers(result.getHeaders()).body(result.getBody());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpected(
            Exception exception, HttpServletResponse response
    ) throws Exception {
        if (response.isCommitted() || exception instanceof ErrorResponse) {
            throw exception;
        }
        return handleUnexpected(exception);
    }

    public ResponseEntity<ApiResponse<Void>> handleUnexpected(Exception exception) {
        log.error("Unhandled request failure", exception);
        return responses.resolve(ApiResponse.failure(CommonReturnCode.INTERNAL_ERROR));
    }
}
