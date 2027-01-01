package com.abluepoint.summer.sample.authorization.infrastructure.permission;

import static com.abluepoint.summer.sample.authorization.domain.permission.ManagementConsumerMenus.*;
import static com.abluepoint.summer.sample.catalog.PublishedDictionaryOptions.WEB_BUSINESS_CLIENT;
import static com.abluepoint.summer.sample.catalog.PublishedDictionaryOptions.WEB_CLIENT;

import com.abluepoint.summer.sample.authorization.application.permission.MenuPublicationState;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.util.*;
import java.util.stream.Collectors;

/** One-time conversion of effective navigation areas to menu clients. Called under the publication lock. */
final class MenuClientInstallation {
  private record Entry(String id, String parent, String client, String area, String title, String icon,
                       int sort, boolean customLayout) {}

  static void upgrade(JpaQueries db, MenuPublicationState publication) {
    var state = publication.read();
    if (!state.published()) return;
    long version = state.manifestVersion();
    // Step 66 must interpret missing areas using the original split layout.
    var entries = new HashMap<String, Entry>();
    for (var row : db.queryForList("""
        select m.*,coalesce(l.parent_menu_id,m.parent_menu_id) effective_parent,l.layout_id
        from summer_menu_manifest_item m left join summer_menu_domain_layout l
          on l.domain_key=? and l.menu_id=m.menu_id where m.manifest_version=?
        """, Domain.platform().key(), version)) {
      String id = (String) row.get("menu_id");
      String parent = (String) row.get("effective_parent");
      entries.put(id, new Entry(id, parent == null || parent.isBlank() ? null : parent,
          (String) row.get("client_code"), Objects.toString(row.get("navigation_area"),
              AGENT_EXECUTION.id().equals(id) ? "BUSINESS" : "INHERIT"),
          (String) row.get("title_key"), (String) row.get("icon_key"),
          ((Number) row.get("sort_order")).intValue(), row.get("layout_id") != null));
    }
    if (entries.isEmpty()) return;
    var clients = new HashMap<String, String>();
    for (Entry entry : entries.values()) clients.put(entry.id(), client(entry, entries));
    boolean promote = originalAgentFolder(db, entries, clients);
    for (Entry entry : entries.values()) {
      String id = entry.id();
      if (promote && AGENT_DIRECTORY.id().equals(id)) continue;
      boolean direct = promote && AGENT_DIRECTORY.id().equals(entry.parent());
      String client = clients.get(id);
      String parent = direct ? null : entry.parent();
      boolean root = parent == null || !client.equals(clients.get(parent));
      String group = root && WEB_CLIENT.equals(client) ? defaultGroup(id) : null;
      int order = direct && RUNTIME_MANAGEMENT.id().equals(id)
          ? entries.get(AGENT_DIRECTORY.id()).sort() : entry.sort();
      db.update("""
          update summer_menu_manifest_item set client_code=?,menu_group_id=?,sort_order=?,
            parent_menu_id=case when ? then null else parent_menu_id end,
            navigation_area=?,manifest_version=?,updated_at=CURRENT_TIMESTAMP(6)
          where menu_id=? and manifest_version=?
          """, client, group, order, direct, WEB_BUSINESS_CLIENT.equals(client) ? "BUSINESS" : entry.area(),
          version + 1, id, version);
    }
    // Retiring a pristine wrapper leaves its previous identity intact for historical reads.
    publication.published(version + 1);
  }

  private static String client(Entry entry, Map<String, Entry> entries) {
    if (!WEB_CLIENT.equals(entry.client())) return entry.client();
    var seen = new HashSet<String>();
    while (entry != null && seen.add(entry.id())) {
      if ("BUSINESS".equals(entry.area())) return WEB_BUSINESS_CLIENT;
      if (!"INHERIT".equals(entry.area())) break;
      entry = entries.get(entry.parent());
    }
    return WEB_CLIENT;
  }

  private static boolean originalAgentFolder(JpaQueries db, Map<String, Entry> entries, Map<String, String> clients) {
    var folder = entries.get(AGENT_DIRECTORY.id());
    if (folder == null || folder.parent() != null || folder.customLayout()
        || !"Agent 管理".equals(folder.title())
        || !Set.of("", folder.id()).contains(folder.icon())
        || !WEB_CLIENT.equals(clients.get(folder.id()))
        || !WEB_CLIENT.equals(clients.get(RUNTIME_MANAGEMENT.id()))
        || !WEB_BUSINESS_CLIENT.equals(clients.get(AGENT_EXECUTION.id()))) return false;
    var children = entries.values().stream().filter(e -> folder.id().equals(e.parent())).toList();
    if (!children.stream().map(Entry::id).collect(Collectors.toSet())
        .equals(Set.of(RUNTIME_MANAGEMENT.id(), AGENT_EXECUTION.id()))
        || children.stream().anyMatch(Entry::customLayout) || entries.get(RUNTIME_MANAGEMENT.id()).sort() != 0) return false;
    return db.queryForObject("""
        select count(*) from summer_permission_resource where resource_type='MENU' and resource_id=?
        """, Integer.class, folder.id()) == 0;
  }
}
