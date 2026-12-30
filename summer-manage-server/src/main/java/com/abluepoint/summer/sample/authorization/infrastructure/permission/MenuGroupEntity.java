package com.abluepoint.summer.sample.authorization.infrastructure.permission;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "summer_menu_group")
class MenuGroupEntity {
  @Id @Column(name = "group_id", length = 64)
  private String id;

  @Column(name = "client_code", length = 80, nullable = false)
  private String clientCode;

  @Column(name = "name", length = 80, nullable = false)
  private String name;

  @Column(name = "sort_order", nullable = false)
  private int sortOrder;

  protected MenuGroupEntity() {}
}
