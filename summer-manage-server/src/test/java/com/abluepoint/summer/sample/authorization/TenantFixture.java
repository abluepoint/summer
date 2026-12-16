package com.abluepoint.summer.sample.authorization;

import org.springframework.jdbc.core.JdbcTemplate;

/** Complete a direct enterprise insert in fixtures that deliberately bypass onboarding. */
public final class TenantFixture {
    private TenantFixture() {}

    public static void register(JdbcTemplate db, String tenant) {
        db.update("""
                insert into summer_customer(customer_id,customer_type,enterprise_id,created_at)
                select ?, 'ENTERPRISE', enterprise_id, CURRENT_TIMESTAMP from summer_enterprise
                where enterprise_id=? and not exists (select 1 from summer_customer where enterprise_id=?)
                """, tenant, tenant, tenant);
        db.update("""
                insert into summer_tenant(tenant_id,customer_id,status,created_at)
                select ?, customer_id, 'ACTIVE', CURRENT_TIMESTAMP from summer_customer
                where enterprise_id=? and not exists (select 1 from summer_tenant where tenant_id=?)
                """, tenant, tenant, tenant);
    }

    public static void remove(JdbcTemplate db, String tenant) {
        db.update("delete from summer_tenant where tenant_id=? and customer_id=?", tenant, tenant);
        db.update("delete from summer_customer where customer_id=? and enterprise_id=?", tenant, tenant);
    }
}
