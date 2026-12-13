package com.abluepoint.summer.sample.key;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.validate.FieldValidationException;
import org.springframework.security.core.context.SecurityContextHolder;
import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.error.SampleTransportReturnCode;
import com.abluepoint.summer.common.response.ApiResponse;
import com.abluepoint.summer.mvc.api.RawResponse;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import com.abluepoint.summer.security.audit.SecurityAuditLogger;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

import java.util.List;
import java.util.Map;

@RestController
@ConditionalOnBean(MysqlSummerKeyStore.class)
class KeyCapabilityController implements FieldValidationException.Mapper {
    @Override
    @PreAuthorize("hasAuthority('SCOPE_security.key.rotate')")
    public FieldValidationException mapFieldFailure(String action, FieldValidationException failure) {
        if (!"rotate".equals(action) || failure.violations().stream().noneMatch(v -> "retentionDays".equals(v.field())))
            return failure;
        // The interceptor stops the request before rotate() can record its normal failure audit.
        auditFailure(SecurityContextHolder.getContext().getAuthentication(), KeyReturnCode.ROTATION_INVALID.messageKey());
        return new FieldValidationException(KeyReturnCode.ROTATION_INVALID, failure.violations(),
                "retentionDays must be between 1 and 365", null);
    }


    private final MysqlSummerKeyStore store;
    private final AutomaticKeyRotationService automaticRotation;
    private final RequestIdAccessor requestId;
    private final SecurityAuditLogger auditLogger;

    KeyCapabilityController(MysqlSummerKeyStore store, AutomaticKeyRotationService automaticRotation,
                            RequestIdAccessor requestId, SecurityAuditLogger auditLogger) {
        this.store = store; this.automaticRotation = automaticRotation; this.requestId = requestId; this.auditLogger = auditLogger;
    }

    @GetMapping("/api/security/keys")
    @RawResponse
    @PreAuthorize("hasAuthority('SCOPE_security.key.read')")
    ResponseEntity<ApiResponse<Map<String, Object>>> list(Authentication authentication) {
        List<Map<String, Object>> items = store.metadata();
        auditLogger.record("security_key_metadata_read", authentication.getName(),
                Map.of("requestId", requestId.currentRequestId(), "count", items.size()));
        return ResponseEntity.ok().eTag("\"" + store.currentVersion() + "\"")
                .header("X-Request-Id", requestId.currentRequestId())
                .body(ApiResponse.success(Map.of("items", items, "rotation", automaticRotation.status()), requestId.currentRequestId()));
    }

    @Field(param = "retentionDays", style = "retentionDaysStyle")
    @PostMapping("/api/security/keys:rotate")
    @RawResponse
    @PreAuthorize("hasAuthority('SCOPE_security.key.rotate')")
    ResponseEntity<ApiResponse<Map<String, Object>>> rotate(@RequestBody RotationRequest body,
                                                              @RequestHeader("If-Match") String ifMatch,
                                                              @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                                              Authentication authentication) {
        try {
            int expected = Integer.parseInt(ifMatch.replace("\"", ""));
            MysqlSummerKeyStore.Rotation result = store.rotate(body == null ? 0 : body.retentionDays(), expected, idempotencyKey);
            auditLogger.record("security_key_rotated", authentication.getName(),
                    Map.of("requestId", requestId.currentRequestId(), "activeKid", result.activeKid(),
                            "version", result.version(), "retentionDays", result.retentionDays()));
            return ResponseEntity.ok().eTag("\"" + result.version() + "\"")
                    .header("X-Request-Id", requestId.currentRequestId())
                    .body(ApiResponse.success(Map.of("activeKid", result.activeKid(), "version", result.version(),
                            "retentionDays", result.retentionDays()), requestId.currentRequestId()));
        } catch (NumberFormatException e) {
            auditFailure(authentication, "SUMMER_KEY_ROTATION_INVALID");
            throw SummerException.withMessage(KeyReturnCode.ROTATION_INVALID, "If-Match must contain a key version", e);
        } catch (Exception e) {
            if (e instanceof SummerException failure && (failure.returnCode() == KeyReturnCode.ROTATION_INVALID
                    || failure.returnCode() == SampleTransportReturnCode.PRECONDITION_FAILED)) {
                auditFailure(authentication, failure.returnCode().messageKey());
                throw failure;
            }
            auditLogger.record("security_key_rotation_failed", authentication.getName(),
                    Map.of("requestId", requestId.currentRequestId(), "result", "FAILED"));
            throw SummerException.withMessage(CommonReturnCode.INTERNAL_ERROR, "Key rotation failed", e);
        }
    }

    private void auditFailure(Authentication authentication, String code) {
        auditLogger.record("security_key_rotation_failed", authentication.getName(),
                Map.of("requestId", requestId.currentRequestId(), "result", code));
    }

    record RotationRequest(int retentionDays) {}
}
