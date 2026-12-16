package com.abluepoint.summer.sample.enterprise;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EnterpriseInformationService {
    private final EnterpriseRegistry registry;
    private final EnterpriseRepository repository;

    public EnterpriseInformationService(EnterpriseRegistry registry, EnterpriseRepository repository) {
        this.registry = registry;
        this.repository = repository;
    }

    private Row row(EnterpriseEntity entity) {
        return Row.from(entity, registry.tenantId(entity.enterpriseId()));
    }

    public String enterpriseId(String tenantId) {
        return registry.enterpriseId(tenantId);
    }

    public record Row(String enterpriseId, String tenantId, String name, String status, long version, EnterpriseRegistration registration) {
        static Row from(EnterpriseEntity entity, String tenantId) {
            return new Row(entity.enterpriseId(), tenantId, entity.name(), entity.status(), entity.version(), entity.registration());
        }
    }

    @Transactional(readOnly = true)
    public List<Row> list() {
        var ids = registry.enterpriseTenants();
        return repository.listCurrent().stream().map(e -> Row.from(e, ids.get(e.enterpriseId()))).toList();
    }

    @Transactional(readOnly = true)
    public Row information(String enterpriseId) {
        return repository.findByEnterpriseId(enterpriseId).map(this::row).orElseThrow(() ->
                SummerException.withMessage(DirectoryReturnCode.ENTERPRISE_NOT_FOUND, "企业不存在"));
    }

    @Transactional
    public Row create(String name, EnterpriseRegistration registration, String subject, String requestId) {
        var created = registry.create(name, "org-" + UUID.randomUUID(), subject, requestId);
        return save(repository.findByEnterpriseId(created.enterpriseId()).orElseThrow(), name, registration);
    }

    @Transactional
    public Row update(String id, long version, String name, EnterpriseRegistration registration) {
        return save(lockVersion(id, version), name, registration);
    }

    @Transactional
    public Row disable(String id, long version, String actor, String requestId) {
        var entity = lockVersion(id, version);
        if (!"DISABLED".equals(entity.status()))
            registry.changeStatus(entity, "DISABLED", "disable", actor, requestId);
        return row(entity);
    }

    @Transactional
    public void delete(String id, long version, String actor, String requestId) {
        registry.changeStatus(lockVersion(id, version), "DELETED", "delete", actor, requestId);
    }

    private EnterpriseEntity lockVersion(String id, long version) {
        var entity = repository.lockByEnterpriseId(id).orElseThrow(() ->
                SummerException.withMessage(DirectoryReturnCode.ENTERPRISE_NOT_FOUND, "企业不存在"));
        if (entity.version() != version)
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "企业信息已变更，请刷新后重试");
        return entity;
    }

    private Row save(EnterpriseEntity entity, String name, EnterpriseRegistration registration) {
        if (registration.approvedOn() != null && registration.establishedOn() != null
                && registration.approvedOn().isBefore(registration.establishedOn()))
            throw SummerException.withMessage(CommonReturnCode.INVALID_ARGUMENT, "核准日期不能早于成立日期");
        entity.register(name, registration);
        try {
            return row(repository.saveAndFlush(entity));
        } catch (DataIntegrityViolationException duplicate) {
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "统一社会信用代码已被使用", duplicate);
        }
    }
}
