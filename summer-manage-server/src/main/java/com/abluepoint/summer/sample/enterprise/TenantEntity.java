package com.abluepoint.summer.sample.enterprise;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** Flyway owns the foreign keys. These mappings also define the Hibernate-managed test schema. */
@Entity
@Table(name = "summer_tenant")
class TenantEntity {
    @Id @Column(length = 64) String tenantId;
    @Column(nullable = false, unique = true, length = 64) String customerId;
    @Column(nullable = false, length = 32) String status;
    @Column(nullable = false) Instant createdAt;
}

@Entity
@Table(name = "summer_customer")
class CustomerEntity {
    @Id @Column(length = 64) String customerId;
    @Column(nullable = false, length = 16) String customerType;
    @Column(unique = true) Long personalAccountId;
    @Column(unique = true, length = 64) String enterpriseId;
    @Column(unique = true, length = 64) String familyId;
    @Column(nullable = false) Instant createdAt;
}
