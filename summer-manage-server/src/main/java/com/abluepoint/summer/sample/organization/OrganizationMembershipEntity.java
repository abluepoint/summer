package com.abluepoint.summer.sample.organization;

import com.abluepoint.summer.data.jpa.entity.BaseLongEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

@Entity
@Table(name = "summer_organization_membership", uniqueConstraints = @UniqueConstraint(name = "uk_summer_org_membership", columnNames = {"tenant_id", "member_id", "organization_id"}))
class OrganizationMembershipEntity extends BaseLongEntity {
    @Column(name = "tenant_id", nullable = false, length = 64) String tenantId;
    @Column(nullable = false, length = 64) String memberId;
    @Column(nullable = false, length = 64) String organizationId;
    @Column(nullable = false) boolean primaryOrganization;
    protected OrganizationMembershipEntity() {}
    OrganizationMembershipEntity(String tenantId, String memberId, String organizationId, boolean primaryOrganization) { this.tenantId = tenantId; this.memberId = memberId; this.organizationId = organizationId; this.primaryOrganization = primaryOrganization; }
    String tenantId() { return tenantId; }
    String memberId() { return memberId; }
    String organizationId() { return organizationId; }
    boolean primaryOrganization() { return primaryOrganization; }
}
