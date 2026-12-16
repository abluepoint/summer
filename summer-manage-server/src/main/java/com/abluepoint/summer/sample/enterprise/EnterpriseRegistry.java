package com.abluepoint.summer.sample.enterprise;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
@org.springframework.context.annotation.DependsOn("flywayMigrationInitializer")
public class EnterpriseRegistry {
    private final EnterpriseRepository repository;
    private final DirectoryJournal journal;
    private final CustomerTenantDirectory tenants;
    private final org.springframework.context.ApplicationEventPublisher events;

    public EnterpriseRegistry(EnterpriseRepository repository, DirectoryJournal journal, org.springframework.context.ApplicationEventPublisher events, CustomerTenantDirectory tenants) {
        this.tenants = tenants;
        this.repository = repository;
        this.journal = journal;
        this.events = events;
        if (!repository.existsByEnterpriseId("ent-acme")) {
            repository.save(new EnterpriseEntity("ent-acme", "Acme Corporation", "acme"));
            tenants.registerEnterprise("ent-acme");
        }
    }

    java.util.Map<String, String> enterpriseTenants() {
        return tenants.enterpriseTenants();
    }

    String tenantId(String enterpriseId) {
        return tenants.tenantForEnterprise(enterpriseId);
    }

    public String enterpriseId(String tenantId) {
        return tenants.enterpriseForTenant(tenantId);
    }

    @Transactional
    EnterpriseView create(String name, String code, String creatorSubject, String requestId) {
        if (name == null || name.isBlank() || name.length() > 200 || code == null || !code.matches("[a-z][a-z0-9-]{2,63}")) {
            throw new IllegalArgumentException("name and code are required; code must be lowercase kebab-case");
        }
        if (repository.existsByCodeIgnoreCase(code)) throw new IllegalStateException("Enterprise code already exists");
        if (creatorSubject == null || creatorSubject.isBlank() || creatorSubject.length() > 128) throw new IllegalArgumentException("A valid creator subject is required");
        EnterpriseEntity value = repository.saveAndFlush(new EnterpriseEntity("ent-" + UUID.randomUUID(), name.trim(), code));
        String tenantId = tenants.registerEnterprise(value.enterpriseId());
        events.publishEvent(new EnterpriseCreated(tenantId, creatorSubject, requestId));
        journal.audit(tenantId, "platform.enterprise.audit", value.enterpriseId(),
                new PlatformEnterpriseDirectoryService.EnterpriseAudit(creatorSubject, "ENTERPRISE_CREATED", null, "ACTIVE", requestId));
        return view(value, tenantId);
    }

    @Transactional(readOnly = true)
    List<PlatformEnterpriseDirectoryService.EnterpriseAudit> audit(String enterpriseId) {
        return journal.audit(tenants.tenantForEnterprise(enterpriseId), "platform.enterprise.audit", enterpriseId, PlatformEnterpriseDirectoryService.EnterpriseAudit.class);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void lock(String tenantId) {
        String enterpriseId = tenants.enterpriseForTenant(tenantId);
        var current = repository.lockByEnterpriseId(enterpriseId)
                .orElseThrow(() -> new IllegalArgumentException("Enterprise does not exist"));
        if (!"ACTIVE".equals(current.status())) throw new IllegalArgumentException("Enterprise is inactive");
    }

    void changeStatus(EnterpriseEntity entity, String next, String action, String actor, String requestId) {
        String before = entity.status();
        String id = entity.enterpriseId();
        String tenantId = tenants.tenantForEnterprise(id);
        if ("DELETED".equals(next) && entity.registration() != null) {
            journal.audit(tenantId, "platform.enterprise.registration.archive", id, entity.registration());
            entity.clearRegistration();
        }
        entity.status(next);
        repository.saveAndFlush(entity);
        journal.audit(tenantId, "platform.enterprise.audit", id,
                new PlatformEnterpriseDirectoryService.EnterpriseAudit(actor, action, before, next, requestId));
    }

    @Transactional(readOnly = true)
    public boolean exists(String tenantId) {
        return tenants.activeEnterprise(tenantId);
    }

    @Transactional(readOnly = true)
    List<EnterpriseView> list() {
        var ids = enterpriseTenants();
        return repository.listCurrent().stream().map(value -> view(value, ids.get(value.enterpriseId()))).toList();
    }

    private static EnterpriseView view(EnterpriseEntity value, String tenantId) {
        return new EnterpriseView(value.enterpriseId(), tenantId, value.name(), value.code(), value.status());
    }

    record EnterpriseView(String enterpriseId, String tenantId, String name, String code, String status) {}
}
