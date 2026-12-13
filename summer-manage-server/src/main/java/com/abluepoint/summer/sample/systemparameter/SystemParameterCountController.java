package com.abluepoint.summer.sample.systemparameter;

import com.abluepoint.summer.common.response.ApiResponse;
import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.api.RawResponse;
import com.abluepoint.summer.mvc.support.ApiResponseResolver;
import com.abluepoint.summer.mvc.validate.FieldValues;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping({"/api/system-parameters:count", "/api/v1/platform/system-parameters:count"})
class SystemParameterCountController {
    private final SystemParameterQueryService queries;
    private final ApiResponseResolver responses;

    SystemParameterCountController(SystemParameterQueryService queries, ApiResponseResolver responses) {
        this.queries = queries;
        this.responses = responses;
    }

    @GetMapping
    @RawResponse

    @PreAuthorize("isAuthenticated() and (@businessMethodAccess.require(authentication, 'system.parameter.read', 'platform.parameter.read', 'customer.read') or (hasAnyAuthority('SCOPE_system.parameter.read','SCOPE_platform.parameter.read','SCOPE_customer.read')))")
    @Field(param = "page", required = false, style = "systemParameterPageStyle")
    @Field(param = "size", required = false, style = "systemParameterPageSizeStyle")
    @Field(param = "key", required = false, style = "systemParameterKeyStyle")
    @Field(param = "keyword", required = false, style = "systemParameterKeywordStyle")
    @Field(param = "type", required = false, style = "systemParameterTypeStyle")
    @Field(param = "status", required = false, style = "systemParameterStatusStyle")
    @Field(param = "sort", required = false, style = "systemParameterSortStyle")
    @Field(param = "direction", required = false, style = "systemParameterSortDirectionStyle")
    @Field(param = "projection", required = false, style = "systemParameterProjectionStyle")
    ResponseEntity<ApiResponse<SystemParameterQueryCount>> count(FieldValues values, Authentication authentication) {
        SystemParameterListQuery query;
        try {
            query = SystemParameterQueryParser.parse(values);
        } catch (IllegalArgumentException invalid) {
            return responses.resolve(ApiResponse.failure(SystemParameterReturnCode.INVALID, "Invalid system parameter query"));
        }
        return responses.resolve(ApiResponse.success(queries.count(query, authentication)));
    }
}
