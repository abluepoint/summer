package com.abluepoint.summer.sample.systemparameter;

import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.mvc.validate.FieldValidationException;
import com.abluepoint.summer.sample.authorization.BusinessDataScopes;
import com.abluepoint.summer.sample.cache.VersionedTwoLevelCache;
import com.abluepoint.summer.sample.customer.CustomerAuditService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;

@Service
class SystemParameterReleaseService {
    private final SystemParameterRepository parameters;
    private final SystemParameterVersionRepository versions;
    private final ObjectMapper objectMapper;
    private final SystemParameterEventService events;
    private final VersionedTwoLevelCache cache;
    private final CustomerAuditService audit;
    private final BusinessDataScopes dataScopes;

    SystemParameterReleaseService(SystemParameterRepository parameters, SystemParameterVersionRepository versions,
                                  ObjectMapper objectMapper, SystemParameterEventService events,
                                  VersionedTwoLevelCache cache, CustomerAuditService audit,
                                  BusinessDataScopes dataScopes) {
        this.parameters = parameters;
        this.versions = versions;
        this.objectMapper = objectMapper;
        this.events = events;
        this.cache = cache;
        this.audit = audit;
        this.dataScopes = dataScopes;
    }

    @Transactional
    void recordInitial(SystemParameterEntity parameter, Authentication authentication, BusinessDataScopes.Filter scope) {
        if (versions.findByTenantIdAndParameterKeyAndRevision(parameter.tenantId(), parameter.key(), 0).isPresent()) return;
        try {
            persistVersion(parameter, scope, new SystemParameterVersionEntity(parameter.tenantId(), parameter.key(), 0,
                    SystemParameterReleaseState.PUBLISHED, serialize(snapshot(parameter)), parameter.version(),
                    "initial:" + parameter.id(), principal(authentication)));
        } catch (DataIntegrityViolationException ignored) {
            // Another request recorded the baseline; the current parameter is still authoritative.
        }
    }

    @Transactional
    SystemParameterReleaseResult draft(String key, SystemParameterDraftRequest request, String requestId,
                                       Authentication authentication) {
        return dataScopes.write(Domain.platform().id(), "system-parameters", java.util.Set.of("update"), authentication, ranges -> {
        var scope = ranges.get("update");
        SystemParameterEntity parameter = current(key, scope);
        String idempotency = idempotency(request == null ? null : request.idempotencyKey());
        var existing = versions.findByTenantIdAndParameterKeyAndIdempotencyKey(parameter.tenantId(), key, idempotency);
        String fingerprint = fingerprint(SystemParameterReleaseState.DRAFT, authentication,
                request.baseVersion(), request.value(), request.pattern(), request.description());
        if (existing.isPresent()) return replay(parameter, existing.get(), SystemParameterReleaseState.DRAFT, authentication, fingerprint);
        if (request == null || request.baseVersion() == null || request.baseVersion() != parameter.version()) {
            throw new SummerException(SystemParameterReturnCode.VERSION_CONFLICT);
        }
        SystemParameterSnapshot snapshot = merge(parameter, request);
        validate(snapshot);
        recordInitial(parameter, authentication, scope);
        SystemParameterVersionEntity saved = persistVersion(parameter, scope, new SystemParameterVersionEntity(parameter.tenantId(), key,
                nextRevision(parameter.tenantId(), key), SystemParameterReleaseState.DRAFT, serialize(snapshot.forRequest(fingerprint)), parameter.version(),
                idempotency, principal(authentication)));
        audit.recordTenantResourceSuccess(Domain.platform().id(), "system-parameter:" + key, "SYSTEM_PARAMETER_DRAFT_SAVED", requestId, authentication);
        return result(parameter, saved);
            });
    }

    @Transactional
    SystemParameterReleaseResult publish(String key, SystemParameterReleaseCommand command, String requestId,
                                         Authentication authentication) {
        return dataScopes.write(Domain.platform().id(), "system-parameters", java.util.Set.of("update"), authentication, ranges -> {
        var scope = ranges.get("update");
        SystemParameterEntity parameter = current(key, scope);
        String idempotency = idempotency(command == null ? null : command.idempotencyKey());
        var existing = versions.findByTenantIdAndParameterKeyAndIdempotencyKey(parameter.tenantId(), key, idempotency);
        String fingerprint = fingerprint(SystemParameterReleaseState.PUBLISHED, authentication,
                command.expectedVersion(), command.revision());
        if (existing.isPresent()) return replay(parameter, existing.get(), SystemParameterReleaseState.PUBLISHED, authentication, fingerprint);
        checkExpected(parameter, command);
        SystemParameterVersionEntity draft = version(parameter.tenantId(), key, command.revision());
        if (draft.state() != SystemParameterReleaseState.DRAFT) throw SummerException.withMessage(SystemParameterReturnCode.VERSION_CONFLICT, "Only a draft can be published");
        SystemParameterSnapshot snapshot = readSnapshot(draft.snapshotJson());
        validate(snapshot);
        return apply(parameter, snapshot.forRequest(fingerprint), SystemParameterReleaseState.PUBLISHED, "SYSTEM_PARAMETER_PUBLISHED",
                requestId, authentication, idempotency, scope);
            });
    }

    @Transactional
    SystemParameterReleaseResult rollback(String key, SystemParameterReleaseCommand command, String requestId,
                                          Authentication authentication) {
        return dataScopes.write(Domain.platform().id(), "system-parameters", java.util.Set.of("update"), authentication, ranges -> {
        var scope = ranges.get("update");
        SystemParameterEntity parameter = current(key, scope);
        String idempotency = idempotency(command == null ? null : command.idempotencyKey());
        var existing = versions.findByTenantIdAndParameterKeyAndIdempotencyKey(parameter.tenantId(), key, idempotency);
        String fingerprint = fingerprint(SystemParameterReleaseState.ROLLED_BACK, authentication,
                command.expectedVersion(), command.revision());
        if (existing.isPresent()) return replay(parameter, existing.get(), SystemParameterReleaseState.ROLLED_BACK, authentication, fingerprint);
        checkExpected(parameter, command);
        SystemParameterVersionEntity target = version(parameter.tenantId(), key, command.revision());
        if (target.state() == SystemParameterReleaseState.DRAFT) throw SummerException.withMessage(SystemParameterReturnCode.VERSION_CONFLICT, "Draft versions cannot be rolled back to");
        SystemParameterSnapshot snapshot = readSnapshot(target.snapshotJson());
        validate(snapshot);
        return apply(parameter, snapshot.forRequest(fingerprint), SystemParameterReleaseState.ROLLED_BACK, "SYSTEM_PARAMETER_ROLLED_BACK",
                requestId, authentication, idempotency, scope);
            });
    }

    @Transactional
    SystemParameterReleaseResult deactivate(String key, SystemParameterReleaseCommand command, String requestId,
                                            Authentication authentication) {
        return dataScopes.write(Domain.platform().id(), "system-parameters", java.util.Set.of("update"), authentication, ranges -> {
        var scope = ranges.get("update");
        SystemParameterEntity parameter = current(key, scope);
        String idempotency = idempotency(command == null ? null : command.idempotencyKey());
        var existing = versions.findByTenantIdAndParameterKeyAndIdempotencyKey(parameter.tenantId(), key, idempotency);
        String fingerprint = fingerprint(SystemParameterReleaseState.INACTIVE, authentication,
                command.expectedVersion(), command.revision());
        if (existing.isPresent()) return replay(parameter, existing.get(), SystemParameterReleaseState.INACTIVE, authentication, fingerprint);
        checkExpected(parameter, command);
        SystemParameterSnapshot current = snapshot(parameter);
        SystemParameterSnapshot inactive = new SystemParameterSnapshot(current.type(), current.value(), current.pattern(), current.description(),
                SystemParameterStatus.INACTIVE);
        return apply(parameter, inactive.forRequest(fingerprint), SystemParameterReleaseState.INACTIVE, "SYSTEM_PARAMETER_DISABLED",
                requestId, authentication, idempotency, scope);
            });
    }

    @Transactional(readOnly = true)
    SystemParameterVersionPage versions(String key, Authentication authentication) {
        return dataScopes.read(Domain.platform().id(), "system-parameters", "read", authentication, scope -> {
        SystemParameterEntity parameter = current(key, scope);
        List<SystemParameterVersionEntity> rows = versions.findAllByTenantIdAndParameterKeyOrderByRevisionAsc(parameter.tenantId(), key);
        SystemParameterReleaseState currentState = parameter.status() == SystemParameterStatus.INACTIVE
                ? SystemParameterReleaseState.INACTIVE : SystemParameterReleaseState.PUBLISHED;
        return new SystemParameterVersionPage(rows.stream().map(row -> view(row, parameter.version())).toList(),
                parameter.version(), currentState);
            });
    }

    private SystemParameterReleaseResult apply(SystemParameterEntity parameter, SystemParameterSnapshot snapshot,
                                               SystemParameterReleaseState state, String eventType, String requestId,
                                               Authentication authentication, String idempotency, BusinessDataScopes.Filter scope) {
        parameter.update(serialize(snapshot.value()), snapshot.pattern(), snapshot.description(), snapshot.status());
        try {
            SystemParameterEntity saved = dataScopes.update(scope, SystemParameterEntity.class, parameter, parameter.id(),
                    "version", parameter.version(), SystemParameterService.updateValues(parameter));
            SystemParameterVersionEntity release = persistVersion(saved, scope, new SystemParameterVersionEntity(
                    parameter.tenantId(), parameter.key(), nextRevision(parameter.tenantId(), parameter.key()), state, serialize(snapshot), saved.version(),
                    idempotency, principal(authentication)));
            events.enqueue(saved, eventType, requestId);
            cache.changed("system-parameter", parameter.key());
            audit.recordTenantResourceSuccess(Domain.platform().id(), "system-parameter:" + parameter.key(), eventType, requestId, authentication);
            return result(saved, release);
        } catch (ObjectOptimisticLockingFailureException exception) {
            throw new SummerException(SystemParameterReturnCode.VERSION_CONFLICT, exception);
        }
    }

    private SystemParameterEntity current(String key, BusinessDataScopes.Filter scope) {
        return parameters.findScoped(key, scope)
                .orElseThrow(() -> SummerException.withMessage(CommonReturnCode.NOT_FOUND, "System parameter not found: " + key));
    }

    private SystemParameterVersionEntity persistVersion(SystemParameterEntity parent, BusinessDataScopes.Filter scope,
                                                          SystemParameterVersionEntity row) {
        java.util.Map<String,Object> values = new java.util.LinkedHashMap<>();
        values.put("id", row.id()); values.put("tenant_id", row.tenantId()); values.put("parameter_key", row.parameterKey());
        values.put("revision", row.revision()); values.put("state", row.state().name()); values.put("snapshot_json", row.snapshotJson());
        values.put("base_version", row.baseVersion()); values.put("idempotency_key", row.idempotencyKey());
        values.put("principal", row.principal()); values.put("created_at", java.sql.Timestamp.from(row.createdAt()));
        dataScopes.insertParameterVersion(scope, parent.id(), values);
        return versions.findById(row.id()).orElseThrow();
    }

    private SystemParameterVersionEntity version(String tenant, String key, Long revision) {
        if (revision == null || revision < 0) throw invalidRelease("revision is required");
        return versions.findByTenantIdAndParameterKeyAndRevision(tenant, key, revision)
                .orElseThrow(() -> SummerException.withMessage(CommonReturnCode.NOT_FOUND, "System parameter version not found: " + key + ":" + revision));
    }

    private void checkExpected(SystemParameterEntity parameter, SystemParameterReleaseCommand command) {
        if (command == null || command.expectedVersion() == null || command.expectedVersion() != parameter.version()) {
            throw new SummerException(SystemParameterReturnCode.VERSION_CONFLICT);
        }
    }

    private long nextRevision(String tenant, String key) {
        return versions.findTopByTenantIdAndParameterKeyOrderByRevisionDesc(tenant, key)
                .map(value -> value.revision() + 1).orElse(0L);
    }

    private SystemParameterSnapshot merge(SystemParameterEntity parameter, SystemParameterDraftRequest request) {
        if (request == null) throw invalidRelease("request is required");
        return new SystemParameterSnapshot(parameter.type(), request.value() == null ? deserialize(parameter.valueJson()) : request.value(),
                request.pattern() == null ? parameter.pattern() : blank(request.pattern()),
                request.description() == null ? parameter.description() : blank(request.description()), parameter.status());
    }

    private SystemParameterSnapshot snapshot(SystemParameterEntity parameter) {
        return new SystemParameterSnapshot(parameter.type(), deserialize(parameter.valueJson()),
                parameter.pattern(), parameter.description(), parameter.status());
    }

    private void validate(SystemParameterSnapshot value) {
        var violations = SystemParameterService.validate(value.type(), value.value(), value.pattern());
        if (!violations.isEmpty()) throw new FieldValidationException(SystemParameterReturnCode.INVALID, violations, "System parameter release validation failed", null);
    }

    private SystemParameterReleaseResult result(SystemParameterEntity parameter, SystemParameterVersionEntity version) {
        return new SystemParameterReleaseResult(new SystemParameterView(parameter.id(), parameter.key(), parameter.type(),
                deserialize(parameter.valueJson()), parameter.pattern(), parameter.description(), parameter.status(), parameter.version(), parameter.tenantId(),
                parameter.createdAt(), parameter.updatedAt()), version.revision(), version.state());
    }

    private SystemParameterVersionView view(SystemParameterVersionEntity version, long currentVersion) {
        SystemParameterSnapshot snapshot = readSnapshot(version.snapshotJson());
        return new SystemParameterVersionView(version.revision(), version.state(), version.parameterKey(), version.baseVersion(),
                version.principal(), version.createdAt(), snapshot.value(), snapshot.status(), currentVersion);
    }

    private String fingerprint(SystemParameterReleaseState action, Authentication actor, Object... fields) {
        return org.apache.commons.codec.digest.DigestUtils.sha256Hex(serialize(List.of(action, principal(actor), fields)));
    }

    private SystemParameterReleaseResult replay(SystemParameterEntity parameter, SystemParameterVersionEntity receipt,
            SystemParameterReleaseState action, Authentication actor, String fingerprint) {
        // Older snapshots lack a request digest. They still have an owner and an operation.
        String saved = readSnapshot(receipt.snapshotJson()).requestFingerprint();
        if (receipt.state() != action || !principal(actor).equals(receipt.principal())
                || (saved != null && !saved.equals(fingerprint))) {
            throw new SummerException(CommonReturnCode.IDEMPOTENCY_CONFLICT);
        }
        return result(parameter, receipt);
    }

    private String serialize(Object value) {
        try { return objectMapper.writeValueAsString(value); }
        catch (JacksonException exception) { throw new IllegalArgumentException("System parameter release cannot be serialized", exception); }
    }

    private Object deserialize(String value) {
        if (value == null) return null;
        try { return objectMapper.readValue(value, Object.class); }
        catch (JacksonException exception) { throw new IllegalStateException("System parameter release cannot be read", exception); }
    }

    private SystemParameterSnapshot readSnapshot(String value) {
        try { return objectMapper.readValue(value, SystemParameterSnapshot.class); }
        catch (JacksonException exception) { throw new IllegalStateException("System parameter release cannot be read", exception); }
    }

    private static String idempotency(String value) {
        if (value == null || value.isBlank() || value.length() > 120) {
            boolean missing = value == null || value.isBlank();
            String text = missing ? "idempotencyKey is required" : "idempotencyKey exceeds 120 characters";
            throw new FieldValidationException(missing ? CommonReturnCode.IDEMPOTENCY_REQUIRED : CommonReturnCode.INVALID_ARGUMENT,
                    List.of(new SummerException.Violation("idempotencyKey", text)), text, null);
        }
        return value;
    }

    private static FieldValidationException invalidRelease(String message) {
        return new FieldValidationException(SystemParameterReturnCode.INVALID,
                List.of(new SummerException.Violation("request", message)), message, null);
    }

    private static String principal(Authentication authentication) { return authentication == null ? "system" : authentication.getName(); }
    private static String blank(String value) { return value == null || value.isBlank() ? null : value; }
}



