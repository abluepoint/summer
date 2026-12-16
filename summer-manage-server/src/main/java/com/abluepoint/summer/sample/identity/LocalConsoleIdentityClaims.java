package com.abluepoint.summer.sample.identity;

import java.util.*;
import com.abluepoint.summer.sample.enterprise.CustomerTenant;
import com.abluepoint.summer.sample.enterprise.CustomerTenantDirectory;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Issues current identity/context hints; resource grants stay in the authority. */
@Service
class LocalConsoleIdentityClaims {
    static final String CREDENTIAL_REVISION = "summer_credential_revision";
    private final JpaQueries db;
    private final CustomerTenantDirectory customers;
    LocalConsoleIdentityClaims(JpaQueries db, CustomerTenantDirectory customers) {
        this.db = db;
        this.customers = customers;
    }

    static String localSubject(Authentication actor) {
        if (!(actor instanceof JwtAuthenticationToken jwt) || !jwt.isAuthenticated()
                || !"local-user".equals(jwt.getToken().getClaimAsString("summer_identity_source")))
            throw new AccessDeniedException("Local personal account required");
        return jwt.getName();
    }

    boolean credentialsCurrent(Authentication actor) {
        return !(actor instanceof JwtAuthenticationToken jwt) || credentialsCurrent(jwt.getToken());
    }

    boolean credentialsCurrent(Jwt jwt) {
        if (!"local-user".equals(jwt.getClaimAsString("summer_identity_source"))) return true;
        return credentialsCurrent(jwt.getSubject(), jwt.getClaimAsString(CREDENTIAL_REVISION));
    }

    boolean credentialsCurrent(String username, String revision) {
        // Existing accounts and their already-issued credentials share a null revision.
        var revisions = db.query(
                "select credential_revision from summer_auth_user where username=? and active=true",
                (row, index) -> row.getString(1), username);
        return revisions.size() == 1 && Objects.equals(revisions.getFirst(), revision);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> resolve(String username, Map<String, Object> legacyClaims) {
        var users = db.queryForList("select active from summer_auth_user where username = ?", Boolean.class, username);
        if (users.size() != 1 || !Boolean.TRUE.equals(users.getFirst())) throw new AccessDeniedException("Local user is unavailable");
        Map<String,Object> claims=new LinkedHashMap<>(legacyClaims);
        claims.put("summer_managed_grants",true);
        claims.put("enterprise_capabilities",Map.of());
        claims.put("platform_capabilities",List.of());
        var customers = this.customers.visibleTo(username);
        claims.put("customer_tenants", customers.stream().map(CustomerTenant::claim).toList());
        // Keep enterprise-only consumers and organization selection on genuine enterprise memberships.
        var visibleMemberships = customers.stream()
                .filter(customer -> customer.customerType() == CustomerTenant.Type.ENTERPRISE)
                .map(customer -> Map.of("tenantId", customer.tenantId(), "enterpriseId", customer.tenantId(), "enterpriseName", customer.displayName(), "status", "ACTIVE"))
                .toList();
        claims.put("enterprise_memberships",visibleMemberships);
        claims.remove("organization_id");
        claims.remove("organization_context");
        claims.remove("active_enterprise_id");
        claims.remove("active_tenant_id");
        var contexts = db.queryForList("select c.tenant_id, c.organization_id from summer_organization_context c join summer_organization_unit u on u.unit_id=c.organization_id and u.tenant_id=c.tenant_id join summer_tenant_member m on m.tenant_id=c.tenant_id and m.subject=c.subject join summer_organization_membership a on a.tenant_id=c.tenant_id and a.member_id=m.member_id and a.organization_id=c.organization_id where c.subject=? and u.status='ACTIVE' and m.status='ACTIVE'", username);
        for (var context : contexts) {
            if (visibleMemberships.stream().anyMatch(m -> context.get("tenant_id").equals(m.get("enterpriseId")))) {
                claims.put("organization_id", context.get("organization_id"));
                claims.put("organization_context", Map.of("tenantId", context.get("tenant_id"), "enterpriseId", context.get("tenant_id"), "organizationId", context.get("organization_id")));
                claims.put("active_tenant_id", context.get("tenant_id"));
                claims.put("active_enterprise_id", context.get("tenant_id"));
            }
        }
        var platform = claims.get("platform_capabilities");
        claims.put("release_operator", platform instanceof Collection<?> values && values.contains("internal.release.read"));
        claims.put("summer_identity_source", "local-user");
        return claims;
    }

    static List<String> lines(Object value) {
        if (value == null || value.toString().isBlank()) return List.of();
        if (value.toString().stripLeading().startsWith("[")) {
            var node = new tools.jackson.databind.ObjectMapper().readTree(value.toString());
            List<String> values = new ArrayList<>();
            for (var item : node) {
                if (!item.isString()) throw new IllegalStateException("Invalid persisted grant list");
                if (!item.asText().isBlank()) values.add(item.asText());
            }
            return List.copyOf(values);
        }
        return Arrays.stream(value.toString().split("\n")).filter(s -> !s.isBlank()).toList();
    }

    static List<String> capabilities(Map<String, Object> claims) {
        Set<String> values = new TreeSet<>();
        if (claims.get("platform_capabilities") instanceof Collection<?> platform) platform.forEach(c -> values.add(c.toString()));
        if (claims.get("enterprise_capabilities") instanceof Map<?, ?> enterprises) enterprises.values().forEach(raw -> {
            if (raw instanceof Collection<?> list) list.forEach(c -> values.add(c.toString()));
        });
        return List.copyOf(values);
    }
}
