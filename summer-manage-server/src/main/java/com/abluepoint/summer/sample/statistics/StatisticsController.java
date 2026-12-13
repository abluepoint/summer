package com.abluepoint.summer.sample.statistics;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.response.ApiResponse;
import com.abluepoint.summer.mvc.api.RawResponse;
import com.abluepoint.summer.mvc.support.ApiResponseResolver;
import com.abluepoint.summer.mvc.validate.PatternStyle;
import com.abluepoint.summer.mvc.validate.Style;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;
import java.util.regex.Pattern;
import java.time.format.DateTimeParseException;

@RestController
final class StatisticsController {
    private final StatisticsService service;
    private final ApiResponseResolver responses;

    StatisticsController(StatisticsService service, ApiResponseResolver responses) {
        this.service = service;
        this.responses = responses;
    }

    @GetMapping("/api/v1/enterprises/{enterpriseId}/statistics")
    @RawResponse
    @com.abluepoint.summer.mvc.annotation.FieldContract
    @com.abluepoint.summer.mvc.annotation.Field(param="enterpriseId", style="statisticsIdentifierStyle")
    @com.abluepoint.summer.mvc.annotation.Field(param="organizationId", required=false, style="statisticsIdentifierStyle")
    @com.abluepoint.summer.mvc.annotation.Field(param="from", required=false, style="statisticsInstantStyle")
    @com.abluepoint.summer.mvc.annotation.Field(param="to", required=false, style="statisticsInstantStyle")
    ResponseEntity<ApiResponse<StatisticsView>> read(
            @PathVariable String enterpriseId,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String organizationId,
            Authentication authentication) {
        try {
            Instant fromTime = parse(from);
            Instant toTime = parse(to);
            return responses.resolve(ApiResponse.success(
                    service.read(enterpriseId, fromTime, toTime, organizationId, authentication)));
        } catch (AccessDeniedException exception) {
            return responses.resolve(ApiResponse.failure(CommonReturnCode.FORBIDDEN, exception.getMessage()));
        } catch (IllegalArgumentException exception) {
            return responses.resolve(ApiResponse.failure(CommonReturnCode.INVALID_ARGUMENT, exception.getMessage()));
        } catch (RuntimeException exception) {
            return responses.resolve(ApiResponse.failure(CommonReturnCode.INTERNAL_ERROR, "Statistics query failed"));
        }
    }

    @org.springframework.context.annotation.Bean
    static com.abluepoint.summer.mvc.validate.Style statisticsIdentifierStyle() {
        return com.abluepoint.summer.mvc.validate.Styles.string().matches(java.util.regex.Pattern.compile("[A-Za-z0-9_-]{1,80}"), "a valid enterprise or organization id").build();
    }

    @org.springframework.context.annotation.Bean
    static Style statisticsInstantStyle() {
        return new PatternStyle(String.class, "an ISO-8601 instant", Map.of(), Pattern.compile(".{1,64}")) {
            @Override
            public boolean validate(String value) {
                if (!super.validate(value)) return false;
                try {
                    parse(value);
                    return true;
                } catch (IllegalArgumentException invalid) {
                    return false;
                }
            }
        };
    }

    private static Instant parse(String value) {
        if (value == null || value.isBlank()) return null;
        try { return Instant.parse(value); }
        catch (DateTimeParseException exception) { throw new IllegalArgumentException("from and to must be ISO-8601 instants", exception); }
    }
}
