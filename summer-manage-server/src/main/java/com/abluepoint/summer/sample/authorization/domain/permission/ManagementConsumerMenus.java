package com.abluepoint.summer.sample.authorization.domain.permission;

import com.abluepoint.summer.sample.catalog.PublishedDictionaryOptions;
import java.util.List;
import java.util.Set;

/** Fresh, unpublished management page metadata. MENU entries never grant API access. */
@org.springframework.modulith.NamedInterface("management")
public final class ManagementConsumerMenus {
  public static final Set<String> PLATFORM_DICTIONARY_PAGES =
      Set.of("dictionary/manage", "dictionary/groups", "dictionary/divisions");

  public record Page(String id, String title) {}

  public static final Page USER_DIRECTORY = new Page("user-management", "menu.userManagement");
  public static final Page MESSAGE_DIRECTORY = new Page("message-management", "消息管理");
  public static final Page MESSAGE_ADMIN = new Page("system-message-admin", "系统消息管理");
  public static final Page SYSTEM_MESSAGES = new Page("system-messages", "系统消息");
  public static final Page PERSONAL_CENTER = new Page("personal-center", "menu.user");
  public static final Page PERSONAL_SESSIONS = new Page("personal-sessions", "menu.personalSessions");
  public static final Page PERSONAL_DEVICES = new Page("personal-devices", "menu.personalDevices");
  public static final Page SYSTEM_MANAGEMENT = new Page("system-management", "menu.systemManagement");
  public static final Page SYSTEM_SETTINGS = new Page("system-settings", "menu.systemSettings");
  public static final Page PLUGINS = new Page("plugins", "插件管理"); // Step 67, before the page was grouped.
  public static final Page PLUGIN_DIRECTORY = new Page("plugin-management", "插件管理");
  public static final Page TASKS = new Page("tasks", "定时任务");
  public static final Page PLUGIN_LIST = new Page("plugins", "插件列表");
  public static final Page PLUGIN_SOURCES = new Page("plugin-data-sources", "数据源管理");
  public static final Page PAGE_SETTINGS = new Page("page-settings", "settings.title");
  public static final Page CONNECTION_MANAGEMENT = new Page("connection-management", "menu.connectionManagement");
  public static final Page NETWORK_CONNECTIONS = new Page("network-connections", "menu.networkConnections");
  public static final Page CONNECTION_SERVERS = new Page("connection-servers", "menu.connectionServers");
  public static final Page CONNECTION_CLIENTS = new Page("connection-clients", "menu.connectionClients");
  public static final Page SYSTEM_PARAMETERS = new Page("system-parameters", "menu.systemParameters");
  public static final Page MAIL_MANAGEMENT = new Page("mail-management", "menu.mailManagement");
  public static final Page MAIL_ACCOUNTS = new Page("mail-accounts", "menu.mailAccounts");
  public static final Page MAIL_TEMPLATES = new Page("mail-templates", "menu.mailTemplates");
  public static final Page MAIL_SEND_RECORDS = new Page("mail-send-records", "menu.mailSendRecords");
  public static final Page LOG_MANAGEMENT = new Page("log-management", "menu.logManagement");
  public static final Page LOGIN_LOGS = new Page("login-logs", "menu.loginLogs");
  public static final Page IDENTITY = new Page("auth-users", "平台用户管理");
  public static final Page PLATFORM_DIRECTORY = new Page("platform-management", "平台管理");
  public static final Page APPLICATION_DIRECTORY = new Page("application-access", "应用管理");
  public static final Page APPLICATION_MANAGEMENT = new Page("oauth-clients", "应用列表");
  public static final Page PERSONAL_DIRECTORY = new Page("personal-user-management", "个人用户权限");
  public static final Page PERSONAL_GROUPS = new Page("platform/personal-user-groups", "个人用户组管理");
  public static final Page PERSONAL_ROLES = new Page("platform/personal-roles", "个人角色管理");
  public static final Page PLATFORM_FAMILIES = new Page("platform/family-information", "平台家庭管理");
  public static final Page FAMILY_PERMISSIONS = new Page("family-user-management", "家庭用户权限");
  public static final Page FAMILY_GROUPS = new Page("platform/family-user-groups", "家庭用户组管理");
  public static final Page FAMILY_ROLES = new Page("platform/family-roles", "家庭角色管理");
  public static final List<Page> PLATFORM_FAMILY_PAGES =
      List.of(PLATFORM_FAMILIES, FAMILY_PERMISSIONS, FAMILY_GROUPS, FAMILY_ROLES);
  public static final Page FAMILY_DIRECTORY = new Page("family-management", "家庭管理");
  public static final Page FAMILY_MEMBERS = new Page("family/members", "家庭成员");
  public static final Page FAMILY_INFORMATION = new Page("family/information", "家庭信息");
  public static final List<Page> FAMILY_PAGES = List.of(FAMILY_DIRECTORY, FAMILY_MEMBERS, FAMILY_INFORMATION);

  public static boolean family(String id) {
    return FAMILY_PAGES.stream().anyMatch(page -> page.id().equals(id));
  }

  public static final Page ENTERPRISE_DIRECTORY = new Page("enterprise-management", "企业管理");
  public static final Page ENTERPRISE_INFO = new Page("platform/enterprise-information", "平台企业管理");
  public static final Page FILE_DIRECTORY = new Page("platform-management-files", "文件管理");
  public static final Page FILE_REPOSITORIES = new Page("platform/file-repositories", "文件存储库");
  public static final Page FILE_MANAGER = new Page("platform/files", "文件管理器");
  public static final Page FILE_STORAGE_POLICY = new Page("platform/file-storage-policies", "文件存储策略");

  public static final Page TENANT_INFORMATION = new Page("enterprise/information", "企业信息管理");
  public static final Page ENTERPRISE_USERS = new Page("enterprise/users", "成员管理");
  public static final Page ENTERPRISE_GROUPS = new Page("enterprise/user-groups", "用户组管理");
  public static final Page AGENT_DIRECTORY = new Page("agent-management-directory", "智能体");
  public static final Page RUNTIME_MANAGEMENT = new Page("agent-management", "运行时管理");
  public static final Page AGENT_EXECUTION = new Page("agent-execution", "智能体会话");

  private static boolean agentPage(String id) {
    return AGENT_EXECUTION.id().equals(id) || RUNTIME_MANAGEMENT.id().equals(id);
  }

  public static String defaultNavigationArea(String id) {
    return agentPage(id) || AGENT_DIRECTORY.id().equals(id) ? "BUSINESS" : "INHERIT";
  }

  public static String defaultClient(String id) {
    return "BUSINESS".equals(defaultNavigationArea(id))
        ? PublishedDictionaryOptions.WEB_BUSINESS_CLIENT : PublishedDictionaryOptions.WEB_CLIENT;
  }

  /** Initial placement only. A subsequently edited group is part of the published catalog. */
  public static String defaultGroup(String id) {
    return switch (id) {
      case "user-management", "enterprise-management", "family-management" -> "accounts";
      case "application-access", "agent-management", "agent-management-directory",
          "message-management", "platform-management-files" -> "services";
      default -> id.startsWith("plugins/") ? "services" : "platform";
    };
  }
  public static final List<Page> ENTERPRISE_PAGES = List.of(
      ENTERPRISE_USERS, new Page("organization", "部门管理"), ENTERPRISE_GROUPS, new Page("roles", "角色管理"), TENANT_INFORMATION);

  public static String platformParent(String id) {
    if (agentPage(id)) return AGENT_DIRECTORY.id();
    if (SYSTEM_MESSAGES.id().equals(id) || MESSAGE_ADMIN.id().equals(id)) return MESSAGE_DIRECTORY.id();
    if (PERSONAL_CENTER.id().equals(id) || PERSONAL_SESSIONS.id().equals(id) || PERSONAL_DEVICES.id().equals(id))
      return USER_DIRECTORY.id();
    if (SYSTEM_SETTINGS.id().equals(id) || PAGE_SETTINGS.id().equals(id)
        || SYSTEM_PARAMETERS.id().equals(id) || NETWORK_CONNECTIONS.id().equals(id)
        || MAIL_MANAGEMENT.id().equals(id) || LOG_MANAGEMENT.id().equals(id)) return SYSTEM_MANAGEMENT.id();
    if (MAIL_ACCOUNTS.id().equals(id) || MAIL_TEMPLATES.id().equals(id)
        || MAIL_SEND_RECORDS.id().equals(id)) return MAIL_MANAGEMENT.id();
    if (LOGIN_LOGS.id().equals(id)) return LOG_MANAGEMENT.id();
    if (CONNECTION_SERVERS.id().equals(id) || CONNECTION_CLIENTS.id().equals(id)) return NETWORK_CONNECTIONS.id();
    if (IDENTITY.id().equals(id)) return PLATFORM_DIRECTORY.id();
    if (PLUGIN_LIST.id().equals(id) || PLUGIN_SOURCES.id().equals(id)) return PLUGIN_DIRECTORY.id();
    if (APPLICATION_MANAGEMENT.id().equals(id)) return APPLICATION_DIRECTORY.id();
    if (FAMILY_MEMBERS.id().equals(id) || FAMILY_INFORMATION.id().equals(id)) return FAMILY_DIRECTORY.id();
    if (ENTERPRISE_PAGES.stream().anyMatch(p -> p.id().equals(id))) return ENTERPRISE_DIRECTORY.id();
    if (FAMILY_ROLES.id().equals(id) || FAMILY_GROUPS.id().equals(id)) return FAMILY_PERMISSIONS.id();
    if (FAMILY_PERMISSIONS.id().equals(id)) return PLATFORM_DIRECTORY.id();
    if (PERSONAL_GROUPS.id().equals(id) || PERSONAL_ROLES.id().equals(id)) return PERSONAL_DIRECTORY.id();
    if (FILE_REPOSITORIES.id().equals(id) || FILE_MANAGER.id().equals(id) || FILE_STORAGE_POLICY.id().equals(id))
      return FILE_DIRECTORY.id();
    return PERSONAL_DIRECTORY.id().equals(id) || id.startsWith("platform/") ? PLATFORM_DIRECTORY.id() : null;
  }

  public static int defaultOrder(Page page) {
    if (family(page.id())) return (FAMILY_PAGES.indexOf(page) + 1) * 10;
    if (page.equals(MESSAGE_ADMIN)) return 10;
    if (page.equals(AGENT_DIRECTORY) || page.equals(AGENT_EXECUTION)) return 10;
    if (page.equals(RUNTIME_MANAGEMENT)) return 20;
    if (page.equals(SYSTEM_MANAGEMENT)) return 60;
    if (page.equals(PLUGINS) || page.equals(PLUGIN_DIRECTORY)) return 102;
    if (page.equals(TASKS)) return 103;
    if (page.equals(PLUGIN_LIST)) return 10;
    if (page.equals(PLUGIN_SOURCES)) return 20;
    if (page.equals(SYSTEM_SETTINGS)) return 5;
    if (page.equals(PAGE_SETTINGS)) return 6;
    if (page.equals(PERSONAL_SESSIONS)) return 10;
    if (page.equals(PERSONAL_DEVICES)) return 5;
    if (page.equals(NETWORK_CONNECTIONS) || page.equals(CONNECTION_SERVERS)) return 10;
    if (page.equals(CONNECTION_CLIENTS)) return 20;
    if (page.equals(MAIL_MANAGEMENT)) return 20;
    if (page.equals(MAIL_TEMPLATES)) return 10;
    if (page.equals(MAIL_SEND_RECORDS)) return 20;
    if (page.equals(LOG_MANAGEMENT)) return 30;
    if (page.equals(IDENTITY)) return 5;
    if (page.equals(FILE_STORAGE_POLICY)) return 50;
    if (page.equals(ENTERPRISE_INFO)) return 50;
    if (page.equals(PLATFORM_FAMILIES)) return 55;
    if (page.equals(FAMILY_PERMISSIONS)) return 70;
    if (page.equals(FAMILY_GROUPS)) return 10;
    if (page.equals(FAMILY_ROLES)) return 20;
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
      SYSTEM_MANAGEMENT,
      SYSTEM_PARAMETERS,
      NETWORK_CONNECTIONS,
      CONNECTION_SERVERS,
      CONNECTION_CLIENTS,
      IDENTITY,
      new Page("organization", "部门管理"));

  private ManagementConsumerMenus() {}

  public static boolean contains(String id) {
    return family(id) || PLATFORM_FAMILY_PAGES.stream().anyMatch(page -> page.id().equals(id))
        || MESSAGE_DIRECTORY.id().equals(id) || SYSTEM_MESSAGES.id().equals(id) || MESSAGE_ADMIN.id().equals(id)
        || USER_DIRECTORY.id().equals(id) || PERSONAL_CENTER.id().equals(id) || PERSONAL_SESSIONS.id().equals(id)
        || PERSONAL_DEVICES.id().equals(id) || PAGE_SETTINGS.id().equals(id) || PLUGIN_LIST.id().equals(id)
        || PLUGIN_DIRECTORY.id().equals(id) || PLUGIN_SOURCES.id().equals(id) || TASKS.id().equals(id)
        || APPLICATION_DIRECTORY.id().equals(id) || AGENT_DIRECTORY.id().equals(id)
        || AGENT_EXECUTION.id().equals(id) || RUNTIME_MANAGEMENT.id().equals(id)
        || CONNECTION_MANAGEMENT.id().equals(id)
        || MAIL_MANAGEMENT.id().equals(id) || MAIL_ACCOUNTS.id().equals(id)
        || MAIL_TEMPLATES.id().equals(id)
        || MAIL_SEND_RECORDS.id().equals(id)
        || LOG_MANAGEMENT.id().equals(id) || LOGIN_LOGS.id().equals(id) || SYSTEM_SETTINGS.id().equals(id)
        || PAGES.stream().anyMatch(page -> page.id().equals(id))
        || ENTERPRISE_PAGES.stream().anyMatch(page -> page.id().equals(id));
  }
}
