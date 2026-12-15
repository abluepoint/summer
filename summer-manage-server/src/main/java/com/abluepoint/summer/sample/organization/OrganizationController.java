package com.abluepoint.summer.sample.organization;

import com.abluepoint.summer.mvc.error.MvcReturnCode;
import com.abluepoint.summer.common.error.ReturnCode;
import com.abluepoint.summer.sample.enterprise.DirectoryReturnCode;
import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.mvc.annotation.Field;

import com.abluepoint.summer.common.response.ApiResponse;
import com.abluepoint.summer.mvc.api.RawResponse;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@RestController
class OrganizationController {
    @org.springframework.web.bind.annotation.ExceptionHandler(org.springframework.web.server.ResponseStatusException.class)
    @RawResponse
    ResponseEntity<ApiResponse<Void>> statusFailure(org.springframework.web.server.ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode()).header("X-Request-Id", requestId.currentRequestId())
                .body(ApiResponse.<Void>failure(error.getStatusCode().value() == 400
                                ? DirectoryReturnCode.REQUEST_REJECTED : MvcReturnCode.forStatus(error.getStatusCode().value()),
                        error.getReason() == null ? "Directory resource was not found" : error.getReason())
                        .withRequestId(requestId.currentRequestId()));
    }

    private final OrganizationDirectoryService service;
    private final RequestIdAccessor requestId;

    OrganizationController(OrganizationDirectoryService service, RequestIdAccessor requestId) {
        this.service = service;
        this.requestId = requestId;
    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @GetMapping("/api/v1/enterprises/{enterpriseId}/org-tree")

    @PreAuthorize("hasAnyAuthority('SCOPE_enterprise.organization.read', 'SCOPE_enterprise.organizations.read')")
    @RawResponse
    ResponseEntity<ApiResponse<OrganizationTree>> tree(@PathVariable String enterpriseId, Authentication authentication, HttpServletRequest request) {
        return response(service.tree(enterpriseId, authentication), request);
    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "parentId", required = false, style = "requestTextStyle")
    @Field(param = "q", required = false, style = "requestTextStyle")
    @GetMapping("/api/v1/enterprises/{enterpriseId}/org-units")

    @PreAuthorize("hasAnyAuthority('SCOPE_enterprise.organization.read', 'SCOPE_enterprise.organizations.read')")
    @RawResponse
    ResponseEntity<ApiResponse<OrganizationTree>> list(@PathVariable String enterpriseId, @RequestParam(required = false) String parentId,
                                                        @RequestParam(required = false) String q, Authentication authentication, HttpServletRequest request) {
        return response(service.list(enterpriseId, parentId, q, authentication), request);
    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "unitId", style = "requestTextStyle")
    @GetMapping("/api/v1/enterprises/{enterpriseId}/org-units/{unitId}")

    @PreAuthorize("hasAnyAuthority('SCOPE_enterprise.organization.read', 'SCOPE_enterprise.organizations.read')")
    @RawResponse
    ResponseEntity<ApiResponse<OrganizationUnit>> detail(@PathVariable String enterpriseId, @PathVariable String unitId,
                                                          Authentication authentication, HttpServletRequest request) {
        try {
            OrganizationUnit body = service.detail(enterpriseId, unitId, authentication);
            return responseEntity(HttpStatus.OK, body, service.unitRevisionValue(enterpriseId, unitId), request);
        } catch (ResponseStatusException exception) {
            return failure(HttpStatus.NOT_FOUND, CommonReturnCode.NOT_FOUND, "Organization was not found");
        }
    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "unitId", style = "requestTextStyle")
    @GetMapping("/api/v1/enterprises/{enterpriseId}/org-units/{unitId}/members")

    @PreAuthorize("hasAnyAuthority('SCOPE_enterprise.organization.read', 'SCOPE_enterprise.organizations.read')")
    @RawResponse
    ResponseEntity<ApiResponse<OrganizationMemberList>> members(@PathVariable String enterpriseId, @PathVariable String unitId,
                                                                 Authentication authentication, HttpServletRequest request) {
        try {
            return response(service.members(enterpriseId, unitId, authentication), request);
        } catch (ResponseStatusException exception) {
            return failure(HttpStatus.NOT_FOUND, CommonReturnCode.NOT_FOUND, "Organization was not found");
        }
    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "unitId", style = "requestTextStyle")
    @GetMapping("/api/v1/enterprises/{enterpriseId}/org-units/{unitId}/audit")

    @PreAuthorize("hasAnyAuthority('SCOPE_enterprise.organization.read', 'SCOPE_enterprise.organizations.read')")
    @RawResponse
    ResponseEntity<ApiResponse<List<OrganizationDirectoryService.OrganizationAuditEvent>>> audit(@PathVariable String enterpriseId,
                                                                                                  @PathVariable String unitId, Authentication authentication) {
        return ResponseEntity.ok().header("X-Request-Id", requestId.currentRequestId())
                .body(ApiResponse.success(service.audit(enterpriseId, unitId, authentication), requestId.currentRequestId()));
    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @GetMapping("/api/v1/enterprises/{enterpriseId}/context")

    @PreAuthorize("hasAnyAuthority('SCOPE_enterprise.organization.read', 'SCOPE_enterprise.organizations.read')")
    @RawResponse
    ResponseEntity<ApiResponse<OrganizationDirectoryService.CurrentOrganizationContext>> currentContext(
            @PathVariable String enterpriseId, Authentication authentication) {
        return ResponseEntity.ok().header("X-Request-Id", requestId.currentRequestId())
                .body(ApiResponse.success(service.currentContext(enterpriseId, authentication), requestId.currentRequestId()));
    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "organizationId", required = false, nullable = true, style = "requestTextStyle")
    @PutMapping(value = "/api/v1/enterprises/{enterpriseId}/context", consumes = MediaType.APPLICATION_JSON_VALUE)

    @PreAuthorize("hasAnyAuthority('SCOPE_enterprise.organization.read', 'SCOPE_enterprise.organizations.read')")
    @RawResponse
    ResponseEntity<ApiResponse<OrganizationDirectoryService.CurrentOrganizationContext>> context(
            @PathVariable String enterpriseId, @RequestBody OrganizationContextRequest body, Authentication authentication) {
        try {
            return ResponseEntity.ok().header("X-Request-Id", requestId.currentRequestId())
                    .body(ApiResponse.success(service.selectContext(enterpriseId, body.organizationId(), authentication), requestId.currentRequestId()));
        } catch (ResponseStatusException exception) {
            return failure(HttpStatus.NOT_FOUND, CommonReturnCode.NOT_FOUND, "Organization was not found");
        }
    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "parentId", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "unitType", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "name", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "code", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "leaderMemberId", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "description", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "sortOrder", required = false, nullable = true, style = "requestIntegerStyle")
    @Field(param = "status", required = false, nullable = true, style = "requestTextStyle")
    @PostMapping(value = "/api/v1/enterprises/{enterpriseId}/org-units", consumes = MediaType.APPLICATION_JSON_VALUE)

    @PreAuthorize("hasAnyAuthority('SCOPE_enterprise.organization.write', 'SCOPE_enterprise.organizations.write')")
    @RawResponse
    ResponseEntity<ApiResponse<OrganizationUnit>> create(@PathVariable String enterpriseId, @RequestBody OrganizationUnitRequest body,
                                                          @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                                          Authentication authentication, HttpServletRequest request) {
        OrganizationUnit result = service.create(enterpriseId, body, key, requestId.currentRequestId(), authentication);
        return responseEntity(HttpStatus.CREATED, result, service.unitRevisionValue(enterpriseId, result.id()), request);
    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "unitId", style = "requestTextStyle")
    @Field(param = "parentId", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "unitType", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "name", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "code", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "leaderMemberId", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "description", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "sortOrder", required = false, nullable = true, style = "requestIntegerStyle")
    @Field(param = "status", required = false, nullable = true, style = "requestTextStyle")
    @PatchMapping(value = "/api/v1/enterprises/{enterpriseId}/org-units/{unitId}", consumes = MediaType.APPLICATION_JSON_VALUE)

    @PreAuthorize("hasAnyAuthority('SCOPE_enterprise.organization.write', 'SCOPE_enterprise.organizations.write')")
    @RawResponse
    ResponseEntity<ApiResponse<OrganizationUnit>> update(@PathVariable String enterpriseId, @PathVariable String unitId, @RequestBody OrganizationUnitRequest body,
                                                          @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
                                                          @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                                          Authentication authentication, HttpServletRequest request) {
        OrganizationUnit result = service.update(enterpriseId, unitId, body, ifMatch, key, requestId.currentRequestId(), authentication);
        return responseEntity(HttpStatus.OK, result, service.unitRevisionValue(enterpriseId, result.id()), request);
    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "unitId", style = "requestTextStyle")
    @DeleteMapping("/api/v1/enterprises/{enterpriseId}/org-units/{unitId}")

    @PreAuthorize("hasAnyAuthority('SCOPE_enterprise.organization.write', 'SCOPE_enterprise.organizations.write')")
    @RawResponse
    ResponseEntity<ApiResponse<Void>> delete(@PathVariable String enterpriseId, @PathVariable String unitId,
                                             @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
                                             @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                             Authentication authentication, HttpServletRequest request) {
        service.delete(enterpriseId, unitId, ifMatch, key, requestId.currentRequestId(), authentication);
        return ResponseEntity.noContent().header("X-Request-Id", requestId.currentRequestId()).build();
    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "memberIds", required = false, nullable = true, style = "requestStringsStyle")
    @Field(param = "organizationIds", style = "requestStringsStyle")
    @Field(param = "primaryOrganizationId", required = false, nullable = true, style = "requestTextStyle")
    @PutMapping(value = "/api/v1/enterprises/{enterpriseId}/org-assignments:batch", consumes = MediaType.APPLICATION_JSON_VALUE)

    @PreAuthorize("hasAnyAuthority('SCOPE_enterprise.organization.write', 'SCOPE_enterprise.organizations.write')")
    @RawResponse
    ResponseEntity<ApiResponse<OrganizationAssignmentBatchResult>> assignBatch(@PathVariable String enterpriseId, @RequestBody OrganizationAssignmentsRequest body,
                                                                                @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
                                                                                @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                                                                Authentication authentication, HttpServletRequest request) {
        OrganizationAssignmentBatchResult result = service.assign(enterpriseId, body, ifMatch, key, requestId.currentRequestId(), authentication);
        return responseEntity(HttpStatus.OK, result, result.revision(), request);
    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "memberId", style = "requestTextStyle")
    @GetMapping("/api/v1/enterprises/{enterpriseId}/members/{memberId}/org-assignments")
    @PreAuthorize("hasAnyAuthority('SCOPE_enterprise.organization.write', 'SCOPE_enterprise.organizations.write')")
    @RawResponse
    ResponseEntity<ApiResponse<OrganizationAssignmentBatchResult>> memberAssignments(@PathVariable String enterpriseId,
            @PathVariable String memberId, Authentication actor, HttpServletRequest request) {
        var current = service.memberAssignments(enterpriseId, memberId, actor);
        return responseEntity(HttpStatus.OK, current, current.revision(), request);
    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "memberId", style = "requestTextStyle")
    @Field(param = "memberIds", required = false, nullable = true, style = "requestStringsStyle")
    @Field(param = "organizationIds", style = "requestStringsStyle")
    @Field(param = "primaryOrganizationId", required = false, nullable = true, style = "requestTextStyle")
    @PutMapping(value = "/api/v1/enterprises/{enterpriseId}/members/{memberId}/org-assignments", consumes = MediaType.APPLICATION_JSON_VALUE)

    @PreAuthorize("hasAnyAuthority('SCOPE_enterprise.organization.write', 'SCOPE_enterprise.organizations.write')")
    @RawResponse
    ResponseEntity<ApiResponse<OrganizationAssignmentBatchResult>> assignMember(@PathVariable String enterpriseId, @PathVariable String memberId,
                                                                                 @RequestBody OrganizationAssignmentsRequest body,
                                                                                 @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
                                                                                 @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                                                                 Authentication authentication, HttpServletRequest request) {
        OrganizationAssignmentsRequest normalized = new OrganizationAssignmentsRequest(List.of(memberId), body.organizationIds(), body.primaryOrganizationId());
        return assignBatch(enterpriseId, normalized, ifMatch, key, authentication, request);
    }

    private ResponseEntity<ApiResponse<OrganizationTree>> response(OrganizationTree body, HttpServletRequest request) { return responseEntity(HttpStatus.OK, body, body.revision(), request); }
    private ResponseEntity<ApiResponse<OrganizationMemberList>> response(OrganizationMemberList body, HttpServletRequest request) { return responseEntity(HttpStatus.OK, body, body.revision(), request); }
    private <T> ResponseEntity<ApiResponse<T>> responseEntity(HttpStatus status, T body, String revision, HttpServletRequest request) {
        String etag = quote(revision);
        if (etag.equals(request.getHeader(HttpHeaders.IF_NONE_MATCH))) return ResponseEntity.status(HttpStatus.NOT_MODIFIED).eTag(etag).header("X-Request-Id", requestId.currentRequestId()).build();
        return ResponseEntity.status(status).eTag(etag).header("X-Request-Id", requestId.currentRequestId()).body(ApiResponse.success(body, requestId.currentRequestId()));
    }

    private <T> ResponseEntity<ApiResponse<T>> failure(HttpStatus status, ReturnCode code, String message) {
        return ResponseEntity.status(status).header("X-Request-Id", requestId.currentRequestId()).body(ApiResponse.<T>failure(code, message).withRequestId(requestId.currentRequestId()));
    }

    private static String quote(String value) { return "\"" + value + "\""; }

    record OrganizationContextRequest(String organizationId) {}
}
