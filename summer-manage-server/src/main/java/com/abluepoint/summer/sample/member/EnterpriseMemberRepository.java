package com.abluepoint.summer.sample.member;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

interface EnterpriseMemberRepository extends JpaRepository<EnterpriseMemberEntity, Long> {
    List<EnterpriseMemberEntity> findByTenantIdOrderByMemberId(String tenantId);
    Optional<EnterpriseMemberEntity> findByTenantIdAndMemberId(String tenantId, String memberId);
    Optional<EnterpriseMemberEntity> findByTenantIdAndSubject(String tenantId, String subject);
}
