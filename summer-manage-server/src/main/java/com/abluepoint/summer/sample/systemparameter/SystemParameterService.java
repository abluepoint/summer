package com.abluepoint.summer.sample.systemparameter;

import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.common.response.ApiError;
import com.abluepoint.summer.common.response.ApiResponse;
import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.mvc.validate.FieldValidationException;
import com.abluepoint.summer.sample.cache.VersionedTwoLevelCache;
import com.abluepoint.summer.sample.customer.CustomerAuditService;
import com.abluepoint.summer.sample.authorization.BusinessDataScopes;
import com.abluepoint.summer.sample.resilience.ResilientReadService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

@Service
class SystemParameterService {
    private static final Pattern KEY = Pattern.compile("[a-z][a-z0-9._-]{2,119}");

    private final SystemParameterRepository repository;
    private final ObjectMapper objectMapper;
    private final CustomerAuditService audit;
    private final SystemParameterEventService events;
    private final VersionedTwoLevelCache cache;
    private final BusinessDataScopes dataScopes;
    private final SystemParameterReleaseService releases;
    private final ResilientReadService resilientReads;
    private final com.abluepoint.summer.sample.resilience.ConfigurationFallbackGuard fallbackGuard;

    private final com.abluepoint.summer.sample.configuration.ConfigurationActionAccess actions;

    SystemParameterService(SystemParameterRepository repository, ObjectMapper objectMapper,
                           CustomerAuditService audit, SystemParameterEventService events,
                           VersionedTwoLevelCache cache, BusinessDataScopes dataScopes,
                           SystemParameterReleaseService releases, ResilientReadService resilientReads, com.abluepoint.summer.sample.configuration.ConfigurationActionAccess actions, com.abluepoint.summer.sample.resilience.ConfigurationFallbackGuard fallbackGuard) {
        this.repository = repository;
        this.actions = actions;
        this.objectMapper = objectMapper;
        this.audit = audit;
        this.events = events;
        this.cache = cache;
        this.dataScopes = dataScopes;
        this.releases = releases;
        this.resilientReads = resilientReads;
        this.fallbackGuard = fallbackGuard;
    }

    @Transactional
    SystemParameterView create(CreateSystemParameterRequest request, String requestId,
                               Authentication authentication) {
        return dataScopes.write(Domain.platform().id(), "system-parameters", java.util.Set.of("create"), authentication, ranges -> {
        var scope = ranges.get("create");
        List<SummerException.Violation> violations = validateCreate(request);
        if (!violations.isEmpty()) throw new FieldValidationException(SystemParameterReturnCode.INVALID, violations,
                "System parameter validation failed", null);
        if (repository.existsByTenantIdAndKey(Domain.platform().id(), request.key())) {
            if (repository.findScoped(request.key(), scope).isEmpty())
                throw new com.abluepoint.summer.common.error.SummerException(com.abluepoint.summer.common.error.CommonReturnCode.NOT_FOUND);
            throw SummerException.withMessage(SystemParameterReturnCode.CONFLICT, "System parameter key is already in use");
        }
        String valueJson = serialize(request.value());
        try {
            SystemParameterEntity candidate = new SystemParameterEntity(
                    Domain.platform().id(), request.key(), request.type(), valueJson, blankToNull(request.pattern()),
                    blankToNull(request.description()), null, authentication == null ? null : authentication.getName(), authentication == null ? null : authentication.getName());
            dataScopes.insert(scope, BusinessDataScopes.Table.PARAMETERS, insertValues(candidate));
            SystemParameterEntity saved = repository.findById(candidate.id()).orElseThrow();
            releases.recordInitial(saved, authentication, scope);
            events.enqueue(saved, "SYSTEM_PARAMETER_CHANGED", requestId);
            cache.changed("system-parameter", saved.key());
            audit.recordTenantResourceSuccess(Domain.platform().id(), "system-parameter:" + saved.key(), "SYSTEM_PARAMETER_CREATED", requestId, authentication);
            return view(saved);
        } catch (DataIntegrityViolationException exception) {
            throw SummerException.withMessage(SystemParameterReturnCode.CONFLICT, "System parameter key is already in use", exception);
        }
            });
    }

    @Transactional(readOnly = true)
    SystemParameterPage list(int page, int size, SystemParameterType type, SystemParameterStatus status, Authentication authentication) {
        return dataScopes.read(Domain.platform().id(), "system-parameters", "read", authentication, scope -> {
        org.springframework.data.jpa.domain.Specification<SystemParameterEntity> specification = scope.specification();
        if (type != null) specification = specification.and((root, query, builder) -> builder.equal(root.get("type"), type));
        if (status != null) specification = specification.and((root, query, builder) -> builder.equal(root.get("status"), status));
        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(size, 200));
        var result = repository.findAll(specification, org.springframework.data.domain.PageRequest.of(safePage, safeSize,
                org.springframework.data.domain.Sort.by("key")));
        return new SystemParameterPage(result.getContent().stream().map(this::view).toList(), safePage, safeSize,
                result.getTotalElements(), result.getTotalPages());
            });
    }

    @Transactional(readOnly = true)
    SystemParameterPage list(int page, int size, SystemParameterType type, SystemParameterStatus status) { return list(page, size, type, status, null); }

    @Transactional(readOnly = true)
    SystemParameterView find(String key) { return find(key, null); }

    @Transactional(readOnly = true)
    SystemParameterView find(String key, Authentication authentication) {
        return dataScopes.read(Domain.platform().id(), "system-parameters", "read", authentication, scope -> {
            var visible = repository.visible(key, scope).orElseThrow(() ->
                    SummerException.withMessage(CommonReturnCode.NOT_FOUND, "System parameter not found: " + key));
            String proof = proof(visible, scope);
            return resilientReads.read(ResilientReadService.PARAMETERS, proof,
                    () -> cached(key, scope, visible, proof),
                    () -> fallbackGuard.parameter(Domain.platform().id(), visible.getId(), visible.getVersion(),
                            scope.fingerprint(), authentication));
        });
    }

    private static String proof(SystemParameterRepository.Visible visible, BusinessDataScopes.Filter scope) {
        return com.abluepoint.summer.cache.CacheScope.digest(visible.getId(),
                Long.toString(visible.getVersion()), visible.getStatus().name(), scope.fingerprint());
    }

    private SystemParameterView cached(String key, BusinessDataScopes.Filter scope,
                                        SystemParameterRepository.Visible visible, String proof) {
        return cache.get("system-parameter", key, proof, SystemParameterView.class, () ->
                repository.findScoped(key, scope)
                        .filter(row -> row.id().equals(visible.getId()) && row.version() == visible.getVersion()
                                && row.status() == visible.getStatus())
                        .map(this::view).orElseThrow(() -> new SummerException(CommonReturnCode.NOT_FOUND)));
    }

    @Transactional
    ApiResponse<SystemParameterView> update(String key, UpdateSystemParameterRequest request, String requestId,
                                            Authentication authentication) {
        return dataScopes.write(Domain.platform().id(), "system-parameters", java.util.Set.of("update"), authentication, ranges -> {
            var scope = ranges.get("update");
            SystemParameterEntity entity = repository.findScoped(key, scope).orElse(null);
            if (entity == null) {
                return ApiResponse.failure(CommonReturnCode.NOT_FOUND, "System parameter not found: " + key);
            }
            if (request.version() == null || request.version() != entity.version()) {
                return ApiResponse.failure(SystemParameterReturnCode.VERSION_CONFLICT);
            }
            Object value = request.value() == null ? deserialize(entity.valueJson()) : request.value();
            String pattern = request.pattern() == null ? entity.pattern() : blankToNull(request.pattern());
            String description = request.description() == null ? entity.description() : blankToNull(request.description());
            SystemParameterStatus status = request.status() == null ? entity.status() : request.status();
            List<SummerException.Violation> violations = validate(entity.type(), value, pattern);
            if (!violations.isEmpty()) {
                return ApiResponse.failure(SystemParameterReturnCode.INVALID, "System parameter validation failed",
                        violations.stream().map(v -> new ApiError.FieldViolation(v.field(), v.message())).toList());
            }
            actions.require("system-parameters", request.status() == SystemParameterStatus.INACTIVE ? "disable" : "publish", authentication);
            entity.update(serialize(value), pattern, description, status);
            try {
                SystemParameterEntity saved = dataScopes.update(scope, SystemParameterEntity.class, entity, entity.id(), "version", entity.version(), updateValues(entity));
                events.enqueue(saved, "SYSTEM_PARAMETER_CHANGED", requestId);
                cache.changed("system-parameter", saved.key());
                audit.recordTenantResourceSuccess(Domain.platform().id(), "system-parameter:" + saved.key(), "SYSTEM_PARAMETER_UPDATED", requestId, authentication);
                return ApiResponse.success(view(saved));
            } catch (ObjectOptimisticLockingFailureException exception) {
                throw SummerException.withMessage(SystemParameterReturnCode.VERSION_CONFLICT, "The system parameter was changed by another request", exception);
            }
        });
    }

    @Transactional
    SystemParameterView setStatus(String key, SystemParameterStatus status, String requestId,
                                  Authentication authentication) {
        long expectedVersion = dataScopes.read(Domain.platform().id(), "system-parameters", "update", authentication,
                scope -> repository.findScoped(key, scope).map(SystemParameterEntity::version)
                        .orElseThrow(() -> SummerException.withMessage(CommonReturnCode.NOT_FOUND, "System parameter not found: " + key)));
        return dataScopes.write(Domain.platform().id(), "system-parameters", java.util.Set.of("update"), authentication, ranges -> {
        var scope = ranges.get("update");
        SystemParameterEntity entity = repository.findScoped(key, scope)
                .orElseThrow(() -> SummerException.withMessage(CommonReturnCode.NOT_FOUND, "System parameter not found: " + key));
        if (entity.version() != expectedVersion)
            throw SummerException.withMessage(SystemParameterReturnCode.VERSION_CONFLICT, "The system parameter was changed by another request");
        entity.update(entity.valueJson(), entity.pattern(), entity.description(), status);
        try {
            SystemParameterEntity saved = dataScopes.update(scope, SystemParameterEntity.class, entity, entity.id(), "version", expectedVersion, updateValues(entity));
            events.enqueue(saved, "SYSTEM_PARAMETER_CHANGED", requestId);
            cache.changed("system-parameter", saved.key());
            audit.recordTenantResourceSuccess(Domain.platform().id(), "system-parameter:" + saved.key(),
                    status == SystemParameterStatus.ACTIVE ? "SYSTEM_PARAMETER_ENABLED" : "SYSTEM_PARAMETER_DISABLED",
                    requestId, authentication);
            return view(saved);
        } catch (ObjectOptimisticLockingFailureException exception) {
            throw SummerException.withMessage(SystemParameterReturnCode.VERSION_CONFLICT, "The system parameter was changed by another request", exception);
        }
            });
    }

    @Transactional(readOnly = true)
    PublishedParameterReader.Value publishedRead(String key, Authentication authentication) {
        return dataScopes.read(Domain.platform().id(), "system-parameters", "read", authentication, scope -> {
            actions.requirePublishedParameter(authentication);
            var visible = repository.visible(key, scope)
                    .orElseThrow(() -> new SummerException(CommonReturnCode.NOT_FOUND));
            if (visible.getStatus() != SystemParameterStatus.ACTIVE) throw new SummerException(CommonReturnCode.NOT_FOUND);
            var row = cached(key,scope,visible,proof(visible,scope));
            return new PublishedParameterReader.Value(row.value(), row.version());
        });
    }

    static Map<String, Object> updateValues(SystemParameterEntity row) {
        Map<String, Object> values = new java.util.LinkedHashMap<>();
        values.put("valueJson", row.valueJson()); values.put("pattern", row.pattern());
        values.put("description", row.description());
        values.put("status", row.status()); values.put("updatedAt", row.updatedAt());
        return values;
    }

    private static Map<String, Object> insertValues(SystemParameterEntity row) {
        Map<String, Object> values = new java.util.LinkedHashMap<>();
        values.put("id", row.id()); values.put("tenant_id", row.tenantId());
        values.put("organization_id", row.organizationId()); values.put("created_by", row.createdBy());
        values.put("owner_id", row.ownerId()); values.put("parameter_key", row.key());
        values.put("value_type", row.type().name()); values.put("value_json", row.valueJson());
        values.put("value_pattern", row.pattern());
        values.put("description", row.description()); values.put("status", row.status().name());
        values.put("version", row.version()); values.put("created_at", java.sql.Timestamp.from(row.createdAt()));
        values.put("updated_at", java.sql.Timestamp.from(row.updatedAt()));
        return values;
    }

    private List<SummerException.Violation> validateCreate(CreateSystemParameterRequest request) {
        List<SummerException.Violation> violations = new ArrayList<>();
        if (request == null) {
            violations.add(new SummerException.Violation("request", "is required"));
            return violations;
        }
        if (request.key() == null || !KEY.matcher(request.key()).matches()) {
            violations.add(new SummerException.Violation("key", "must be 3-120 lowercase characters, digits, dots, underscores or hyphens"));
        }
        if (request.type() == null) violations.add(new SummerException.Violation("type", "is required"));
        violations.addAll(validate(request.type(), request.value(), blankToNull(request.pattern())));
        return violations;
    }

    static List<SummerException.Violation> validate(SystemParameterType type, Object value, String pattern) {
        List<SummerException.Violation> violations = new ArrayList<>();
        if (type == null) return violations;
        if (type != SystemParameterType.STRING && pattern != null) {
            violations.add(new SummerException.Violation("pattern", "is only supported for string parameters"));
        }
        if (value == null) return violations;
        try {
            switch (type) {
                case STRING -> {
                    if (!(value instanceof String text)) {
                        violations.add(new SummerException.Violation("value", "must be a string"));
                    } else if (pattern != null && !Pattern.compile(pattern).matcher(text).matches()) {
                        violations.add(new SummerException.Violation("value", "does not match pattern"));
                    }
                }
                case INTEGER -> {
                    if (number(value, true) == null)
                        violations.add(new SummerException.Violation("value", "must be an integer"));
                }
                case DECIMAL -> {
                    if (number(value, false) == null)
                        violations.add(new SummerException.Violation("value", "must be a decimal number"));
                }
                case BOOLEAN -> {
                    if (!(value instanceof Boolean))
                        violations.add(new SummerException.Violation("value", "must be true or false"));
                }
            }
        } catch (PatternSyntaxException exception) {
            violations.add(new SummerException.Violation("pattern", "must be a valid regular expression"));
        }
        return violations;
    }

    private static BigDecimal number(Object value, boolean integer) {
        if (!(value instanceof Number)) return null;
        BigDecimal numeric;
        try {
            numeric = new BigDecimal(value.toString());
        } catch (NumberFormatException exception) {
            return null;
        }
        return integer && numeric.stripTrailingZeros().scale() > 0 ? null : numeric;
    }

    private String serialize(Object value) {
        try {
            return value == null ? null : objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalArgumentException("System parameter value cannot be serialized", exception);
        }
    }

    private Object deserialize(String value) {
        if (value == null) return null;
        try {
            return objectMapper.readValue(value, Object.class);
        } catch (JacksonException exception) {
            throw new IllegalStateException("System parameter value cannot be read", exception);
        }
    }

    private SystemParameterView view(SystemParameterEntity entity) {
        return new SystemParameterView(entity.id(), entity.key(), entity.type(), deserialize(entity.valueJson()),
                entity.pattern(),
                entity.description(), entity.status(), entity.version(), entity.tenantId(),
                entity.createdAt(), entity.updatedAt());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
