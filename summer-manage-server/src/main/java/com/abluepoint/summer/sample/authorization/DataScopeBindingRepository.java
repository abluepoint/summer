package com.abluepoint.summer.sample.authorization;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

interface DataScopeBindingRepository extends JpaRepository<DataScopeBindingEntity, String> {
    List<DataScopeBindingEntity> findByTenantIdAndResourceOrderBySubjectTypeAscSubjectIdAsc(String tenantId, String resource);
    Optional<DataScopeBindingEntity> findByTenantIdAndResourceAndSubjectTypeAndSubjectId(String tenantId, String resource, String subjectType, String subjectId);
}
