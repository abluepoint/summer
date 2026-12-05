package com.abluepoint.summer.sample.authorization.infrastructure.permission;

import jakarta.persistence.*;
import java.util.Set;

@Entity
@Table(name = "summer_enterprise_user_group", uniqueConstraints = @UniqueConstraint(columnNames = {"enterprise_id", "name"}))
class EnterpriseUserGroupEntity {
  @Id @Column(length = 64) String id;
  @Column(name = "enterprise_id", nullable = false, length = 64) String enterpriseId;
  @Column(nullable = false, length = 200) String name;
  @Column(nullable = false, length = 500) String description;

  @ElementCollection
  @CollectionTable(name = "summer_enterprise_group_role", joinColumns = @JoinColumn(name = "group_id"))
  @Column(name = "role_id", nullable = false, length = 96)
  Set<String> roles;

  @Embeddable
  record Membership(@Column(name = "enterprise_id", nullable = false, length = 64) String enterpriseId,
                    @Column(name = "member_id", nullable = false, length = 64) String memberId) {}

  @ElementCollection
  @CollectionTable(name = "summer_enterprise_group_member", joinColumns = @JoinColumn(name = "group_id"))
  Set<Membership> members;
}
