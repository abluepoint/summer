package com.abluepoint.summer.sample.enterprise;

import com.abluepoint.summer.sample.persistence.JpaQueries;
import java.util.List;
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
                where not exists (select 1 from summer_enterprise e where e.personal_account_id=u.id)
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
        String id = "personal-" + UUID.randomUUID();
        db.update("""
                insert into summer_enterprise
                    (enterprise_id,personal_account_id,name,code,status,review_status,version,created_at,updated_at)
                values (?,?,?,?,'ACTIVE','NOT_APPLICABLE',0,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6))
                """, id, accountId, username, id);
        db.update("""
                insert into summer_enterprise_member
                    (enterprise_id,member_id,subject,display_name,email,status,version,created_at,updated_at)
                values (?,?,?,?,'','ACTIVE',0,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6))
                """, id, "member-" + UUID.randomUUID(), username, username);
        events.publishEvent(new CustomerTenant.PersonalCreated(id, username));
    }

    @Transactional(readOnly = true)
    public List<CustomerTenant> visibleTo(String username) {
        return db.query("""
                select e.enterprise_id,e.personal_account_id,e.name,u.profile_nickname,u.username
                from summer_auth_user u join summer_enterprise_member m on m.subject=u.username
                join summer_enterprise e on e.enterprise_id=m.enterprise_id
                join summer_authorization_domain d on d.domain_key=concat('ENTERPRISE:',e.enterprise_id)
                where u.username=? and u.active=true and m.status='ACTIVE' and e.status='ACTIVE'
                  and (e.personal_account_id is null or e.personal_account_id=u.id) and d.engine_mode='MANAGED'
                order by case when e.personal_account_id is null then 1 else 0 end,e.name,e.enterprise_id
                """, (row, index) -> {
            if (row.getObject(2, Long.class) == null)
                return new CustomerTenant(row.getString(1), CustomerTenant.Type.ENTERPRISE, row.getString(3));
            String nickname = row.getString(4);
            return new CustomerTenant(row.getString(1), CustomerTenant.Type.PERSONAL,
                    nickname == null || nickname.isBlank() ? row.getString(5) : nickname);
        }, username);
    }
}
