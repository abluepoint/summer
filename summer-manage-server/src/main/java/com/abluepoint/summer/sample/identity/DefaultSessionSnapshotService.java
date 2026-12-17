package com.abluepoint.summer.sample.identity;

import org.apache.commons.codec.digest.DigestUtils;
import com.abluepoint.summer.sample.enterprise.CustomerTenant;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

@Service
final class DefaultSessionSnapshotService implements SessionSnapshotService {

    @Override
    public SessionSnapshot snapshot(Authentication authentication) {
        String subject = authentication.getName();
        String displayName = subject;
        String principalType = "USER";
        if (authentication instanceof JwtAuthenticationToken jwt) {
            displayName = firstClaim(jwt, "name", "preferred_username", subject);
            principalType = firstClaim(jwt, "principal_type", "principalType", principalType);
        }
        Instant expiresAt = expiresAt(authentication);
        List<SessionSnapshot.EnterpriseMembership> memberships = memberships(authentication);
        List<SessionSnapshot.Workspace> workspaces = new ArrayList<>();
        workspaces.add(new SessionSnapshot.Workspace("platform-operations", "platform"));
        if (!memberships.isEmpty()) {
            workspaces.add(new SessionSnapshot.Workspace("enterprise", "enterprise"));
        }
        var customers = customers(authentication);
        if (customers.stream().anyMatch(c -> c.customerType() == CustomerTenant.Type.PERSONAL))
            workspaces.add(new SessionSnapshot.Workspace("personal", "personal"));
        if (customers.stream().anyMatch(c -> c.customerType() == CustomerTenant.Type.FAMILY))
            workspaces.add(new SessionSnapshot.Workspace("family", "family"));
        String revision = revision(subject, authentication, expiresAt, memberships, customers);
        return new SessionSnapshot(
                new SessionSnapshot.Principal(subject, displayName, principalType),
                new SessionSnapshot.ProductSession("ACTIVE", expiresAt),
                workspaces,
                memberships,
                customers,
                revision
        );
    }

    private static String firstClaim(JwtAuthenticationToken token, String first, String second, String fallback) {
        Object value = token.getToken().getClaims().get(first);
        if (value == null) {
            value = token.getToken().getClaims().get(second);
        }
        return value == null || value.toString().isBlank() ? fallback : value.toString();
    }

    private static Instant expiresAt(Authentication authentication) {
        if (authentication instanceof JwtAuthenticationToken jwt && jwt.getToken().getExpiresAt() != null) {
            return jwt.getToken().getExpiresAt();
        }
        return Instant.now().plus(15, ChronoUnit.MINUTES);
    }

    private static List<CustomerTenant> customers(Authentication authentication) {
        if (!(authentication instanceof JwtAuthenticationToken jwt)
                || !"local-user".equals(jwt.getToken().getClaimAsString("summer_identity_source"))
                || !(jwt.getToken().getClaims().get("customer_tenants") instanceof List<?> values))
            return List.of();
        var customers = new ArrayList<CustomerTenant>();
        for (var value : values) {
            if (value instanceof Map<?, ?> entry && entry.get("customerId") instanceof String id
                    && entry.get("displayName") instanceof String name
                    && entry.get("customerType") instanceof String type
                    && ("ENTERPRISE".equals(type) || "PERSONAL".equals(type) || "FAMILY".equals(type)))
                customers.add(new CustomerTenant(entry.get("tenantId") instanceof String tenant ? tenant : id,
                        id, CustomerTenant.Type.valueOf(type), name));
        }
        return List.copyOf(customers);
    }

    private static List<SessionSnapshot.EnterpriseMembership> memberships(Authentication authentication) {
        if (!(authentication instanceof JwtAuthenticationToken jwt)) {
            return List.of();
        }
        Object claim = jwt.getToken().getClaims().get("enterprise_memberships");
        if (!(claim instanceof Collection<?> values)) {
            return List.of();
        }
        return values.stream()
                .filter(Map.class::isInstance)
                .map(Map.class::cast)
                .map(value -> new SessionSnapshot.EnterpriseMembership(
                        stringValue(value.get("enterpriseId"), value.get("enterprise_id")),
                        stringValue(value.get("enterpriseName"), stringValue(value.get("displayName"), value.get("display_name"))),
                        stringValue(value.get("status"), "ACTIVE")
                ))
                .filter(value -> value.enterpriseId() != null && !value.enterpriseId().isBlank())
                .toList();
    }

    private static String stringValue(Object first, Object second) {
        Object value = first == null ? second : first;
        return value == null ? null : value.toString();
    }

    private static String revision(
            String subject,
            Authentication authentication,
            Instant expiresAt,
            List<SessionSnapshot.EnterpriseMembership> memberships, List<CustomerTenant> customers
    ) {
        String authorities = authentication.getAuthorities().stream()
                .map(granted -> granted.getAuthority())
                .sorted(Comparator.naturalOrder())
                .reduce((left, right) -> left + "," + right)
                .orElse("");
        String input = subject + "|" + expiresAt + "|" + authorities + "|" + memberships + "|" + customers;
        return DigestUtils.sha256Hex(input);
    }
}
