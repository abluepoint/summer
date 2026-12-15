package com.abluepoint.summer.sample.physicalconnection;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.auditledger.AuditLedgerReturnCode;
import com.abluepoint.summer.sample.auditledger.AuditLedgerService;
import com.abluepoint.summer.sample.auditledger.ExecutionEvidence;
import com.abluepoint.summer.sample.connection.ConnectionServicePort;
import com.abluepoint.summer.sample.connection.ConnectionSession;
import com.abluepoint.summer.sample.connection.ConnectionSessionRequest;
import com.abluepoint.summer.sample.connection.ExecutionStatusReceipt;
import com.abluepoint.summer.sample.connection.McpProviderResult;
import com.abluepoint.summer.sample.connection.ResourceToken;
import com.abluepoint.summer.sample.connection.ResourceTokenRequest;
import com.abluepoint.summer.sample.mcpauthorization.McpAuthorizationService;
import com.abluepoint.summer.sample.mcpauthorization.McpAuthorizationReturnCode;
import com.abluepoint.summer.sample.mcpauthorization.PublicPermitSnapshot;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;
import java.time.Duration;

@Service
final class PhysicalExecutionService {
    private final McpAuthorizationService auth;
    private final AuditLedgerService audit;
    private final ConnectionServicePort connectionPort;
    private final Map<String, PhysicalExecutionView> attempts = new HashMap<>();

    PhysicalExecutionService(McpAuthorizationService auth, AuditLedgerService audit, ConnectionServicePort connectionPort) {
        this.auth = auth;
        this.audit = audit;
        this.connectionPort = connectionPort;
    }

    synchronized PhysicalExecutionView invoke(String connectionId, String tool, String serviceId,
                                               PhysicalInvokeRequest request, Authentication authentication) {
        if (!(authentication instanceof JwtAuthenticationToken jwt)
                || !Boolean.TRUE.equals(jwt.getToken().getClaimAsBoolean("service_trust_verified"))
                || !serviceId.equals(jwt.getToken().getClaimAsString("connection_service_id"))) {
            throw new AccessDeniedException("Connection service trust denied");
        }
        if (request == null || blank(request.permitId()) || blank(request.executionAttemptId())
                || blank(request.schemaDigest()) || blank(request.argumentsDigest()) || blank(request.sessionRef())) {
            throw SummerException.withMessage(PhysicalExecutionReturnCode.INVALID, "permit, attempt, digests and session are required");
        }
        String attemptKey = request.permitId() + ":" + request.executionAttemptId();
        PhysicalExecutionView prior = attempts.get(attemptKey);
        if (prior != null) {
            if (!prior.sessionRef().equals(request.sessionRef())) {
                throw SummerException.withMessage(PhysicalExecutionReturnCode.CONFLICT, "Execution session mismatch");
            }
            return prior;
        }
        PublicPermitSnapshot permit;
        try {
            permit = auth.snapshot(request.permitId());
        } catch (SummerException failure) {
            throw permitFailure(failure);
        }
        if (!permit.connectionServiceId().equals(serviceId) || !permit.externalConnectionId().equals(connectionId)
                || !permit.toolName().equals(tool) || !permit.schemaDigest().equals(request.schemaDigest())
                || !permit.argumentsDigest().equals(request.argumentsDigest())) {
            throw SummerException.withMessage(PhysicalExecutionReturnCode.CONFLICT, "Permit binding mismatch");
        }
        try {
            auth.claimForExecution(request.permitId(), request.executionAttemptId(), authentication);
        } catch (SummerException failure) {
            throw permitFailure(failure);
        }
        int retries = request.maxRetries() == null ? 0 : Math.max(0, Math.min(3, request.maxRetries()));
        long timeout = request.timeoutMs() == null ? 1000 : request.timeoutMs();
        ResourceToken token = connectionPort.acquireResourceToken(new ResourceTokenRequest(
                permit.enterpriseId(), serviceId, connectionId, permit.audience(), permit.audience(), permit.permitId()));
        ConnectionSession session = connectionPort.openSession(new ConnectionSessionRequest(
                permit.enterpriseId(), serviceId, connectionId, permit.audience(), token.tokenRef(), request.sessionRef()));
        McpProviderResult provider = connectionPort.invoke(new com.abluepoint.summer.sample.connection.McpProviderRequest(
                "remote-" + request.executionAttemptId(), session.sessionRef(), tool,
                request.schemaDigest(), request.argumentsDigest(), Duration.ofMillis(timeout), retries));
        String status = provider.status();
        PhysicalExecutionView output = new PhysicalExecutionView(permit.invocationId(), permit.permitId(),
                request.executionAttemptId(), tool, status, request.sessionRef(), retries + 1,
                provider.resultDigest(), provider.remoteRequestRef());
        attempts.put(attemptKey, output);
        try {
            audit.recordExecution(new ExecutionEvidence(permit.enterpriseId(), permit.invocationId(), request.executionAttemptId(),
                    jwt.getToken().getClaimAsString("initiator_principal_id"), permit.actorPrincipalId(),
                    permit.effectiveSubjectPrincipalId(), permit.actorInstanceId(), null, permit.connectionRevision(),
                    permit.permitId(), null, permit.toolId(), permit.externalConnectionId(), "mcp.invoke", "ALLOW", "AUTHORIZED",
                    status, output.resultDigest() == null ? "sha256:unknown" : output.resultDigest(), output.remoteRequestRef(), null,
                    output.sessionRef()), authentication);
        } catch (SummerException failure) {
            if (failure.returnCode().code() == CommonReturnCode.IDEMPOTENCY_CONFLICT.code()) {
                throw SummerException.withMessage(PhysicalExecutionReturnCode.CONFLICT, failure.explicitMessage(), failure);
            }
            if (failure.returnCode() == AuditLedgerReturnCode.EVENT_IMMUTABLE) {
                throw SummerException.withMessage(CommonReturnCode.INTERNAL_ERROR, failure.explicitMessage(), failure);
            }
            throw new SummerException(CommonReturnCode.INTERNAL_ERROR, failure);
        }
        connectionPort.publish(new ExecutionStatusReceipt(permit.invocationId(), request.executionAttemptId(),
                output.sessionRef(), status, output.resultDigest(), output.remoteRequestRef(), provider.latencyMs(),
                java.time.Instant.now()));
        return output;
    }

    private static SummerException permitFailure(SummerException failure) {
        if (failure.returnCode() == McpAuthorizationReturnCode.CONFLICT) {
            return SummerException.withMessage(PhysicalExecutionReturnCode.CONFLICT, failure.explicitMessage(), failure);
        }
        return new SummerException(CommonReturnCode.INTERNAL_ERROR, failure);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
