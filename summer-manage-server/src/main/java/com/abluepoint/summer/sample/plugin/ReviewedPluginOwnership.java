package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.plugin.spring.api.PluginSchema;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import com.abluepoint.summer.sample.persistence.TenantDirectory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** No ownership can be inferred from the installing administrator or from a business ID alone. */
@Component
final class ReviewedPluginOwnership {
    private final ObjectProvider<PluginSchema.Ownership> mappings;
    private final JpaQueries db;

    ReviewedPluginOwnership(ObjectProvider<PluginSchema.Ownership> mappings, JpaQueries db) {
        this.mappings = mappings;
        this.db = db;
    }

    PluginSchema.Assignment resolve(PluginSchema.Row row) {
        var mapping = mappings.getIfUnique();
        if (mapping == null) return null;
        var approved = mapping.resolve(row);
        if (approved == null) return null;
        int eligible = db.queryForObject("""
                select count(*) from summer_tenant_member m
                join %s t on m.tenant_id=t.tenant_id
                join summer_auth_user a on a.username=m.subject
                join summer_organization_membership o on m.tenant_id=o.tenant_id and o.member_id=m.member_id
                join summer_organization_unit u on u.tenant_id=o.tenant_id and u.unit_id=o.organization_id
                where t.status='ACTIVE' and m.status='ACTIVE' and a.active=true and u.status='ACTIVE'
                  and m.tenant_id=? and m.subject=? and o.organization_id=?
                """.formatted(TenantDirectory.SOURCE), Integer.class, row.tenant(), approved.owner(), approved.department());
        return eligible == 1 ? approved : null;
    }
}
