package com.abluepoint.summer.sample.family;

import java.util.List;

public enum FamilyRole {
    OWNER("所有者", "view", "self", "manage", "owner"),
    ADMIN("管理员", "view", "self", "manage"),
    MEMBER("普通成员", "view", "self");

    private final String title;
    private final List<String> permissions;

    FamilyRole(String title, String... permissions) {
        this.title = title;
        this.permissions = List.of(permissions);
    }

    public String title() { return title; }
    public String code() { return "TENANT:family-" + name().toLowerCase(java.util.Locale.ROOT); }
    public List<String> permissions() { return permissions; }
}
