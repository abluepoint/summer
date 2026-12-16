package com.abluepoint.summer.sample.customer;

import com.abluepoint.summer.sample.persistence.TenantDirectory;

import com.abluepoint.summer.sample.persistence.JpaQueries;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

/** Resolves the current, persisted selection rather than a possibly stale token claim. */
@Component
final class AuditOrganizationContext {
    private final JpaQueries db;

    AuditOrganizationContext(JpaQueries db) {
        this.db = db;
    }

    String current(String enterpriseId, Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken || authentication.getName() == null) {
            return null;
        }
        var selections = db.queryForList("""
                SELECT c.organization_id
                  FROM summer_organization_context c
                  JOIN summer_tenant_member m
                    ON m.tenant_id = c.tenant_id AND m.subject = c.subject AND m.status = 'ACTIVE'
                  JOIN summer_organization_membership a
                    ON a.tenant_id = m.tenant_id AND a.member_id = m.member_id
                   AND a.organization_id = c.organization_id
                  JOIN summer_organization_unit u
                    ON u.tenant_id = c.tenant_id AND u.unit_id = c.organization_id AND u.status = 'ACTIVE'
                  JOIN %s e
                    ON e.tenant_id = c.tenant_id AND e.status = 'ACTIVE'
                 WHERE c.tenant_id = ? AND c.subject = ?
                """.formatted(TenantDirectory.SOURCE), String.class, enterpriseId, authentication.getName());
        return selections.size() == 1 ? selections.getFirst() : null;
    }
}
