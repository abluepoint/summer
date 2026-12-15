package com.abluepoint.summer.sample.systemparameter;

import java.time.Instant;
import java.util.List;

enum SystemParameterReleaseState {
    DRAFT, PUBLISHED, ROLLED_BACK, INACTIVE
}

final class SystemParameterDraftRequest {
    private Object value;
    private String pattern;
    private String description;
    private Long baseVersion;
    private String idempotencyKey;

    public Object value() { return value; }
    public String pattern() { return pattern; }
    public String description() { return description; }
    public Long baseVersion() { return baseVersion; }
    public String idempotencyKey() { return idempotencyKey; }
    public void setValue(Object value) { this.value = value; }
    public void setPattern(String pattern) { this.pattern = pattern; }
    public void setDescription(String description) { this.description = description; }
    public void setBaseVersion(Long baseVersion) { this.baseVersion = baseVersion; }
    public void setIdempotencyKey(String idempotencyKey) { this.idempotencyKey = idempotencyKey; }
}

final class SystemParameterReleaseCommand {
    private Long revision;
    private Long expectedVersion;
    private String idempotencyKey;

    public Long revision() { return revision; }
    public Long expectedVersion() { return expectedVersion; }
    public String idempotencyKey() { return idempotencyKey; }
    public void setRevision(Long revision) { this.revision = revision; }
    public void setExpectedVersion(Long expectedVersion) { this.expectedVersion = expectedVersion; }
    public void setIdempotencyKey(String idempotencyKey) { this.idempotencyKey = idempotencyKey; }
}

record SystemParameterSnapshot(
        SystemParameterType type, Object value, String pattern, String description, SystemParameterStatus status,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        String requestFingerprint) {
    SystemParameterSnapshot(SystemParameterType type, Object value, String pattern, String description, SystemParameterStatus status) {
        this(type, value, pattern, description, status, null);
    }

    SystemParameterSnapshot forRequest(String fingerprint) {
        return new SystemParameterSnapshot(type, value, pattern, description, status, fingerprint);
    }
}

record SystemParameterVersionView(
        long revision, SystemParameterReleaseState state, String parameterKey, long baseVersion,
        String principal, Instant createdAt, Object value, SystemParameterStatus status,
        long currentVersion) {}

record SystemParameterVersionPage(
        List<SystemParameterVersionView> items, long currentVersion, SystemParameterReleaseState currentState) {}

record SystemParameterReleaseResult(
        SystemParameterView parameter, long revision, SystemParameterReleaseState state) {}
