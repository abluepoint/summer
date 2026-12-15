package com.abluepoint.summer.mvc.error;

import com.abluepoint.summer.common.error.ReturnCode;
import org.springframework.http.HttpStatus;

import java.util.Map;

public final class DefaultErrorStatusResolver implements ErrorStatusResolver {

    private final Map<ReturnCode, HttpStatus> statuses;

    public DefaultErrorStatusResolver() {
        this(Map.of());
    }

    /** Explicit transport policy keyed by the actual ReturnCode, with category fallback. */
    public DefaultErrorStatusResolver(Map<? extends ReturnCode, HttpStatus> statuses) {
        var mappings = new java.util.HashMap<ReturnCode, HttpStatus>();
        mappings.put(MvcReturnCode.REQUEST_BODY_TOO_LARGE, HttpStatus.valueOf(413));
        mappings.put(MvcReturnCode.METHOD_NOT_ALLOWED, HttpStatus.METHOD_NOT_ALLOWED);
        mappings.put(MvcReturnCode.UNSUPPORTED_MEDIA_TYPE, HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        mappings.put(MvcReturnCode.TOO_MANY_REQUESTS, HttpStatus.TOO_MANY_REQUESTS);
        mappings.put(MvcReturnCode.BAD_GATEWAY, HttpStatus.BAD_GATEWAY);
        mappings.put(MvcReturnCode.SERVICE_UNAVAILABLE, HttpStatus.SERVICE_UNAVAILABLE);
        mappings.putAll(statuses);
        this.statuses = Map.copyOf(mappings);
    }

    @Override
    public HttpStatus resolve(ReturnCode returnCode) {
        HttpStatus mapped = statuses.get(returnCode);
        if (mapped != null) {
            return mapped;
        }
        return switch (returnCode.category()) {
            case INVALID_ARGUMENT -> HttpStatus.BAD_REQUEST;
            case UNAUTHORIZED -> HttpStatus.UNAUTHORIZED;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT -> HttpStatus.CONFLICT;
            case INTERNAL_ERROR -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
    }
}
