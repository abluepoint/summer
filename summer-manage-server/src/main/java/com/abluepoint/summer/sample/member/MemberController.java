package com.abluepoint.summer.sample.member;

import com.abluepoint.summer.mvc.error.MvcReturnCode;
import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.validate.FieldValidationException;
import com.abluepoint.summer.sample.enterprise.DirectoryReturnCode;

import com.abluepoint.summer.common.response.ApiResponse;
import com.abluepoint.summer.mvc.api.RawResponse;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
class MemberController implements FieldValidationException.Mapper {
    @Override
    public FieldValidationException mapFieldFailure(String action, FieldValidationException failure) {
        if (!"list".equals(action) || failure.violations().stream()
                .noneMatch(v -> List.of("page", "size", "pageSize").contains(v.field()))) return failure;
        // Directory clients expect a single combined paging error with no per-field details.
        return new FieldValidationException(DirectoryReturnCode.REQUEST_REJECTED, List.of(), MemberService.INVALID_PAGE, null);
    }

    @org.springframework.web.bind.annotation.ExceptionHandler(org.springframework.web.server.ResponseStatusException.class)
    @RawResponse
    ResponseEntity<ApiResponse<Void>> statusFailure(org.springframework.web.server.ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode()).header("X-Request-Id", requestId.currentRequestId())
                .body(ApiResponse.<Void>failure(error.getStatusCode().value() == 400
                                ? DirectoryReturnCode.REQUEST_REJECTED : MvcReturnCode.forStatus(error.getStatusCode().value()),
                        error.getReason() == null ? "Directory resource was not found" : error.getReason())
                        .withRequestId(requestId.currentRequestId()));
    }

    private final MemberService service;
    private final RequestIdAccessor requestId;
    MemberController(MemberService service, RequestIdAccessor requestId) { this.service = service; this.requestId = requestId; }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "subject", style = "memberSubjectStyle")
    @Field(param = "displayName", style = "customerDisplayNameStyle")
    @Field(param = "email", style = "memberEmailStyle")
    @PostMapping(value = "/api/v1/enterprises/{enterpriseId}/members", consumes = "application/json")

    @PreAuthorize("hasAuthority('SCOPE_enterprise.members.write')")
    @RawResponse
    ResponseEntity<ApiResponse<MemberDetail>> create(@PathVariable String enterpriseId,
            @jakarta.validation.Valid @RequestBody MemberCreateRequest body,
            @RequestHeader("Idempotency-Key") String key, Authentication auth) {
        MemberDetail result = service.create(enterpriseId, body, key, requestId.currentRequestId(), auth);
        return ResponseEntity.status(201).eTag(quote(result.revision())).header("X-Request-Id", requestId.currentRequestId())
                .body(ApiResponse.success(result, requestId.currentRequestId()));
    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "page", required = false, style = "memberPageStyle")
    @Field(param = "size", required = false, style = "memberPageSizeStyle")
    @Field(param = "pageSize", required = false, style = "memberPageSizeStyle")
    @Field(param = "q", required = false, style = "requestTextStyle")
    @Field(param = "search", required = false, style = "requestTextStyle")
    @Field(param = "status", required = false, style = "requestTextStyle")
    @GetMapping("/api/v1/enterprises/{enterpriseId}/members")

    @PreAuthorize("hasAuthority('SCOPE_enterprise.members.read')")
    @RawResponse
    ResponseEntity<ApiResponse<MemberPage>> list(@PathVariable String enterpriseId, @RequestParam(defaultValue = "0") int page, @RequestParam(required = false) Integer size, @RequestParam(required = false) Integer pageSize, @RequestParam(required = false) String q, @RequestParam(required = false) String search, @RequestParam(required = false) String status, Authentication auth, HttpServletRequest request) {
        MemberPage body = service.list(enterpriseId, page, size != null ? size : (pageSize != null ? pageSize : 20), q != null ? q : search, status, auth);
        if (quote(body.revision()).equals(request.getHeader(HttpHeaders.IF_NONE_MATCH))) {
            return ResponseEntity.status(304).eTag(quote(body.revision())).header("X-Request-Id", requestId.currentRequestId()).build();
        }
        return ResponseEntity.ok().eTag(quote(body.revision())).header("X-Request-Id", requestId.currentRequestId()).body(ApiResponse.success(body, requestId.currentRequestId()));
    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "memberId", style = "requestTextStyle")
    @GetMapping("/api/v1/enterprises/{enterpriseId}/members/{memberId}")

    @PreAuthorize("hasAuthority('SCOPE_enterprise.members.read')")
    @RawResponse
    ResponseEntity<ApiResponse<MemberDetail>> detail(@PathVariable String enterpriseId, @PathVariable String memberId, Authentication auth, HttpServletRequest request) {
        MemberDetail body = service.detail(enterpriseId, memberId, auth);
        if (quote(body.revision()).equals(request.getHeader(HttpHeaders.IF_NONE_MATCH))) {
            return ResponseEntity.status(304).eTag(quote(body.revision())).header("X-Request-Id", requestId.currentRequestId()).build();
        }
        return ResponseEntity.ok().eTag(quote(body.revision())).header("X-Request-Id", requestId.currentRequestId()).body(ApiResponse.success(body, requestId.currentRequestId()));
    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "memberId", style = "requestTextStyle")
    @PostMapping("/api/v1/enterprises/{enterpriseId}/members/{memberId}:disable")

    @PreAuthorize("hasAuthority('SCOPE_enterprise.members.write')")
    @RawResponse
    ResponseEntity<ApiResponse<MemberDetail>> disable(@PathVariable String enterpriseId, @PathVariable String memberId, @RequestHeader(HttpHeaders.IF_MATCH) String ifMatch, @RequestHeader("Idempotency-Key") String idempotencyKey, Authentication auth, HttpServletRequest request) { return change(enterpriseId, memberId, "DISABLED", ifMatch, idempotencyKey, auth); }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "memberId", style = "requestTextStyle")
    @PostMapping("/api/v1/enterprises/{enterpriseId}/members/{memberId}:enable")

    @PreAuthorize("hasAuthority('SCOPE_enterprise.members.write')")
    @RawResponse
    ResponseEntity<ApiResponse<MemberDetail>> enable(@PathVariable String enterpriseId, @PathVariable String memberId, @RequestHeader(HttpHeaders.IF_MATCH) String ifMatch, @RequestHeader("Idempotency-Key") String idempotencyKey, Authentication auth, HttpServletRequest request) { return change(enterpriseId, memberId, "ACTIVE", ifMatch, idempotencyKey, auth); }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "memberId", style = "requestTextStyle")
    @PostMapping("/api/v1/enterprises/{enterpriseId}/members/{memberId}:leave")

    @PreAuthorize("hasAuthority('SCOPE_enterprise.members.write')")
    @RawResponse
    ResponseEntity<ApiResponse<MemberDetail>> leave(@PathVariable String enterpriseId, @PathVariable String memberId, @RequestHeader(HttpHeaders.IF_MATCH) String ifMatch, @RequestHeader("Idempotency-Key") String idempotencyKey, Authentication auth) { return change(enterpriseId, memberId, "RESIGNED", ifMatch, idempotencyKey, auth); }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "memberId", style = "requestTextStyle")
    @PostMapping("/api/v1/enterprises/{enterpriseId}/members/{memberId}:resign")

    @PreAuthorize("hasAuthority('SCOPE_enterprise.members.write')")
    @RawResponse
    ResponseEntity<ApiResponse<MemberDetail>> resign(@PathVariable String enterpriseId, @PathVariable String memberId, @RequestHeader(HttpHeaders.IF_MATCH) String ifMatch, @RequestHeader("Idempotency-Key") String idempotencyKey, Authentication auth) { return change(enterpriseId, memberId, "RESIGNED", ifMatch, idempotencyKey, auth); }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "memberId", style = "requestTextStyle")
    @GetMapping("/api/v1/enterprises/{enterpriseId}/members/{memberId}/audit")

    @PreAuthorize("hasAuthority('SCOPE_enterprise.members.read')")
    @RawResponse
    ResponseEntity<ApiResponse<List<MemberService.AuditEvent>>> audit(@PathVariable String enterpriseId, @PathVariable String memberId, Authentication auth) {
        return ResponseEntity.ok(ApiResponse.success(service.audit(enterpriseId, memberId, auth), requestId.currentRequestId()));
    }

    private ResponseEntity<ApiResponse<MemberDetail>> change(String e, String m, String s, String ifMatch, String idempotencyKey, Authentication a) {
        MemberDetail b = service.changeStatus(e, m, s, ifMatch, idempotencyKey, requestId.currentRequestId(), a);
        return ResponseEntity.ok().eTag(quote(b.revision())).body(ApiResponse.success(b, requestId.currentRequestId()));
    }

    private static String quote(String v) { return "\"" + v + "\""; }
}

record MemberCreateRequest(
        @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 128) String subject,
        @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 200) String displayName,
        @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Email @jakarta.validation.constraints.Size(max = 254) String email) {}
