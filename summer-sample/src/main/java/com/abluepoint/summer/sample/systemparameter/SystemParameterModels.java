package com.abluepoint.summer.sample.systemparameter;

import java.time.Instant;
import java.util.List;

enum SystemParameterType {
    STRING, INTEGER, DECIMAL, BOOLEAN
}

enum SystemParameterStatus {
    ACTIVE, INACTIVE
}

final class CreateSystemParameterRequest {
    private String key;
    private SystemParameterType type;
    private Object value;
    private String pattern;
    private String description;
    private String createdBy;
    private String ownerId;

    public String key() { return key; }
    public SystemParameterType type() { return type; }
    public Object value() { return value; }
    public String pattern() { return pattern; }
    public String description() { return description; }
    public String createdBy() { return createdBy; }
    public String ownerId() { return ownerId; }

    public void setKey(String key) { this.key = key; }
    public void setType(SystemParameterType type) { this.type = type; }
    public void setValue(Object value) { this.value = value; }
    public void setPattern(String pattern) { this.pattern = pattern; }
    public void setDescription(String description) { this.description = description; }
    public void setCreatedBy(String value) { this.createdBy = value; }
    public void setOwnerId(String value) { this.ownerId = value; }
}

final class UpdateSystemParameterRequest {
    private Object value;
    private String pattern;
    private String description;
    private SystemParameterStatus status;
    private Long version;

    public Object value() { return value; }
    public String pattern() { return pattern; }
    public String description() { return description; }
    public SystemParameterStatus status() { return status; }
    public Long version() { return version; }

    public void setValue(Object value) { this.value = value; }
    public void setPattern(String pattern) { this.pattern = pattern; }
    public void setDescription(String description) { this.description = description; }
    public void setStatus(SystemParameterStatus status) { this.status = status; }
    public void setVersion(Long version) { this.version = version; }
}

record SystemParameterView(
        String id,
        String key,
        SystemParameterType type,
        Object value,
        String pattern,
        String description,
        SystemParameterStatus status,
        long version,
        String tenantId,
        Instant createdAt,
        Instant updatedAt
) {
}

record SystemParameterPage(
        List<SystemParameterView> items,
        int page,
        int size,
        long totalElements,
        int totalPages
) {
}
