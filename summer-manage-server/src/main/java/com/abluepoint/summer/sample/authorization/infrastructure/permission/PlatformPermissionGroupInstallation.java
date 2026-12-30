package com.abluepoint.summer.sample.authorization.infrastructure.permission;

import com.abluepoint.summer.sample.authorization.application.permission.MenuCatalogService;
import com.abluepoint.summer.sample.authorization.application.permission.MenuPublicationState;
import com.abluepoint.summer.sample.catalog.PublishedDictionaryOptions;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** One-time classification and navigation definitions. No role grants or menu changes. */
@Component
@ConditionalOnProperty(name = "spring.flyway.enabled", havingValue = "true", matchIfMissing = true)
public class PlatformPermissionGroupInstallation {
  private static final Domain PLATFORM = Domain.platform();
  private static final String MANAGEMENT = ManagedAuthorizationBootstrap.managementGroup(PLATFORM);
  private final JpaQueries db;
  private final MenuCatalogService menus;
  private final MenuPublicationState publication;
  private final PlatformDirectoryInstallation directory;

  public PlatformPermissionGroupInstallation(JpaQueries db, MenuCatalogService menus,
                                             MenuPublicationState publication, PlatformDirectoryInstallation directory) {
    this.db = db;
    this.menus = menus;
    this.publication = publication;
    this.directory = directory;
  }

  // Menu keys identify the layout. Keep existing group IDs, including those predating the menu.
  // Declaration order breaks ties in the Web sidebar and supplies the unpublished layout.
  private record Group(String menu, String parent, String name, String id, String original) {
    Group(String menu, String parent, String name) {
      this(menu, parent, name, groupId(menu), name);
    }
  }

  private static String groupId(String menu) {
    return menu.replace('/', '-');
  }

  private static final List<Group> GROUPS = List.of(
      new Group("user-management", null, "用户管理"),
      new Group("personal-center", "user-management", "个人中心"),
      new Group("personal-devices", "user-management", "设备管理"),
      new Group("personal-sessions", "user-management", "会话管理"),
      new Group("enterprise-management", null, "企业管理"),
      new Group("enterprise/information", "enterprise-management", "企业信息管理", "tenant-information", "本企业信息"),
      new Group("enterprise/users", "enterprise-management", "成员管理"),
      new Group("organization", "enterprise-management", "部门管理"),
      new Group("enterprise/user-groups", "enterprise-management", "用户组管理"),
      new Group("roles", "enterprise-management", "角色管理"),
      new Group("application-access", null, "应用管理"),
      new Group("oauth-clients", "application-access", "应用列表"),
      new Group("application-api", "application-access", "应用接口"),
      new Group("agent-management-directory", null, "Agent 管理"),
      new Group("agent-management", "agent-management-directory", "运行时管理", "tenant-agent-runtimes", "运行时连接"),
      new Group("agent-execution", "agent-management-directory", "智能体", "tenant-agent-execution", "Agent 执行"),
      new Group("tenant-agent-identities", "agent-management-directory", "Agent 身份（历史）", "tenant-agent-identities", "Agent 管理"),
      new Group("platform-management", null, "平台管理"),
      new Group("auth-users", "platform-management", "平台用户管理", "platform-users", "平台用户管理"),
      new Group("platform/administrators", "platform-management", "平台管理员管理"),
      new Group("platform/organization", "platform-management", "平台组织机构管理", "platform-directory", "平台组织机构"),
      new Group("platform/user-groups", "platform-management", "平台用户组管理", "user-groups", "平台用户组管理"),
      new Group("platform/roles", "platform-management", "平台角色管理"),
      new Group("platform/enterprise-information", "platform-management", "平台企业管理", "enterprise-information", "平台企业管理"),
      new Group("personal-user-management", "platform-management", "个人用户权限"),
      new Group("platform/personal-user-groups", "personal-user-management", "个人用户组管理", "personal-user-groups", "个人用户组管理"),
      new Group("platform/personal-roles", "personal-user-management", "个人角色管理", "personal-roles", "个人角色管理"),
      new Group("message-management", null, "消息管理"),
      new Group("system-messages", "message-management", "系统消息"),
      new Group("system-message-admin", "message-management", "系统消息管理"),
      new Group("platform-management-files", null, "文件管理"),
      new Group("platform/file-repositories", "platform-management-files", "文件存储库", "file-repositories", "文件存储库"),
      new Group("platform/file-storage-policies", "platform-management-files", "文件存储策略", "file-storage-policies", "文件存储策略"),
      new Group("platform/files", "platform-management-files", "文件管理器", "files", "文件管理器"),
      new Group("access-control", null, "访问控制"),
      new Group("interface-resources", "access-control", "接口资源"),
      new Group("permissions", "access-control", "权限管理"),
      new Group("menu-manifest", "access-control", "菜单管理"),
      new Group("dictionary", null, "字典与字典组"),
      new Group("dictionary/manage", "dictionary", "字典管理"),
      new Group("dictionary/groups", "dictionary", "字典组管理"),
      new Group("dictionary/divisions", "dictionary", "省市区管理"),
      new Group("system-management", null, "系统管理"),
      new Group("system-parameters", "system-management", "系统参数", "platform-system-parameters", "平台系统参数"),
      new Group("system-settings", "system-management", "系统设置"),
      new Group("network-connections", "system-management", "网络连接", "connection-management", "连接管理"),
      new Group("connection-servers", "network-connections", "服务端", "connection-servers", "网络连接服务端"),
      new Group("connection-clients", "network-connections", "客户端", "connection-clients", "网络连接客户端"),
      new Group("mail-management", "system-management", "邮箱管理"),
      new Group("mail-accounts", "mail-management", "邮箱账号"),
      new Group("mail-templates", "mail-management", "邮件模板"),
      new Group("mail-send-records", "mail-management", "邮件发送记录"),
      new Group("log-management", "system-management", "日志管理"),
      new Group("login-logs", "log-management", "登录日志"),
      new Group("plugins", null, "插件管理"),
      new Group("common", null, "通用权限", MANAGEMENT, "管理"));

  private record Move(String source, String code, String menu, String before, String after) {
    Move(String source, String code, String menu) {
      this(source, code, menu, null, null);
    }
  }

  private List<Move> moves(Map<String, String> sharedTitles) {
    var moves = new ArrayList<Move>();
    for (String id : List.of("personal-center", "personal-devices", "personal-sessions"))
      moves.add(new Move("user-management", "user-management-" + id, id));
    moves.add(new Move("message-management", "message-management-system-messages", "system-messages"));
    moves.add(new Move("application-access", "application-access-delete", "oauth-clients"));
    for (String operation : List.of("roster", "group-assignment"))
      moves.add(new Move("platform-directory", "platform-directory-" + operation, "platform/administrators"));

    for (String menu : List.of("auth-users", "oauth-clients", "permissions", "interface-resources",
        "menu-manifest", "enterprise/users", "enterprise/user-groups"))
      moves.add(new Move(MANAGEMENT, "management-navigation-" + menu, menu));
    moves.add(navigation(sharedTitles, "organization", "部门管理", "enterprise/users", "成员管理"));
    moves.add(navigation(sharedTitles, "roles", "角色管理", "enterprise/user-groups", "用户组管理"));
    moves.add(new Move(MANAGEMENT, "management-read", "common", "查看权限与角色", "查看平台管理信息（跨模块）"));
    moves.add(new Move(MANAGEMENT, "management-write", "common", "管理权限与角色", "维护平台管理信息（跨模块）"));
    moves.add(new Move(MANAGEMENT, "management-navigation-system-management", "system-management",
        "menu.systemManagement导航", "系统管理导航"));
    moves.add(new Move(MANAGEMENT, "management-navigation-network-connections", "network-connections",
        "menu.networkConnections导航", "网络连接导航"));
    moves.add(new Move(MANAGEMENT, "management-navigation-system-parameters", "system-parameters",
        "menu.systemParameters导航", "系统参数导航（初始）"));
    moves.add(new Move(MANAGEMENT, "management-navigation-connection-servers", "connection-servers",
        "menu.connectionServers导航", "网络连接服务端导航（初始）"));
    moves.add(new Move(MANAGEMENT, "management-navigation-connection-clients", "connection-clients",
        "menu.connectionClients导航", "网络连接客户端导航（初始）"));

    moves.add(new Move(MANAGEMENT, "catalog.common.access.access-control.menu", "access-control"));
    moves.add(new Move(MANAGEMENT, "catalog.common.access.platform.roles.menu", "platform/roles"));
    for (String menu : List.of("dictionary", "dictionary/manage", "dictionary/groups", "dictionary/divisions"))
      moves.add(new Move(MANAGEMENT, "catalog.common.dict." + menu.replace('/', '.') + ".menu", menu));
    for (String operation : List.of("view", "edit", "publish", "rollback"))
      moves.add(new Move(MANAGEMENT, "catalog.platform.dict.dictionaries." + operation, "dictionary/manage"));
    for (String operation : List.of("view", "edit", "delete"))
      moves.add(new Move(MANAGEMENT, "catalog.platform.dict.administrative-divisions." + operation, "dictionary/divisions"));
    moves.add(new Move(MANAGEMENT, "platform-dictionaries-data", "dictionary/manage"));
    return moves;
  }

  private Move navigation(Map<String, String> sharedTitles, String menu, String title,
                          String otherMenu, String otherTitle) {
    String code = "management-navigation-" + menu;
    var bindings = db.queryForList("""
        select r.resource_id from summer_permission_resource r join summer_permission p
          on p.domain_key=r.domain_key and p.permission_id=r.permission_id
        where p.domain_key=? and p.code=? and r.resource_type='MENU'
        """, String.class, PLATFORM.key(), code);
    if (!new HashSet<>(bindings).equals(Set.of(menu, otherMenu))) return new Move(MANAGEMENT, code, menu);
    String shared = otherTitle + "与" + title;
    sharedTitles.put(menu, shared);
    return new Move(MANAGEMENT, code, menu, title + "导航", shared + "导航");
  }

  // Boot publishes ACCEPTING_TRAFFIC after all ApplicationReadyEvent directory installers.
  @EventListener
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void install(AvailabilityChangeEvent<ReadinessState> event) {
    if (event.getState() != ReadinessState.ACCEPTING_TRAFFIC) return;
    if (!db.queryForList("select engine_mode from summer_authorization_domain where domain_key=? for update",
        String.class, PLATFORM.key()).equals(List.of("MANAGED"))) return;
    var installed = db.queryForList("select id from summer_platform_directory_install where id in (54,55,56)", Integer.class);
    if (installed.size() == 3) return;
    var layout = webLayout();
    int changed = installed.contains(54) ? 0 : classify(layout);
    changed += installNavigation(layout, installed);
    if (changed > 0)
      db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
  }

  private int classify(Map<String, Map<String, Object>> layout) {
    var existing = new HashMap<String, String>();
    for (var row : db.queryForList("select group_id,parent_group_id from summer_permission_group where domain_key=?", PLATFORM.key()))
      existing.put((String) row.get("group_id"), (String) row.get("parent_group_id"));
    var permissions = new HashMap<String, Map<String, Object>>();
    for (var row : db.queryForList("select code,group_id,name from summer_permission where domain_key=?", PLATFORM.key()))
      permissions.put((String) row.get("code"), row);
    var sharedTitles = new HashMap<String, String>();
    var pending = moves(sharedTitles).stream().filter(move -> {
      var row = permissions.get(move.code());
      return row != null && move.source().equals(row.get("group_id"))
          && (!move.menu().equals("common") || row.get("name").equals(move.before()));
    }).toList();

    var groups = new LinkedHashMap<String, Group>();
    for (Group group : GROUPS) groups.put(group.menu(), group);
    int changed = arrangeGroups(groups, existing, pending, sharedTitles, layout);
    for (Move move : pending) {
      String name = (String) permissions.get(move.code()).get("name");
      if (name.equals(move.before())) name = move.after();
      changed += db.update("""
          update summer_permission set group_id=?,name=?,version=version+1
          where domain_key=? and code=? and group_id=?
          """, groups.get(move.menu()).id(), name, PLATFORM.key(), move.code(), move.source());
    }
    db.update("insert into summer_platform_directory_install values (54)");
    return changed;
  }

  // The published Web layout owns the hierarchy. Only known directories can be included as ancestors.
  private static final Map<String, String> DIRECTORIES = Map.ofEntries(
      Map.entry("arco-examples", "前端示例"), Map.entry("dashboard", "仪表盘"),
      Map.entry("visualization", "数据可视化"), Map.entry("list", "列表页"),
      Map.entry("form", "表单页"), Map.entry("profile", "详情页"),
      Map.entry("result", "结果页"), Map.entry("exception", "异常页"), Map.entry("user", "个人中心"),
      Map.entry("platform-workspace", "管理工作台"), Map.entry("customer", "客户管理"),
      Map.entry("diagnostics", "运行诊断"));

  private static final Map<String, String> NAVIGATION_PAGES = Map.ofEntries(
      Map.entry("welcome", "欢迎"), Map.entry("dashboard/workplace", "工作台"),
      Map.entry("dashboard/monitor", "实时监控"), Map.entry("visualization/data-analysis", "分析页"),
      Map.entry("visualization/multi-dimension-data-analysis", "多维数据分析"),
      Map.entry("list/search-table", "查询表格"), Map.entry("list/card", "卡片列表"),
      Map.entry("form/group", "分组表单"), Map.entry("form/step", "分步表单"),
      Map.entry("profile/basic", "基础详情页"), Map.entry("result/success", "成功页"),
      Map.entry("result/error", "失败页"), Map.entry("exception/403", "403"),
      Map.entry("exception/404", "404"), Map.entry("exception/500", "500"),
      Map.entry("user/info", "用户信息"), Map.entry("user/setting", "用户设置"),
      Map.entry("customer/drawer", "客户管理 · 抽屉模式"), Map.entry("customer/modal", "客户管理 · 弹窗模式"),
      Map.entry("customer/page", "客户管理 · 页面模式"), Map.entry("statistics", "业务统计"),
      Map.entry("tasks", "定时任务"), Map.entry("messages", "实时消息"),
      Map.entry("sessions", "登录会话"),
      Map.entry("security-keys", "签名密钥"), Map.entry("audit", "操作流水"),
      Map.entry("diagnostics/redis", "Redis 健康"), Map.entry("diagnostics/runtime", "运行监控"),
      Map.entry("diagnostics/release", "升级预检"), Map.entry("diagnostics/resilience", "韧性控制"));

  private Map<String, Map<String, Object>> webLayout() {
    var layout = new HashMap<String, Map<String, Object>>();
    if (publication.read().published()) {
      for (var item : menus.effectiveCatalog())
        if (PublishedDictionaryOptions.isWebClient(item.get("clientCode"))) layout.put((String) item.get("menuId"), item);
    }
    return layout;
  }

  private static String title(Map<String, Object> item, String fallback) {
    String name = item == null ? null : (String) item.get("titleKey");
    return name == null || name.startsWith("menu.") || name.isBlank() || name.length() > 200
        ? fallback : name;
  }

  private static Deque<String> menuPath(String page, Map<String, Map<String, Object>> layout) {
    var path = new ArrayDeque<String>();
    path.push(page);
    String parent = (String) layout.get(page).get("parentMenuId");
    while (parent != null) {
      if (!layout.containsKey(parent) || !DIRECTORIES.containsKey(parent) || path.contains(parent))
        return new ArrayDeque<>();
      path.push(parent);
      parent = (String) layout.get(parent).get("parentMenuId");
    }
    return path;
  }

  // Keep disabled branches configurable. Never change their layout, existing bindings or grants.
  private int installNavigation(Map<String, Map<String, Object>> layout, List<Integer> installed) {
    var roots = Map.of("arco-examples", 55, "platform-workspace", 56);
    var pending = roots.keySet().stream()
        .filter(id -> layout.containsKey(id) && !installed.contains(roots.get(id)))
        .sorted(Comparator.comparingInt(id -> ((Number) layout.get(id).get("sortOrder")).intValue()))
        .toList();
    if (pending.isEmpty()) return 0;

    var groups = new HashSet<String>();
    int commonOrder = 0;
    for (var row : db.queryForList("""
        select group_id,sort_order from summer_permission_group where domain_key=?
        """, PLATFORM.key())) {
      String id = (String) row.get("group_id");
      groups.add(id);
      if (MANAGEMENT.equals(id)) commonOrder = ((Number) row.get("sort_order")).intValue();
    }
    var bound = new HashSet<String>();
    var incompatible = new HashSet<String>();
    for (var row : db.queryForList("""
        select r.resource_id,p.access_mode from summer_permission_resource r join summer_permission p
          on p.domain_key=r.domain_key and p.permission_id=r.permission_id
        where r.domain_key=? and r.resource_type='MENU'
        """, PLATFORM.key())) {
      String menu = (String) row.get("resource_id");
      bound.add(menu);
      if (!"AUTHORIZED".equals(row.get("access_mode"))) incompatible.add(menu);
    }

    int added = 0;
    var seen = new HashSet<String>();
    for (String page : NAVIGATION_PAGES.keySet()) {
      if (!layout.containsKey(page)) continue;
      var path = menuPath(page, layout);
      if (path.isEmpty() || !pending.contains(path.getFirst())) continue;
      seen.add(path.getFirst());
      if (bound.contains(page)) continue;
      // Deleted identities retain their codes. Never reuse a reserved code or restore a binding.
      String permission = groupId(page) + "-menu";
      if (db.queryForObject("""
          select count(*) from summer_permission_identity where domain_key=? and (permission_id=? or code=?)
          """, Integer.class, PLATFORM.key(), permission, permission) > 0) continue;

      String parentId = null;
      String pageName = title(layout.get(page), NAVIGATION_PAGES.get(page));
      for (String menu : path) {
        String id = groupId(menu);
        if (groups.add(id)) {
          var item = layout.get(menu);
          String name = menu.equals(page) ? pageName : title(item, DIRECTORIES.get(menu));
          // Fit both roots before the common group without renumbering any existing groups.
          int order = parentId == null && commonOrder >= pending.size()
              ? commonOrder - pending.size() + pending.indexOf(menu) : ((Number) item.get("sortOrder")).intValue();
          db.update("insert into summer_permission_group values (?,?,?,?,?,1)",
              PLATFORM.key(), id, parentId, name, order);
        }
        parentId = id;
      }
      // A parent with public/login access remains visible under its own policy.
      path.removeAll(incompatible);
      directory.addMenuPermission(groupId(page), pageName.length() <= 198 ? pageName + "导航" : pageName, path);
      added++;
    }
    for (String root : seen) db.update("insert into summer_platform_directory_install values (?)", roots.get(root));
    return added;
  }

  private int arrangeGroups(Map<String, Group> groups, Map<String, String> existing,
                            List<Move> pending, Map<String, String> sharedTitles,
                            Map<String, Map<String, Object>> layout) {
    var needed = new HashSet<String>();
    for (Group group : GROUPS) if (existing.containsKey(group.id())) needed.add(group.menu());
    for (Move move : pending) needed.add(move.menu());

    var parents = new HashMap<String, String>();
    for (Group group : GROUPS) {
      var item = layout.get(group.menu());
      String parent = item == null ? group.parent() : (String) item.get("parentMenuId");
      parents.put(group.menu(), parent == null || groups.containsKey(parent) ? parent : group.parent());
    }
    // A partial manifest may omit a parent, or place it under one of its fallback children.
    for (String menu : List.copyOf(needed)) {
      var chain = new HashSet<String>();
      for (String cursor = menu; cursor != null; cursor = parents.get(cursor)) {
        if (!chain.add(cursor)) {
          parents.put(cursor, null);
          break;
        }
        needed.add(cursor);
      }
    }
    var ordered = GROUPS.stream().filter(g -> needed.contains(g.menu()))
        .sorted(Comparator.comparingInt(g -> layout.containsKey(g.menu())
            ? ((Number) layout.get(g.menu()).get("sortOrder")).intValue() : Integer.MAX_VALUE))
        .toList();
    var positions = new HashMap<String, Integer>();
    var orders = new HashMap<String, Integer>();
    for (Group group : ordered) orders.put(group.menu(), positions.merge(parents.get(group.menu()), 10, Integer::sum));

    // Apply parents before children even if the published page sorts ahead of its directory.
    int changed = 0;
    var installed = new HashSet<String>();
    for (Group leaf : ordered) {
      var path = new ArrayDeque<Group>();
      for (String key = leaf.menu(); key != null && installed.add(key); key = parents.get(key))
        path.push(groups.get(key));
      for (Group group : path) {
        Group parent = groups.get(parents.get(group.menu()));
        String parentId = parent == null ? null : parent.id();
        String name = title(layout.get(group.menu()), group.name());
        if (name.equals(group.name())) name = sharedTitles.getOrDefault(group.menu(), name);
        if (!existing.containsKey(group.id())) {
          changed += db.update("insert into summer_permission_group values (?,?,?,?,?,1)",
              PLATFORM.key(), group.id(), parentId, name, orders.get(group.menu()));
          existing.put(group.id(), parentId);
        } else if (!wouldCycle(existing, group.id(), parentId)) {
          int updated = db.update("""
              update summer_permission_group set parent_group_id=?,name=?,sort_order=?,version=version+1
              where domain_key=? and group_id=? and parent_group_id is null and sort_order=0 and name=?
              """, parentId, name, orders.get(group.menu()), PLATFORM.key(), group.id(), group.original());
          if (updated > 0) existing.put(group.id(), parentId);
          changed += updated;
        }
      }
    }
    return changed;
  }

  private static boolean wouldCycle(Map<String, String> parents, String id, String parent) {
    var path = new HashSet<String>();
    path.add(id);
    for (String cursor = parent; cursor != null; cursor = parents.get(cursor))
      if (!path.add(cursor)) return true;
    return false;
  }
}
