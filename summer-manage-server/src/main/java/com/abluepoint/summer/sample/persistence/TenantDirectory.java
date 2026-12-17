package com.abluepoint.summer.sample.persistence;

/** Shared relational projection. Ownership and status come from the current records, never an ID prefix. */
public final class TenantDirectory {
    private TenantDirectory() {}

    public static final String SOURCE = """
            (select t.tenant_id, c.customer_id, c.customer_type, c.personal_account_id, c.enterprise_id, c.family_id,
                    coalesce(company.name, family.name, account.username) as name,
                    coalesce(company.code, t.tenant_id) as code,
                    coalesce(company.version, family.version, 0) as version,
                    case when t.status <> 'ACTIVE' then t.status
                         when c.customer_type='ENTERPRISE' then company.status
                         when c.customer_type='FAMILY' then family.status
                         when c.customer_type='PERSONAL' and account.active=true then 'ACTIVE'
                         else 'DISABLED' end as status
             from summer_tenant t join summer_customer c on c.customer_id=t.customer_id
             left join summer_enterprise company on company.enterprise_id=c.enterprise_id
             left join summer_family family on family.family_id=c.family_id
             left join summer_auth_user account on account.id=c.personal_account_id)
            """;
}
