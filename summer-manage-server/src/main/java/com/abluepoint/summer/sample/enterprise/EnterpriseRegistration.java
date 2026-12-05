package com.abluepoint.summer.sample.enterprise;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.time.LocalDate;

@Embeddable
public record EnterpriseRegistration(
        @Column(length = 18, unique = true) String creditCode,
        @Column(length = 200) String registrationNumber,
        @Column(length = 200) String legalRepresentative,
        @Column(length = 200) String enterpriseType,
        LocalDate establishedOn,
        @Column(length = 200) String registeredCapital,
        LocalDate approvedOn,
        @Column(length = 200) String registrationAuthority,
        @Column(length = 200) String registrationStatus,
        @Column(length = 120) String province,
        @Column(length = 120) String city,
        @Column(length = 120) String district,
        @Column(length = 500) String address) {}
