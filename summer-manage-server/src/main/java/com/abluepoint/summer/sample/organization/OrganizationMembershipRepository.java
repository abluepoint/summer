package com.abluepoint.summer.sample.organization;

import org.springframework.data.jpa.repository.JpaRepository;

interface OrganizationMembershipRepository extends JpaRepository<OrganizationMembershipEntity, Long> {
    java.util.List<OrganizationMembershipEntity> findByTenantIdAndMemberId(String tenantId, String memberId);
    void deleteByTenantIdAndMemberId(String tenantId, String memberId);
}
