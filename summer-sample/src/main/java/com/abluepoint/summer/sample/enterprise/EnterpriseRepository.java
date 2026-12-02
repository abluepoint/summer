package com.abluepoint.summer.sample.enterprise;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Query;

interface EnterpriseRepository extends JpaRepository<EnterpriseEntity, Long> {
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from EnterpriseEntity e where e.enterpriseId = :enterpriseId and e.status <> 'DELETED'")
    Optional<EnterpriseEntity> lockByEnterpriseId(@org.springframework.data.repository.query.Param("enterpriseId") String enterpriseId);
    @Query("select e from EnterpriseEntity e where e.status <> 'DELETED' order by e.name,e.enterpriseId")
    List<EnterpriseEntity> listCurrent();

    boolean existsByEnterpriseId(String enterpriseId);
    boolean existsByEnterpriseIdAndStatus(String enterpriseId, String status);
    boolean existsByCodeIgnoreCase(String code);
    @Query("select e from EnterpriseEntity e where e.enterpriseId = :enterpriseId and e.status <> 'DELETED'")
    Optional<EnterpriseEntity> findByEnterpriseId(String enterpriseId);
    Optional<EnterpriseEntity> findByCodeIgnoreCase(String code);
}
