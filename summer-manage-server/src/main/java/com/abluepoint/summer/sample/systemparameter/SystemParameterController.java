package com.abluepoint.summer.sample.systemparameter;

import com.abluepoint.summer.common.response.ApiResponse;
import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.api.RawResponse;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import com.abluepoint.summer.mvc.support.ApiResponseResolver;
import com.abluepoint.summer.mvc.validate.FieldValues;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping({"/api/system-parameters", "/api/v1/platform/system-parameters"})
class SystemParameterController {
    // A shared client payload may include both versions. Each command still checks its own version.
    @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
    @java.lang.annotation.Target(java.lang.annotation.ElementType.METHOD)
    @Field(param = "baseVersion", required = false, nullable = true, style = "requestLongStyle")
    @Field(param = "expectedVersion", required = false, nullable = true, style = "nonnegativeRevisionStyle")
    @Field(param = "idempotencyKey", required = false, nullable = true, style = "requestTextStyle")
    private @interface ReleaseMetadata {}

    private final SystemParameterService service;
    private final SystemParameterReleaseService releases;
    private final SystemParameterQueryService queryService;
    private final RequestIdAccessor requestId;
    private final ApiResponseResolver responses;

    SystemParameterController(SystemParameterService service, SystemParameterReleaseService releases,
                              SystemParameterQueryService queryService, RequestIdAccessor requestId,
                              ApiResponseResolver responses) {
        this.service = service;
        this.releases = releases;
        this.queryService = queryService;
        this.requestId = requestId;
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
    ResponseEntity<ApiResponse<Map<String, Object>>> list(
            FieldValues values, Authentication authentication) {
        SystemParameterListQuery query;
        try {
            query = SystemParameterQueryParser.parse(values);
        } catch (IllegalArgumentException invalid) {
            return responses.resolve(ApiResponse.failure(SystemParameterReturnCode.INVALID, "Invalid system parameter query"));
        }
        return body(HttpStatus.OK, page(queryService.list(query, authentication)));
    }

    @GetMapping("/{key}")
    @RawResponse

    @PreAuthorize("isAuthenticated() and (@businessMethodAccess.require(authentication, 'system.parameter.read', 'platform.parameter.read', 'customer.read') or (hasAnyAuthority('SCOPE_system.parameter.read','SCOPE_platform.parameter.read','SCOPE_customer.read')))")
    @Field(param = "key", style = "systemParameterKeyStyle")
    ResponseEntity<ApiResponse<Map<String, Object>>> find(
            @PathVariable String key, Authentication authentication) {
        return body(HttpStatus.OK, parameter(service.find(key, authentication)));
    }

    @Field(param = "key", style = "systemParameterKeyStyle")
    @Field(param = "type", style = "systemParameterTypeStyle")
    @Field(param = "value", required = false, nullable = true, style = "requestScalarStyle")
    @Field(param = "pattern", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "description", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "createdBy", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "ownerId", required = false, nullable = true, style = "requestTextStyle")
    @PostMapping
    @RawResponse

    @PreAuthorize("@businessMethodAccess.require(authentication, 'system.parameter.create', 'platform.parameter.create', 'system.parameter.write', 'platform.parameter.write') or (hasAnyAuthority('SCOPE_system.parameter.create','SCOPE_platform.parameter.create','SCOPE_system.parameter.write','SCOPE_platform.parameter.write'))")
    ResponseEntity<ApiResponse<Map<String, Object>>> create(
            @RequestBody CreateSystemParameterRequest request,
            Authentication authentication) {
        return body(HttpStatus.CREATED, parameter(service.create(request, rid(), authentication)));
    }

    @Field(param = "key", style = "systemParameterKeyStyle")
    @Field(param = "value", required = false, nullable = true, style = "requestScalarStyle")
    @Field(param = "pattern", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "description", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "status", required = false, nullable = true, style = "systemParameterStatusStyle")
    @Field(param = "version", required = false, nullable = true, style = "requestLongStyle")
    @PatchMapping("/{key}")
    @RawResponse

    @PreAuthorize("@businessMethodAccess.require(authentication, 'system.parameter.update', 'platform.parameter.update', 'system.parameter.write', 'platform.parameter.write') or (hasAnyAuthority('SCOPE_system.parameter.update','SCOPE_platform.parameter.update','SCOPE_system.parameter.write','SCOPE_platform.parameter.write'))")
    ResponseEntity<ApiResponse<Map<String, Object>>> update(
            @PathVariable String key,
            @RequestBody UpdateSystemParameterRequest request,
            Authentication authentication) {
        var result = service.update(key, request, rid(), authentication);
        if (!result.success()) return responses.resolveFailure(result);
        return body(HttpStatus.OK, parameter(result.data()));
    }

    @PostMapping("/{key}/enable")
    @RawResponse

    @PreAuthorize("@businessMethodAccess.require(authentication, 'system.parameter.publish', 'platform.parameter.publish', 'system.parameter.write', 'platform.parameter.write') or (hasAnyAuthority('SCOPE_system.parameter.publish','SCOPE_platform.parameter.publish','SCOPE_system.parameter.write','SCOPE_platform.parameter.write'))")
    @Field(param = "key", style = "systemParameterKeyStyle")
    ResponseEntity<ApiResponse<Map<String, Object>>> enable(
            @PathVariable String key,
            Authentication authentication) {
        return status(key, SystemParameterStatus.ACTIVE, authentication);
    }

    @PostMapping("/{key}/disable")
    @RawResponse

    @PreAuthorize("@businessMethodAccess.require(authentication, 'system.parameter.disable', 'platform.parameter.disable', 'system.parameter.write', 'platform.parameter.write') or (hasAnyAuthority('SCOPE_system.parameter.disable','SCOPE_platform.parameter.disable','SCOPE_system.parameter.write','SCOPE_platform.parameter.write'))")
    @Field(param = "key", style = "systemParameterKeyStyle")
    ResponseEntity<ApiResponse<Map<String, Object>>> disable(
            @PathVariable String key,
            Authentication authentication) {
        return status(key, SystemParameterStatus.INACTIVE, authentication);
    }

    @Field(param = "key", style = "systemParameterKeyStyle")
    @Field(param = "value", required = false, nullable = true, style = "requestScalarStyle")
    @Field(param = "pattern", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "description", required = false, nullable = true, style = "requestTextStyle")
    @ReleaseMetadata
    @PostMapping("/{key}/draft")
    @RawResponse

    @PreAuthorize("@businessMethodAccess.require(authentication, 'system.parameter.update', 'platform.parameter.update', 'system.parameter.write', 'platform.parameter.write') or (hasAnyAuthority('SCOPE_system.parameter.update','SCOPE_platform.parameter.update','SCOPE_system.parameter.write','SCOPE_platform.parameter.write'))")
    ResponseEntity<ApiResponse<Map<String, Object>>> draft(@PathVariable String key,
                                                            @RequestBody SystemParameterDraftRequest request,
                                                            Authentication authentication) {
        return body(HttpStatus.CREATED, release(releases.draft(key, request, rid(), authentication)));
    }

    @GetMapping("/{key}/versions")
    @Field(param = "key", style = "systemParameterKeyStyle")
    @RawResponse

    @PreAuthorize("isAuthenticated() and (@businessMethodAccess.require(authentication, 'system.parameter.read', 'platform.parameter.read', 'customer.read') or (hasAnyAuthority('SCOPE_system.parameter.read','SCOPE_platform.parameter.read','SCOPE_customer.read')))")
    ResponseEntity<ApiResponse<Map<String, Object>>> versions(@PathVariable String key, Authentication authentication) {
        return body(HttpStatus.OK, versionPage(releases.versions(key, authentication)));
    }

    @Field(param = "key", style = "systemParameterKeyStyle")
    @Field(param = "revision", required = false, nullable = true, style = "requestLongStyle")
    @ReleaseMetadata
    @PostMapping("/{key}/publish")
    @RawResponse

    @PreAuthorize("@businessMethodAccess.require(authentication, 'system.parameter.publish', 'platform.parameter.publish', 'system.parameter.write', 'platform.parameter.write') or (hasAnyAuthority('SCOPE_system.parameter.publish','SCOPE_platform.parameter.publish','SCOPE_system.parameter.write','SCOPE_platform.parameter.write'))")
    ResponseEntity<ApiResponse<Map<String, Object>>> publish(@PathVariable String key,
                                                               @RequestBody SystemParameterReleaseCommand command,
                                                               Authentication authentication) {
        return body(HttpStatus.OK, release(releases.publish(key, command, rid(), authentication)));
    }

    @Field(param = "key", style = "systemParameterKeyStyle")
    @Field(param = "revision", required = false, nullable = true, style = "requestLongStyle")
    @ReleaseMetadata
    @PostMapping("/{key}/rollback")
    @RawResponse

    @PreAuthorize("@businessMethodAccess.require(authentication, 'system.parameter.rollback', 'platform.parameter.rollback', 'system.parameter.write', 'platform.parameter.write') or (hasAnyAuthority('SCOPE_system.parameter.rollback','SCOPE_platform.parameter.rollback','SCOPE_system.parameter.write','SCOPE_platform.parameter.write'))")
    ResponseEntity<ApiResponse<Map<String, Object>>> rollback(@PathVariable String key,
                                                                @RequestBody SystemParameterReleaseCommand command,
                                                                Authentication authentication) {
        return body(HttpStatus.OK, release(releases.rollback(key, command, rid(), authentication)));
    }

    @Field(param = "key", style = "systemParameterKeyStyle")
    @Field(param = "revision", required = false, nullable = true, style = "requestLongStyle")
    @ReleaseMetadata
    @PostMapping("/{key}/deactivate")
    @RawResponse

    @PreAuthorize("@businessMethodAccess.require(authentication, 'system.parameter.disable', 'platform.parameter.disable', 'system.parameter.write', 'platform.parameter.write') or (hasAnyAuthority('SCOPE_system.parameter.disable','SCOPE_platform.parameter.disable','SCOPE_system.parameter.write','SCOPE_platform.parameter.write'))")
    ResponseEntity<ApiResponse<Map<String, Object>>> deactivate(@PathVariable String key,
                                                                  @RequestBody SystemParameterReleaseCommand command,
                                                                  Authentication authentication) {
        return body(HttpStatus.OK, release(releases.deactivate(key, command, rid(), authentication)));
    }

    private ResponseEntity<ApiResponse<Map<String, Object>>> status(
            String key, SystemParameterStatus status, Authentication authentication) {
        return body(HttpStatus.OK, parameter(service.setStatus(key, status, rid(), authentication)));
    }

    private String rid() {
        return requestId.currentRequestId();
    }

    private <T> ResponseEntity<ApiResponse<T>> body(HttpStatus status, T value) {
        return ResponseEntity.status(status).header("X-Request-Id", rid())
                .body(ApiResponse.success(value, rid()));
    }

    private static Map<String, Object> page(SystemParameterQueryPage page) {
        return Map.of(
                "items", page.items().stream().map(SystemParameterController::item).toList(),
                "page", page.page(),
                "size", page.size(),
                "totalElements", page.totalElements(),
                "totalPages", page.totalPages(),
                "projection", page.projection());
    }

    private static Map<String, Object> item(Object value) {
        if (value instanceof SystemParameterSummaryView summary) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("id", summary.id());
            result.put("key", summary.key());
            result.put("type", summary.type());
            result.put("description", summary.description());
            result.put("status", summary.status());
            return result;
        }
        return parameter((SystemParameterView) value);
    }

    private static Map<String, Object> parameter(SystemParameterView value) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", value.id());
        result.put("key", value.key());
        result.put("type", value.type());
        result.put("value", value.value());
        result.put("pattern", value.pattern());
        result.put("description", value.description());
        result.put("status", value.status());
        result.put("version", value.version());
        result.put("tenantId", value.tenantId());
        result.put("createdAt", value.createdAt());
        result.put("updatedAt", value.updatedAt());
        return result;
    }

    private static Map<String, Object> release(SystemParameterReleaseResult value) {
        Map<String, Object> result = parameter(value.parameter());
        result.put("revision", value.revision());
        result.put("state", value.state());
        return result;
    }

    private static Map<String, Object> versionPage(SystemParameterVersionPage value) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", value.items().stream().map(item -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("revision", item.revision()); row.put("state", item.state());
            row.put("parameterKey", item.parameterKey()); row.put("baseVersion", item.baseVersion());
            row.put("principal", item.principal()); row.put("createdAt", item.createdAt());
            row.put("value", item.value()); row.put("status", item.status());
            row.put("currentVersion", item.currentVersion()); return row;
        }).toList());
        result.put("currentVersion", value.currentVersion());
        result.put("currentState", value.currentState());
        return result;
    }
}
