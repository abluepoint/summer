package com.abluepoint.summer.mvc.support;

import com.abluepoint.summer.common.response.ApiResponse;
import com.abluepoint.summer.common.response.ResponseOutcome;
import com.abluepoint.summer.mvc.error.MvcReturnCode;
import com.abluepoint.summer.mvc.api.RawResponse;
import com.abluepoint.summer.mvc.error.DefaultErrorStatusResolver;
import com.abluepoint.summer.mvc.filter.RequestCorrelationFilter;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import jakarta.servlet.DispatcherType;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.ByteArrayHttpMessageConverter;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.ResourceHttpMessageConverter;
import org.springframework.http.converter.ResourceRegionHttpMessageConverter;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

@RestControllerAdvice
public class SummerResponseBodyAdvice implements ResponseBodyAdvice<Object> {

    private final ObjectMapper objectMapper;
    private final RequestIdAccessor requestIdAccessor;
    private final ApiResponseResolver responses;
    private final boolean wrapResponses;

    public SummerResponseBodyAdvice(ObjectMapper objectMapper, RequestIdAccessor requestIdAccessor) {
        this(objectMapper, requestIdAccessor, new ApiResponseResolver(
                (code, args, locale) -> code.defaultMessage(), new DefaultErrorStatusResolver(), requestIdAccessor), true);
    }

    public SummerResponseBodyAdvice(ObjectMapper objectMapper, RequestIdAccessor requestIdAccessor,
                                    ApiResponseResolver responses, boolean wrapResponses) {
        this.responses = responses;
        this.wrapResponses = wrapResponses;
        this.objectMapper = objectMapper;
        this.requestIdAccessor = requestIdAccessor;
    }

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        // Observe manually constructed JSON envelopes without wrapping protocol or binary responses.
        return !raw(returnType) || org.springframework.http.converter.json.JacksonJsonHttpMessageConverter.class
                .isAssignableFrom(converterType);
    }

    private static boolean raw(MethodParameter type) {
        return type.hasMethodAnnotation(RawResponse.class) || type.getContainingClass().isAnnotationPresent(RawResponse.class);
    }

    private static void observe(ServerHttpRequest request, ApiResponse<?> result) {
        if (request instanceof ServletServerHttpRequest servlet) {
            servlet.getServletRequest().setAttribute(ResponseOutcome.ATTRIBUTE, ResponseOutcome.of(result));
        }
    }

    @Override
    public Object beforeBodyWrite(
            Object body,
            MethodParameter returnType,
            MediaType selectedContentType,
            Class<? extends HttpMessageConverter<?>> selectedConverterType,
            ServerHttpRequest request,
            ServerHttpResponse response
    ) {
        if (response instanceof ServletServerHttpResponse servletResponse
                && servletResponse.getServletResponse().isCommitted()) {
            return null;
        }
        if (body instanceof ProblemDetail
                || ByteArrayHttpMessageConverter.class.isAssignableFrom(selectedConverterType)
                || ResourceHttpMessageConverter.class.isAssignableFrom(selectedConverterType)
                || ResourceRegionHttpMessageConverter.class.isAssignableFrom(selectedConverterType)
                || isFrameworkEndpoint(request)) {
            return body;
        }

        int status = response instanceof ServletServerHttpResponse servlet ? servlet.getServletResponse().getStatus() : 200;
        if (status == 204 || status == 205 || status == 304) return null;
        if (raw(returnType)) {
            if (!(body instanceof ApiResponse<?> result)) return body;
            // Preserve explicitly paired status and body, including custom error mappings.
            if (result.success() == (status < 400)) {
                observe(request, result);
                return body;
            }
        }
        ApiResponse<?> wrapped;
        if (status >= 400 && (body instanceof ApiResponse<?> envelope ? envelope.success() : wrapResponses)) {
            // Retain the adapter's status and headers. Never echo an arbitrary error payload as success.
            wrapped = responses.resolveFailure(ApiResponse.failure(MvcReturnCode.forStatus(status))).getBody();
        } else if (body instanceof ApiResponse<?> result) {
            if (result.error() != null && result.error().source() != null) {
                var failure = responses.resolveFailure(result);
                response.setStatusCode(failure.getStatusCode());
                wrapped = failure.getBody();
            } else {
                // A pre-resolved ApiError has no typed status policy. Keep an adapter's
                // explicit error status, but never send an unclassified failure as 200.
                if (!result.success() && response instanceof ServletServerHttpResponse servlet
                        && servlet.getServletResponse().getStatus() < 400) {
                    response.setStatusCode(HttpStatus.INTERNAL_SERVER_ERROR);
                }
                wrapped = result.requestId() == null || result.requestId().isBlank()
                        ? result.withRequestId(requestIdAccessor.currentRequestId()) : result;
            }
        } else {
            if (!wrapResponses) return body;
            wrapped = ApiResponse.success(body, requestIdAccessor.currentRequestId());
        }
        String headerId = response.getHeaders().getFirst(RequestCorrelationFilter.REQUEST_ID_HEADER);
        if (headerId != null && !headerId.isBlank()) {
            wrapped = wrapped.withRequestId(headerId);
        } else if (wrapped.requestId() != null) {
            response.getHeaders().set(RequestCorrelationFilter.REQUEST_ID_HEADER, wrapped.requestId());
        }
        observe(request, wrapped);
        if (StringHttpMessageConverter.class.isAssignableFrom(selectedConverterType)) {
            response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
            try {
                return objectMapper.writeValueAsString(wrapped);
            } catch (JacksonException exception) {
                throw new IllegalStateException("Unable to serialize unified response", exception);
            }
        }
        return wrapped;
    }

    private static boolean isFrameworkEndpoint(ServerHttpRequest request) {
        String path = request.getURI().getPath();
        if (request instanceof ServletServerHttpRequest servletRequest) {
            var originalRequest = servletRequest.getServletRequest();
            if (originalRequest.getDispatcherType() == DispatcherType.ERROR) {
                return true;
            }
            String contextPath = originalRequest.getContextPath();
            if (!contextPath.isEmpty() && path.startsWith(contextPath + "/")) {
                path = path.substring(contextPath.length());
            }
        }
        return path.equals("/csrf")
                || path.startsWith("/oauth2/")
                || path.startsWith("/.well-known/")
                || path.startsWith("/actuator/");
    }

}
