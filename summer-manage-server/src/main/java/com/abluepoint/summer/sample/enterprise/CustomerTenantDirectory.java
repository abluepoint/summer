package com.abluepoint.summer.sample.enterprise;

import com.abluepoint.summer.sample.persistence.JpaQueries;
import java.util.List;
import com.abluepoint.summer.sample.persistence.TenantDirectory;
import org.springframework.security.access.AccessDeniedException;
import java.util.UUID;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CustomerTenantDirectory {
    private final JpaQueries db;
    private final ApplicationEventPublisher events;

    public CustomerTenantDirectory(JpaQueries db, ApplicationEventPublisher events) {
        this.db = db;
        this.events = events;
    }

    // Serialize initial enrollment across nodes after managed platform installation.
    // Existing tenants, including disabled memberships or revoked permissions, are never repaired here.
    @Order(2)
    @EventListener(ApplicationReadyEvent.class)
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void enrollExistingAccounts() {
        if (!managedPlatform()) return;
        var accounts = db.queryForList("""
                select u.id, u.username from summer_auth_user u
                where not exists (select 1 from summer_customer c where c.personal_account_id=u.id)
                order by u.id
                """);
        for (var account : accounts)
            register(((Number) account.get("id")).longValue(), account.get("username").toString());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enrollNewAccount(Long accountId, String username) {
        if (managedPlatform()) register(accountId, username);
    }

    private boolean managedPlatform() {
        return db.queryForList("""
                select engine_mode from summer_authorization_domain
                where domain_key='PLATFORM:platform' for update
                """, String.class).equals(List.of("MANAGED"));
    }

    private void register(long accountId, String username) {
        String tenantId = "tenant-" + UUID.randomUUID();
        create(tenantId, CustomerTenant.Type.PERSONAL, accountId, null, null);
        db.update("""
                insert into summer_tenant_member
                    (tenant_id,member_id,subject,display_name,email,status,version,created_at,updated_at)
                values (?,?,?,?,'','ACTIVE',0,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6))
                """, tenantId, "member-" + UUID.randomUUID(), username, username);
        events.publishEvent(new CustomerTenant.PersonalCreated(tenantId, username));
    }

    @Transactional
    public String registerEnterprise(String enterpriseId) {
        // Only the historical fixture has a fixed externally referenced tenant ID.
        String tenantId = "ent-acme".equals(enterpriseId) ? enterpriseId : "tenant-" + UUID.randomUUID();
        create(tenantId, CustomerTenant.Type.ENTERPRISE, null, enterpriseId, null);
        return tenantId;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public String registerFamily(String familyId) {
        String tenantId = "tenant-" + UUID.randomUUID();
        create(tenantId, CustomerTenant.Type.FAMILY, null, null, familyId);
        return tenantId;
    }

    private void create(String tenantId, CustomerTenant.Type type, Long accountId, String enterpriseId, String familyId) {
        String customerId = "customer-" + UUID.randomUUID();
        db.update("""
                insert into summer_customer(customer_id,customer_type,personal_account_id,enterprise_id,family_id,created_at)
                values (?,?,?,?,?,CURRENT_TIMESTAMP(6))
                """, customerId, type.name(), accountId, enterpriseId, familyId);
        db.update("""
                insert into summer_tenant(tenant_id,customer_id,status,created_at)
                values (?,?,'ACTIVE',CURRENT_TIMESTAMP(6))
                """, tenantId, customerId);
    }

    @Transactional(readOnly = true)
    public java.util.Map<String, String> enterpriseTenants() {
        var result = new java.util.HashMap<String, String>();
        db.query("""
                select c.enterprise_id, t.tenant_id from summer_customer c
                join summer_tenant t on t.customer_id=c.customer_id
                where c.customer_type='ENTERPRISE'
                """, row -> { result.put(row.getString(1), row.getString(2)); });
        return result;
    }

    @Transactional(readOnly = true)
    public String tenantForEnterprise(String enterpriseId) {
        return db.queryForObject("""
                select t.tenant_id from summer_tenant t join summer_customer c on t.customer_id=c.customer_id
                where c.enterprise_id=? and c.customer_type='ENTERPRISE'
                """, String.class, enterpriseId);
    }

    @Transactional(readOnly = true)
    public boolean activeEnterprise(String tenantId) {
        return db.queryForObject("select count(*) from " + TenantDirectory.SOURCE
                + " e where e.tenant_id=? and e.customer_type='ENTERPRISE' and e.status='ACTIVE'", Integer.class, tenantId) == 1;
    }

    @Transactional(readOnly = true)
    public String enterpriseForTenant(String tenantId) {
        var ids = db.queryForList("""
                select c.enterprise_id from summer_tenant t join summer_customer c on t.customer_id=c.customer_id
                where t.tenant_id=? and t.status='ACTIVE' and c.customer_type='ENTERPRISE'
                """, String.class, tenantId);
        if (ids.size() != 1) throw new AccessDeniedException("Active enterprise tenant required");
        return ids.getFirst();
    }

    @Transactional(readOnly = true)
    public List<CustomerTenant> visibleTo(String username) {
        return db.query("""
                select e.tenant_id, e.customer_id, e.customer_type,
                       case when e.customer_type='PERSONAL' then coalesce(nullif(trim(u.profile_nickname),''),u.username)
                            else e.name end
                from summer_auth_user u join summer_tenant_member m on m.subject=u.username
                join %s e on e.tenant_id=m.tenant_id
                join summer_authorization_domain d on d.domain_key=concat('TENANT:',e.tenant_id)
                where u.username=? and u.active=true and m.status='ACTIVE' and e.status='ACTIVE'
                  and (e.personal_account_id is null or e.personal_account_id=u.id) and d.engine_mode='MANAGED'
                order by case when e.personal_account_id is null then 1 else 0 end,e.name,e.tenant_id
                """.formatted(TenantDirectory.SOURCE), (row, index) -> new CustomerTenant(row.getString(1), row.getString(2),
                CustomerTenant.Type.valueOf(row.getString(3)), row.getString(4)), username);
    }
}
