package com.abluepoint.summer.sample.enterprise;

import java.util.Map;

/** Customer identity and the tenant used for requests have independent lifecycles. */
public record CustomerTenant(String tenantId, String customerId, Type customerType, String displayName) {
    public enum Type { PERSONAL, ENTERPRISE, FAMILY }

    public Map<String, String> claim() {
        return Map.of("tenantId", tenantId, "customerId", customerId,
                "customerType", customerType.name(), "displayName", displayName);
    }

    public record FamilyCreated(String tenantId, String subject, String requestId) {}
    public record PersonalCreated(String tenantId, String subject) {}
}
