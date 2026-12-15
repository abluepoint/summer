package com.abluepoint.summer.sample.error;

import com.abluepoint.summer.mvc.autoconfigure.SummerMvcAutoConfiguration;
import com.abluepoint.summer.mvc.error.DefaultErrorStatusResolver;
import com.abluepoint.summer.mvc.error.ErrorStatusResolver;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpStatus;

import java.util.Map;

import static com.abluepoint.summer.sample.error.SampleTransportReturnCode.*;

@AutoConfiguration(before = SummerMvcAutoConfiguration.class)
public class SampleErrorAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean(ErrorStatusResolver.class)
    ErrorStatusResolver sampleErrorStatusResolver() {
        return defaultStatuses();
    }

    public static ErrorStatusResolver defaultStatuses() {
        return new DefaultErrorStatusResolver(Map.ofEntries(
                Map.entry(AGENT_RUNTIME_OFFLINE, HttpStatus.SERVICE_UNAVAILABLE),
                Map.entry(PERMISSION_STALE, HttpStatus.PRECONDITION_FAILED),
                Map.entry(PERMISSION_CONDITION_REQUIRED, HttpStatus.PRECONDITION_REQUIRED),
                Map.entry(PRECONDITION_FAILED, HttpStatus.PRECONDITION_FAILED),
                Map.entry(OAUTH_CLIENT_VERSION_CONFLICT, HttpStatus.PRECONDITION_FAILED),
                Map.entry(BFF_UNAVAILABLE, HttpStatus.SERVICE_UNAVAILABLE),
                Map.entry(BFF_UPSTREAM_ERROR, HttpStatus.BAD_GATEWAY),
                Map.entry(SESSION_STORE_UNAVAILABLE, HttpStatus.SERVICE_UNAVAILABLE),
                Map.entry(DEPENDENCY_UNAVAILABLE, HttpStatus.SERVICE_UNAVAILABLE),
                Map.entry(DICTIONARY_SSE_LIMIT, HttpStatus.TOO_MANY_REQUESTS),
                Map.entry(TASK_SSE_LIMIT, HttpStatus.TOO_MANY_REQUESTS)));
    }
}
