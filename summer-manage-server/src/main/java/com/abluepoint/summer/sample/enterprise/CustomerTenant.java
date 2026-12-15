package com.abluepoint.summer.sample.enterprise;

import java.util.Map;

/** The stable customer ID is also the tenant key used by tenant-scoped business resources. */
public record CustomerTenant(String customerId, Type customerType, String displayName) {
    public enum Type { PERSONAL, ENTERPRISE }

    public Map<String, String> claim() {
        return Map.of("customerId", customerId, "customerType", customerType.name(), "displayName", displayName);
    }

    public record PersonalCreated(String customerId, String subject) {}
}
