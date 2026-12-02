package com.abluepoint.summer.sample.authorization.infrastructure.permission;

import jakarta.persistence.*;
import java.util.Set;

/** Flyway owns the production schema. These mappings also support Hibernate-managed profiles. */
@Entity
@Table(name = "summer_personal_user_group")
class PersonalUserGroupEntity {
  @Id @Column(length = 64) String id;
  @Column(nullable = false, unique = true, length = 200) String name;
  @Column(nullable = false, length = 500) String description;

  @Column(name = "default_group", nullable = false, columnDefinition = "boolean default false")
  boolean defaultGroup;

  @ElementCollection
  @CollectionTable(name = "summer_personal_group_role", joinColumns = @JoinColumn(name = "group_id"))
  @Column(name = "role_id", nullable = false, length = 96)
  Set<String> roles;

}

@Entity
@Table(name = "summer_personal_role")
class PersonalRoleEntity {
  @Id @Column(name = "role_id", length = 96) String roleId;
}
