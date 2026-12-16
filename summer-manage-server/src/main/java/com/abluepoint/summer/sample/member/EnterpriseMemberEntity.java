package com.abluepoint.summer.sample.member;

import com.abluepoint.summer.data.jpa.entity.BaseLongEntity;
import jakarta.persistence.*;

@Entity
@Table(name = "summer_tenant_member", uniqueConstraints = {
        @UniqueConstraint(name = "uk_summer_member_tenant_id", columnNames = {"tenant_id", "member_id"}),
        @UniqueConstraint(name = "uk_summer_member_tenant_subject", columnNames = {"tenant_id", "subject"})})
class EnterpriseMemberEntity extends BaseLongEntity {
    @Column(name = "tenant_id", nullable = false, length = 64) String tenantId;
    @Column(nullable = false, length = 64) String memberId;
    @Column(nullable = false, length = 128) String subject;
    @Column(nullable = false, length = 200) String displayName;
    @Column(nullable = false, length = 254) String email;
    @Column(nullable = false, length = 32) String status;
    @Version long version;
    protected EnterpriseMemberEntity() {}
    EnterpriseMemberEntity(String tenantId, String memberId, String subject, String displayName, String email, String status) {
        this.tenantId = tenantId; this.memberId = memberId; this.subject = subject;
        this.displayName = displayName; this.email = email; this.status = status;
    }
}
