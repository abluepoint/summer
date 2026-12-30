package com.abluepoint.summer.plugin.spi;

import java.util.Map;
import java.util.Objects;

/** Tenant identity comes from the authenticated host route, never from a business field. */
public record PluginRequest(String requestId, Map<String, ?> fields, String tenantId) {
    /** Report a business constraint after the host has applied the declared field styles. */
    public static RuntimeException invalid(String field, String message) {
        return new com.abluepoint.summer.common.error.SummerException(
                com.abluepoint.summer.common.error.CommonReturnCode.INVALID_ARGUMENT,
                java.util.List.of(new com.abluepoint.summer.common.error.SummerException.Violation(field, message)));
    }

    public PluginRequest(String requestId, Map<String, ?> fields) {
        this(requestId, fields, null);
    }

    public PluginRequest {
        Objects.requireNonNull(requestId);
        if (tenantId != null && !tenantId.matches("[A-Za-z0-9_-]{1,80}"))
            throw new IllegalArgumentException("Invalid plugin tenant");
        fields = PluginResult.copy(fields);
    }
}
