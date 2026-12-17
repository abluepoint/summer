package com.abluepoint.summer.sample.family;

import jakarta.persistence.*;
import java.time.Instant;

// Also supplies the schema for Hibernate-managed tests.
@Entity
@Table(name = "summer_family")
class FamilyEntity {
    @Id @Column(length = 64) String familyId;
    @Column(nullable = false, length = 80) String name;
    @Column(nullable = false, length = 32) String status;
    @Version long version;
    @Column(length = 64) String transferTo;
    Instant transferUntil;
    @Column(nullable = false) Instant createdAt;
}

@Entity
@Table(name = "summer_family_invitation")
class FamilyInvitationEntity {
    @Id @Column(length = 64) String invitationId;
    @Column(nullable = false, length = 64) String tenantId;
    @Column(nullable = false, length = 64) String inviterId;
    @Column(nullable = false) long accountId;
    @Column(nullable = false, length = 16) String status;
    @Column(nullable = false) Instant expiresAt;
    @Column(nullable = false) Instant createdAt;
}
