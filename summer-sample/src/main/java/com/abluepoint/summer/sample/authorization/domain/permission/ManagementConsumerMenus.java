package com.abluepoint.summer.sample.authorization.domain.permission;

import java.util.List;
import java.util.Set;

/** Fresh, unpublished management page metadata. MENU entries never grant API access. */
public final class ManagementConsumerMenus {
  public static final Set<String> PLATFORM_DICTIONARY_PAGES =
      Set.of("dictionary/manage", "dictionary/groups", "dictionary/divisions");

  public record Page(String id, String title) {}

  public static final Page USER_DIRECTORY = new Page("user-management", "menu.userManagement");
  public static final Page PERSONAL_CENTER = new Page("personal-center", "menu.user");
  public static final Page SYSTEM_PARAMETERS = new Page("system-parameters", "menu.systemParameters");
  public static final Page IDENTITY = new Page("auth-users", "平台用户管理");
  public static final Page PLATFORM_DIRECTORY = new Page("platform-management", "平台管理");
  public static final Page APPLICATION_DIRECTORY = new Page("application-access", "应用接入");
  public static final Page APPLICATION_MANAGEMENT = new Page("oauth-clients", "应用管理");
  public static final Page PERSONAL_DIRECTORY = new Page("personal-user-management", "个人用户权限");
  public static final Page PERSONAL_GROUPS = new Page("platform/personal-user-groups", "个人用户组管理");
  public static final Page PERSONAL_ROLES = new Page("platform/personal-roles", "个人角色管理");
  public static final Page ENTERPRISE_DIRECTORY = new Page("enterprise-management", "企业管理");
  public static final Page ENTERPRISE_INFO = new Page("platform/enterprise-information", "平台企业管理");
  public static final Page FILE_DIRECTORY = new Page("platform-management-files", "文件管理");
  public static final Page FILE_REPOSITORIES = new Page("platform/file-repositories", "文件存储库");
  public static final Page FILE_MANAGER = new Page("platform/files", "文件管理器");
  public static final Page FILE_STORAGE_POLICY = new Page("platform/file-storage-policies", "文件存储策略");

  public static final Page TENANT_INFORMATION = new Page("enterprise/information", "企业信息管理");
  public static final Page ENTERPRISE_USERS = new Page("enterprise/users", "成员管理");
  public static final Page ENTERPRISE_GROUPS = new Page("enterprise/user-groups", "用户组管理");
  public static final List<Page> ENTERPRISE_PAGES = List.of(
      ENTERPRISE_USERS, new Page("organization", "部门管理"), ENTERPRISE_GROUPS, new Page("roles", "角色管理"), TENANT_INFORMATION);

  public static String platformParent(String id) {
    if (PERSONAL_CENTER.id().equals(id)) return USER_DIRECTORY.id();
    if (IDENTITY.id().equals(id)) return PLATFORM_DIRECTORY.id();
    if (APPLICATION_MANAGEMENT.id().equals(id)) return APPLICATION_DIRECTORY.id();
    if (ENTERPRISE_PAGES.stream().anyMatch(p -> p.id().equals(id))) return ENTERPRISE_DIRECTORY.id();
    if (PERSONAL_GROUPS.id().equals(id) || PERSONAL_ROLES.id().equals(id)) return PERSONAL_DIRECTORY.id();
    if (FILE_REPOSITORIES.id().equals(id) || FILE_MANAGER.id().equals(id) || FILE_STORAGE_POLICY.id().equals(id))
      return FILE_DIRECTORY.id();
    return PERSONAL_DIRECTORY.id().equals(id) || id.startsWith("platform/") ? PLATFORM_DIRECTORY.id() : null;
  }

  public static int defaultOrder(Page page) {
    if (page.equals(IDENTITY)) return 5;
    if (page.equals(FILE_STORAGE_POLICY)) return 50;
    if (page.equals(ENTERPRISE_INFO)) return 50;
    if (page.equals(PERSONAL_DIRECTORY)) return 60;
    int index = ENTERPRISE_PAGES.indexOf(page);
    return index < 0 ? 0 : (index + 2) * 10;
  }

  public static final List<Page> PLATFORM_DIRECTORY_PAGES = List.of(
      PLATFORM_DIRECTORY,
      new Page("platform/administrators","平台管理员管理"),
      new Page("platform/organization","平台组织机构管理"));

  public static final List<Page> PAGES = List.of(
      new Page("roles", "角色管理"),
      new Page("permissions", "权限管理"),
      new Page("menu-manifest", "菜单管理"),
      new Page("interface-resources", "接口资源"),
      APPLICATION_MANAGEMENT,
      SYSTEM_PARAMETERS,
      IDENTITY,
      new Page("organization", "部门管理"));

  private ManagementConsumerMenus() {}

  public static boolean contains(String id) {
    return USER_DIRECTORY.id().equals(id) || PERSONAL_CENTER.id().equals(id) || APPLICATION_DIRECTORY.id().equals(id)
        || PAGES.stream().anyMatch(page -> page.id().equals(id))
        || ENTERPRISE_PAGES.stream().anyMatch(page -> page.id().equals(id));
  }
}
