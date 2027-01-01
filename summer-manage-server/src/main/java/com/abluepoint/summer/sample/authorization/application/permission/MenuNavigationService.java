package com.abluepoint.summer.sample.authorization.application.permission;

import com.abluepoint.summer.sample.enterprise.CustomerTenant;
import com.abluepoint.summer.sample.authorization.domain.permission.ManagementConsumerMenus;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import com.abluepoint.summer.sample.catalog.PublishedDictionaryOptions;
import java.util.*;
import com.abluepoint.summer.sample.resource.PluginPublications;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Current MENU qualification with an enabled ancestor closure; never grants interface actions. */
@Service
public class MenuNavigationService {
  private final JpaQueries db;
  private final ManagedPermissionAccess access;
  private final TransactionTemplate fresh;
  private final MenuPublicationState publication;
  private final MenuCatalogService catalog;
  private final PluginPublications plugins;

  public MenuNavigationService(
      JpaQueries db,
      ManagedPermissionAccess access,
      PlatformTransactionManager transactions,
      MenuPublicationState publication, MenuCatalogService catalog, PluginPublications plugins) {
    this.plugins = plugins;
    this.catalog = catalog;
    this.publication = publication;
    this.db = db;
    this.access = access;
    fresh = new TransactionTemplate(transactions);
    fresh.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    fresh.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    fresh.setReadOnly(true);
  }

  public Map<String, Object> visible(Domain domain, Authentication authentication) {
    return visible(domain, authentication, null);
  }

  public Map<String, Object> visible(Domain domain, Authentication authentication, String clientCode) {
    return visible(domain, authentication, clientCode, null);
  }

  /** Read both web clients under the same authorization and publication revisions. */
  public Map<String, Object> visible(Domain domain, Authentication authentication, String clientCode,
                                     String businessClientCode) {
    Set<String> clients = new HashSet<>();
    if (clientCode != null) clients.add(clientCode);
    if (businessClientCode != null) clients.add(businessClientCode);
    for (int attempt = 0; attempt < 2; attempt++) {
      Map<String, Object> result;
      try {
        result = fresh.execute(status -> snapshot(domain, authentication, clients));
      } catch (org.springframework.dao.DataAccessException
          | org.springframework.transaction.TransactionException failure) {
        throw com.abluepoint.summer.common.error.SummerException.withMessage(
            com.abluepoint.summer.sample.error.SampleTransportReturnCode.DEPENDENCY_UNAVAILABLE,
            "Current navigation authorization unavailable");
      }
      if (result != null) return result;
    }
    throw new AccessDeniedException("Authorization changed while reading navigation");
  }

  private Map<String, Object> snapshot(Domain domain, Authentication authentication, Set<String> clients) {
    if (!access.active(domain, authentication)
        || db.queryForObject(
                "select count(*) from summer_auth_user where username=? and active=true",
                Integer.class,
                authentication.getName())
            != 1) throw new AccessDeniedException("Active managed domain identity required");
    var modes =
        db.queryForList(
            "select engine_mode from summer_authorization_domain where domain_key=?",
            String.class,
            domain.key());
    if (modes.size() != 1 || !Set.of("LEGACY", "MANAGED").contains(modes.getFirst()))
      throw new AccessDeniedException("Known authorization domain mode required");
    if ("LEGACY".equals(modes.getFirst()))
      return Map.of("engineMode", "LEGACY", "manifestVersion", 0, "items", List.of());
    long revision = revision(domain);
    Map<String, Map<String, Object>> nodes = new LinkedHashMap<>();
    var state = publication.read();
    long manifestVersion = state.manifestVersion();
    var pluginPages = new HashMap<String, Map<String, Object>>();
    var active = activePlugins(domain);
    for (var entry : active.values())
      for (String page : entry.pages().keySet()) pluginPages.put(entry.menuId(page), entry.metadata(page));
    for (var item : catalog.effectiveCatalog()) {
      String key = (String)item.get("menuId");
      if (!MenuCatalogService.pluginPage(key) || pluginPages.containsKey(key)) nodes.put(key, item);
    }
    Set<String> qualified = new HashSet<>(), visible = new HashSet<>();
    // Older catalogs use "roles" for both domains. An explicit platform page owns its
    // destination even when disabled, assigned to another client, or lacking a grant.
    boolean separatePlatformRoles = nodes.containsKey("platform/roles");
    if (Domain.platform().equals(domain) && !separatePlatformRoles && nodes.containsKey("roles")
        && "enterprise-management".equals(nodes.get("roles").get("parentMenuId"))) {
      var rolePage = nodes.get("roles");
      rolePage.put("parentMenuId", nodes.containsKey("platform-management") ? "platform-management" : null);
      rolePage.put("titleKey", "平台角色管理");
    }
    var customerType = access.customerType(domain);
    boolean family = customerType == CustomerTenant.Type.FAMILY;
    boolean personal = customerType == CustomerTenant.Type.PERSONAL;
    for (String id : nodes.keySet()) {
      // The account entry remains available before the first invitation or family creation.
      boolean accountEntry = Domain.platform().equals(domain) && ManagementConsumerMenus.FAMILY_INFORMATION.id().equals(id);
      if (!accountEntry && ManagementConsumerMenus.family(id) && !family) continue;
      if (!Domain.platform().equals(domain) &&
          ManagementConsumerMenus.PLATFORM_FAMILY_PAGES.stream().anyMatch(page -> page.id().equals(id))) continue;
      if ((personal || family) && (ManagementConsumerMenus.ENTERPRISE_DIRECTORY.id().equals(id)
          || ManagementConsumerMenus.ENTERPRISE_PAGES.stream().anyMatch(page -> page.id().equals(id)))) continue;
      if (ManagementConsumerMenus.AGENT_DIRECTORY.id().equals(id)
          || ManagementConsumerMenus.PLUGIN_DIRECTORY.id().equals(id)) continue;
      if (Domain.platform().equals(domain) ? (separatePlatformRoles && "roles".equals(id)) || Set.of("enterprise/information","organization","enterprise/users","enterprise/user-groups", ManagementConsumerMenus.RUNTIME_MANAGEMENT.id(), ManagementConsumerMenus.AGENT_EXECUTION.id()).contains(id)
          : Set.of(ManagementConsumerMenus.IDENTITY.id(),ManagementConsumerMenus.SYSTEM_PARAMETERS.id(),ManagementConsumerMenus.CONNECTION_MANAGEMENT.id(),
              ManagementConsumerMenus.PAGE_SETTINGS.id(), ManagementConsumerMenus.TASKS.id(), ManagementConsumerMenus.PLUGIN_LIST.id(), ManagementConsumerMenus.PLUGIN_SOURCES.id(),
              ManagementConsumerMenus.MAIL_MANAGEMENT.id(),ManagementConsumerMenus.MAIL_ACCOUNTS.id(),ManagementConsumerMenus.MAIL_TEMPLATES.id(),
              ManagementConsumerMenus.MAIL_SEND_RECORDS.id(), ManagementConsumerMenus.LOG_MANAGEMENT.id(),
              ManagementConsumerMenus.LOGIN_LOGS.id(),
              ManagementConsumerMenus.NETWORK_CONNECTIONS.id(),ManagementConsumerMenus.CONNECTION_SERVERS.id(),
              ManagementConsumerMenus.CONNECTION_CLIENTS.id(),"platform/roles","platform/administrators","platform/organization","platform/enterprise-information","platform/file-repositories","platform/files",ManagementConsumerMenus.FILE_STORAGE_POLICY.id(),"platform/user-groups","platform/personal-user-groups","platform/personal-roles").contains(id)) continue;
      if (!clients.isEmpty() && !clients.contains(client(nodes.get(id)))) continue;
      if (!enabledBranch(id, nodes)
          || !access.allows(domain, authentication, "MENU", id)) continue;
      if (pluginPages.containsKey(id) && !access.roleGrantsMenu(domain, authentication, id)) continue;
      if (family && !ManagementConsumerMenus.family(id) && !access.roleGrantsMenu(domain, authentication, id)) continue;
      qualified.add(id);
      String cursor = id;
      while (cursor != null && !cursor.isBlank()) {
        if (client(nodes.get(cursor)).equals(client(nodes.get(id)))) visible.add(cursor);
        Object parent = nodes.get(cursor).get("parentMenuId");
        cursor = parent == null ? null : parent.toString();
      }
    }
    var groups = catalog.groups();
    List<Map<String, Object>> items = new ArrayList<>();
    for (String id : visible) {
      var item = nodes.get(id);
      String parent = (String) item.get("parentMenuId");
      while (parent != null && !parent.isBlank() && (!visible.contains(parent)
          || !client(item).equals(client(nodes.get(parent)))))
        parent = (String) nodes.get(parent).get("parentMenuId");
      item = new LinkedHashMap<>(item);
      item.put("parentMenuId", parent == null || parent.isBlank() ? null : parent);
      var group = groups.get(item.get("groupId"));
      if (group != null && group.clientCode().equals(client(item))) item.put("group", group);
      boolean page = qualified.contains(id);
      item.put("navOnly", !page);
      item.put("pageEligible", page);
      if (page && pluginPages.containsKey(id)) item.put("pluginPage", pluginPages.get(id));
      item.put("actions", List.of());
      items.add(item);
    }
    items.sort(
        Comparator.<Map<String, Object>>comparingInt(x -> ((Number) x.get("sortOrder")).intValue())
            .thenComparing(x -> ManagementConsumerMenus.AGENT_DIRECTORY.id().equals(x.get("menuId"))
                ? ManagementConsumerMenus.APPLICATION_DIRECTORY.id() + "~" : x.get("menuId").toString()));
    if (!active.entrySet().stream().allMatch(e -> plugins.ready(e.getValue()))
        || revision != revision(domain)
        || !state.equals(publication.read())
        || !modes.equals(
            db.queryForList(
                "select engine_mode from summer_authorization_domain where domain_key=?",
                String.class,
                domain.key()))) return null;
    return Map.of(
        "engineMode",
        "MANAGED",
        "manifestVersion",
        manifestVersion,
        "authorizationRevision",
        revision,
        "items",
        items);
  }

  private Map<String, PluginPublications.Entry> activePlugins(Domain domain) {
    var result = new HashMap<String, PluginPublications.Entry>();
    for (var entry : plugins.entries())
      if (domain.kind().equals(entry.domain()) && plugins.ready(entry)) result.put(entry.id(), entry);
    return result;
  }

  private static String client(Map<String, Object> item) {
    return Objects.toString(item.get("clientCode"), PublishedDictionaryOptions.WEB_CLIENT);
  }

  private boolean enabledBranch(String id, Map<String, Map<String, Object>> nodes) {
    Set<String> seen = new HashSet<>();
    String cursor = id;
    while (cursor != null && !cursor.isBlank()) {
      var item = nodes.get(cursor);
      if (item == null || !Boolean.TRUE.equals(item.get("enabled")) || !seen.add(cursor))
        return false;
      Object parent = item.get("parentMenuId");
      cursor = parent == null ? null : parent.toString();
    }
    return true;
  }

  private long revision(Domain domain) {
    return db.queryForObject(
        "select revision from summer_authorization_domain where domain_key=?",
        Long.class,
        domain.key());
  }
}
