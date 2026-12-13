package com.abluepoint.summer.sample.authorization.policy;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.annotation.FieldList;

import com.abluepoint.summer.common.error.CommonReturnCode;
import org.springframework.security.access.AccessDeniedException;
import java.util.function.Supplier;

import com.abluepoint.summer.common.error.SummerException;

import com.abluepoint.summer.common.response.ApiResponse;
import com.abluepoint.summer.mvc.api.RawResponse;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@PreAuthorize("isAuthenticated()")
class PolicyController {
    @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
    @java.lang.annotation.Target(java.lang.annotation.ElementType.METHOD)
    @Field(param = "name", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "code", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "description", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "policyType", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "definition", required = false, nullable = true, style = "requestObjectStyle")
    @Field(param = "definition.defaultDecision", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "definition.denyOverrides", required = false, nullable = true, style = "booleanStyle")
    @Field(param = "definition.defaultEffect", required = false, nullable = true, style = "requestTextStyle")
    @FieldList(param = "definition.rules", required = false, nullable = true, minSize = 0, maxSize = 10000, items = {
        @Field(param = "id", required = false, nullable = true, style = "requestTextStyle"),
        @Field(param = "effect", required = false, nullable = true, style = "requestTextStyle"),
        @Field(param = "subjects", required = false, nullable = true, style = "requestStringsStyle"),
        @Field(param = "resources", required = false, nullable = true, style = "requestStringsStyle"),
        @Field(param = "actions", required = false, nullable = true, style = "requestStringsStyle"),
        @Field(param = "conditions", required = false, nullable = true, style = "requestObjectStyle"),
        @Field(param = "riskLevels", required = false, nullable = true, style = "requestStringsStyle"),
        @Field(param = "riskThreshold", required = false, nullable = true, style = "requestTextStyle"),
        @Field(param = "minRisk", required = false, nullable = true, style = "requestTextStyle"),
        @Field(param = "maxRisk", required = false, nullable = true, style = "requestTextStyle"),
        @Field(param = "subject", required = false, nullable = true, style = "requestTextStyle"),
        @Field(param = "principal", required = false, nullable = true, style = "requestTextStyle"),
        @Field(param = "approvalRequired", required = false, nullable = true, style = "booleanStyle"),
        @Field(param = "priority", required = false, nullable = true, style = "requestIntegerStyle")
    })
    private @interface PolicyFields {}

    private final PolicyService service;
    private final RequestIdAccessor requestId;

    PolicyController(PolicyService service, RequestIdAccessor requestId) {
        this.service = service;
        this.requestId = requestId;
    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @GetMapping("/api/v1/enterprises/{enterpriseId}/policies")
    @RawResponse
    ResponseEntity<ApiResponse<List<PolicyView>>> list(@PathVariable String enterpriseId, Authentication auth) {
        return body(HttpStatus.OK, preserveAccessDenied(() -> service.list(enterpriseId, auth)), null);

    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @PolicyFields
    @PostMapping(value = "/api/v1/enterprises/{enterpriseId}/policies", consumes = MediaType.APPLICATION_JSON_VALUE)
    @RawResponse
    ResponseEntity<ApiResponse<PolicyView>> create(
            @PathVariable String enterpriseId,
            @RequestBody PolicyCreateRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            Authentication auth) {
        PolicyView view = preserveAccessDenied(() -> service.create(enterpriseId, request, idempotencyKey, rid(), auth));
        return body(HttpStatus.CREATED, view, view.version());

    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "policyId", style = "requestTextStyle")
    @GetMapping("/api/v1/enterprises/{enterpriseId}/policies/{policyId}")
    @RawResponse
    ResponseEntity<ApiResponse<PolicyDetailView>> detail(
            @PathVariable String enterpriseId, @PathVariable String policyId, Authentication auth) {
        PolicyDetailView view = preserveAccessDenied(() -> service.detailBundle(enterpriseId, policyId, auth));
        return body(HttpStatus.OK, view, view.policy().version());

    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "policyId", style = "requestTextStyle")
    @GetMapping("/api/v1/enterprises/{enterpriseId}/policies/{policyId}/versions")
    @RawResponse
    ResponseEntity<ApiResponse<List<PolicyVersionView>>> versions(
            @PathVariable String enterpriseId, @PathVariable String policyId, Authentication auth) {
        return body(HttpStatus.OK, preserveAccessDenied(() -> service.versions(enterpriseId, policyId, auth)), null);

    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "policyId", style = "requestTextStyle")
    @PolicyFields
    @PatchMapping(value = "/api/v1/enterprises/{enterpriseId}/policies/{policyId}/draft", consumes = MediaType.APPLICATION_JSON_VALUE)
    @RawResponse
    ResponseEntity<ApiResponse<PolicyView>> updateDraft(
            @PathVariable String enterpriseId,
            @PathVariable String policyId,
            @RequestBody PolicyDraftUpdateRequest request,
            @RequestHeader("If-Match") String ifMatch,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            Authentication auth) {
        PolicyView view = preserveAccessDenied(() -> service.updateDraft(enterpriseId, policyId, request, ifMatch, idempotencyKey, rid(), auth));
        return body(HttpStatus.OK, view, view.version());

    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "policyId", style = "requestTextStyle")
    @PostMapping("/api/v1/enterprises/{enterpriseId}/policies/{policyId}:validate")
    @RawResponse
    ResponseEntity<ApiResponse<PolicyValidationView>> validate(
            @PathVariable String enterpriseId,
            @PathVariable String policyId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            Authentication auth) {
        return body(HttpStatus.OK, preserveAccessDenied(() -> service.validate(enterpriseId, policyId, idempotencyKey, rid(), auth)), null);

    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "policyId", style = "requestTextStyle")
    @PostMapping("/api/v1/enterprises/{enterpriseId}/policies/{policyId}:publish")
    @RawResponse
    ResponseEntity<ApiResponse<PolicyView>> publish(
            @PathVariable String enterpriseId,
            @PathVariable String policyId,
            @RequestHeader("If-Match") String ifMatch,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            Authentication auth) {
        PolicyView view = preserveAccessDenied(() -> service.publish(enterpriseId, policyId, ifMatch, idempotencyKey, rid(), auth));
        return body(HttpStatus.OK, view, view.version());

    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "policyId", style = "requestTextStyle")
    @PostMapping("/api/v1/enterprises/{enterpriseId}/policies/{policyId}:pause")
    @RawResponse
    ResponseEntity<ApiResponse<PolicyView>> pause(
            @PathVariable String enterpriseId,
            @PathVariable String policyId,
            @RequestHeader("If-Match") String ifMatch,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            Authentication auth) {
        return lifecycle(enterpriseId, policyId, "PAUSED", ifMatch, idempotencyKey, auth);
    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "policyId", style = "requestTextStyle")
    @PostMapping("/api/v1/enterprises/{enterpriseId}/policies/{policyId}:revoke")
    @RawResponse
    ResponseEntity<ApiResponse<PolicyView>> revoke(
            @PathVariable String enterpriseId,
            @PathVariable String policyId,
            @RequestHeader("If-Match") String ifMatch,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            Authentication auth) {
        return lifecycle(enterpriseId, policyId, "REVOKED", ifMatch, idempotencyKey, auth);
    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "policyId", style = "requestTextStyle")
    @Field(param = "versionNo", required = false, nullable = true, style = "requestIntegerStyle")
    @PostMapping(value = "/api/v1/enterprises/{enterpriseId}/policies/{policyId}:rollback", consumes = MediaType.APPLICATION_JSON_VALUE)
    @RawResponse
    ResponseEntity<ApiResponse<PolicyView>> rollback(
            @PathVariable String enterpriseId,
            @PathVariable String policyId,
            @RequestBody PolicyRollbackRequest request,
            @RequestHeader("If-Match") String ifMatch,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            Authentication auth) {
        PolicyView view = preserveAccessDenied(() -> service.rollback(enterpriseId, policyId, request, ifMatch, idempotencyKey, rid(), auth));
        return body(HttpStatus.OK, view, view.version());

    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "policyId", style = "requestTextStyle")
    @PolicyFields
    @PostMapping(value = "/api/v1/enterprises/{enterpriseId}/policies/{policyId}:copy", consumes = MediaType.APPLICATION_JSON_VALUE)
    @RawResponse
    ResponseEntity<ApiResponse<PolicyView>> copy(
            @PathVariable String enterpriseId,
            @PathVariable String policyId,
            @RequestBody(required = false) PolicyCreateRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            Authentication auth) {
        PolicyView view = preserveAccessDenied(() -> service.copy(enterpriseId, policyId, request, idempotencyKey, rid(), auth));
        return body(HttpStatus.CREATED, view, view.version());

    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "policyId", style = "requestTextStyle")
    @GetMapping("/api/v1/enterprises/{enterpriseId}/policies/{policyId}/test-cases")
    @RawResponse
    ResponseEntity<ApiResponse<List<PolicyTestCaseView>>> testCases(
            @PathVariable String enterpriseId, @PathVariable String policyId, Authentication auth) {
        return body(HttpStatus.OK, preserveAccessDenied(() -> service.testCases(enterpriseId, policyId, auth)), null);

    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "policyId", style = "requestTextStyle")
    @Field(param = "name", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "input", required = false, nullable = true, style = "requestObjectStyle")
    @Field(param = "expectedDecision", required = false, nullable = true, style = "requestTextStyle")
    @PostMapping(value = "/api/v1/enterprises/{enterpriseId}/policies/{policyId}/test-cases", consumes = MediaType.APPLICATION_JSON_VALUE)
    @RawResponse
    ResponseEntity<ApiResponse<PolicyTestCaseView>> createTestCase(
            @PathVariable String enterpriseId,
            @PathVariable String policyId,
            @RequestBody PolicyTestCaseCreateRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            Authentication auth) {
        return body(HttpStatus.CREATED, preserveAccessDenied(() -> service.createTestCase(enterpriseId, policyId, request, idempotencyKey, rid(), auth)), null);

    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "policyId", style = "requestTextStyle")
    @PostMapping("/api/v1/enterprises/{enterpriseId}/policies/{policyId}:test")
    @RawResponse
    ResponseEntity<ApiResponse<List<PolicyTestCaseView>>> runTests(
            @PathVariable String enterpriseId,
            @PathVariable String policyId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            Authentication auth) {
        return body(HttpStatus.OK, preserveAccessDenied(() -> service.runTests(enterpriseId, policyId, idempotencyKey, rid(), auth)), null);

    }

    // Older callers send this hint. The evaluation service computes the decision from trusted identity and policy.
    @Field(param = "allow", required = false, nullable = true, style = "booleanStyle")
    @Field(param = "initiator", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "actor", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "effectiveSubject", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "enterpriseId", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "resource", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "action", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "risk", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "organizationId", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "requestId", required = false, nullable = true, style = "requestTextStyle")
    @PostMapping(value = "/internal/v1/authorization/evaluate", consumes = MediaType.APPLICATION_JSON_VALUE)
    @RawResponse
    ResponseEntity<ApiResponse<PolicyEvaluationView>> evaluate(
            @RequestBody PolicyEvaluationRequest request, Authentication auth) {
        return body(HttpStatus.OK, preserveAccessDenied(() -> service.evaluate(trustedIdentity(request, auth), auth)), null);

    }

    private PolicyEvaluationRequest trustedIdentity(PolicyEvaluationRequest request, Authentication auth) {
        if (!(auth instanceof org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken jwt)) {
            throw new org.springframework.security.access.AccessDeniedException("Trusted execution identity required");
        }
        String subject = jwt.getName();
        String initiator = claim(jwt, "initiator", subject);
        String actor = claim(jwt, "actor", subject);
        String effectiveSubject = claim(jwt, "effectiveSubject", subject);
        if (request != null && (!matches(request.initiator(), initiator)
                || !matches(request.actor(), actor)
                || !matches(request.effectiveSubject(), effectiveSubject))) {
            throw new org.springframework.security.access.AccessDeniedException("Evaluation identity does not match trusted caller");
        }
        if (request == null) {
            throw SummerException.withMessage(PolicyReturnCode.INVALID, "Evaluation request is required");
        }
        return new PolicyEvaluationRequest(initiator, actor, effectiveSubject, request.enterpriseId(),
                request.resource(), request.action(), request.risk(), request.organizationId(), request.requestId());
    }

    private static String claim(org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken jwt,
                                String name, String fallback) {
        Object value = jwt.getToken().getClaims().get(name);
        return value == null || String.valueOf(value).isBlank() ? fallback : String.valueOf(value);
    }

    private static boolean matches(String supplied, String trusted) {
        return supplied == null || supplied.isBlank() || supplied.equals(trusted);
    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "policyId", style = "requestTextStyle")
    @GetMapping("/api/v1/enterprises/{enterpriseId}/policies/{policyId}/audit")
    @RawResponse
    ResponseEntity<ApiResponse<List<java.util.Map<String, Object>>>> audit(
            @PathVariable String enterpriseId, @PathVariable String policyId, Authentication auth) {
        return body(HttpStatus.OK, preserveAccessDenied(() -> service.audit(enterpriseId, policyId, auth)), null);

    }

    private ResponseEntity<ApiResponse<PolicyView>> lifecycle(
            String enterpriseId, String policyId, String state, String ifMatch, String idempotencyKey, Authentication auth) {
        PolicyView view = preserveAccessDenied(() -> service.lifecycle(enterpriseId, policyId, state, ifMatch, idempotencyKey, rid(), auth));
        return body(HttpStatus.OK, view, view.version());

    }

    private String rid() {
        return requestId.currentRequestId();
    }

    private <T> ResponseEntity<ApiResponse<T>> body(HttpStatus status, T value, Long version) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status).header("X-Request-Id", rid());
        if (version != null) {
            builder.eTag("\"" + version + "\"");
        }
        return builder.body(ApiResponse.success(value, rid()));
    }

    /** Preserve this application's original security message without changing the native service contract. */
    private <T> T preserveAccessDenied(Supplier<T> action) {
        try {
            return action.get();
        } catch (AccessDeniedException denied) {
            throw SummerException.withMessage(CommonReturnCode.FORBIDDEN, denied.getMessage(), denied);
        }
    }
}
