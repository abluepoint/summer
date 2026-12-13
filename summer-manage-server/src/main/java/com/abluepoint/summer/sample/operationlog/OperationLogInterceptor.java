package com.abluepoint.summer.sample.operationlog;

import com.abluepoint.summer.mvc.request.ServletRequestIdAccessor;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Component
final class OperationLogInterceptor implements HandlerInterceptor, WebMvcConfigurer {
    private static final Logger LOG = LoggerFactory.getLogger(OperationLogInterceptor.class);
    private final OperationLog log;

    OperationLogInterceptor(OperationLog log) {
        this.log = log;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // Include failures resolved by MVC during @Field validation.
        registry.addInterceptor(this).order(-1);
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod method) || request.getDispatcherType() != DispatcherType.REQUEST
                || "OPTIONS".equals(request.getMethod())) return true;
        var declaration = InterfaceLogActions.declaration(method);
        if (declaration == null) return true;
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        // Never substitute a URI containing user-supplied path variables.
        log.begin(request, declaration, pattern == null ? "/" : pattern.toString());
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        if (request.getDispatcherType() != DispatcherType.REQUEST && request.getDispatcherType() != DispatcherType.ASYNC) return;
        int status = response.getStatus();
        if (ex != null && status < 400) status = HttpServletResponse.SC_INTERNAL_SERVER_ERROR;
        try {
            // A successful linked write has already consumed the pending operation.
            log.finish(request, status);
        } catch (RuntimeException failure) {
            LOG.warn("Unable to persist operation log requestId={} cause={}",
                    ServletRequestIdAccessor.requestId(request), failure.getClass().getSimpleName());
        }
    }
}
