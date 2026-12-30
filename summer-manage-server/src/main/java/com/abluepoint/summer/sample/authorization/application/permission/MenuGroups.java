package com.abluepoint.summer.sample.authorization.application.permission;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.authorization.domain.permission.PermissionReturnCode;
import com.abluepoint.summer.sample.catalog.PublishedDictionaryOptions;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import java.util.*;

/** Non-navigable headings share the menu publication lock and version, never a permission. */
final class MenuGroups {
  record Group(String groupId, String clientCode, String name, int sortOrder) {}

  static Map<String, Group> read(JpaQueries db) {
    var groups = new LinkedHashMap<String, Group>();
    for (var row : db.queryForList("select * from summer_menu_group order by sort_order,group_id")) {
      var group = new Group((String) row.get("group_id"), (String) row.get("client_code"),
          (String) row.get("name"), ((Number) row.get("sort_order")).intValue());
      groups.put(group.groupId(), group);
    }
    return groups;
  }

  static Map<String, Group> parse(Object raw, Map<String, Group> existing,
                                  List<PublishedDictionaryOptions.Option> clients) {
    if (!(raw instanceof List<?> rows) || rows.size() > 1000) throw invalid("菜单分组列表无效");
    var groups = new LinkedHashMap<String, Group>();
    var names = new HashMap<String, Set<String>>();
    for (var value : rows) {
      if (!(value instanceof Map<?, ?> row)
          || !row.keySet().equals(Set.of("groupId", "clientCode", "name", "sortOrder"))
          || !(row.get("groupId") instanceof String id) || !id.matches("[a-z0-9_-]{1,64}")
          || !(row.get("clientCode") instanceof String client) || client.isBlank() || client.length() > 80
          || !(row.get("name") instanceof String name) || name.isBlank() || name.length() > 80
          || !(row.get("sortOrder") instanceof Number order) || order.intValue() < 0
          || order.intValue() != order.doubleValue()) throw invalid("菜单分组信息无效");
      var previous = existing.get(id);
      if ((previous == null || !client.equals(previous.clientCode()))
          && clients.stream().noneMatch(c -> c.enabled() && client.equals(c.value())))
        throw invalid("请选择已发布且启用的所属客户端");
      if (groups.containsKey(id)) throw invalid("菜单分组标识重复");
      if (!names.computeIfAbsent(client, key -> new TreeSet<>(String.CASE_INSENSITIVE_ORDER)).add(name.strip()))
        throw invalid("同一客户端的分组名称不能重复");
      groups.put(id, new Group(id, client, name.strip(), order.intValue()));
    }
    return groups;
  }

  static void validate(List<Map<String, Object>> items, Map<String, Group> groups) {
    for (var item : items) {
      Object id = item.get("groupId");
      if (id == null) continue;
      Group group = groups.get(id);
      if (group == null) throw invalid("请先移出分组中的菜单");
      if (!group.clientCode().equals(item.get("clientCode"))) throw invalid("菜单和分组必须属于同一客户端");
    }
  }

  static void store(JpaQueries db, Map<String, Group> before, Map<String, Group> next) {
    for (String id : before.keySet())
      if (!next.containsKey(id)) db.update("delete from summer_menu_group where group_id=?", id);
    for (var group : next.values()) {
      if (group.equals(before.get(group.groupId()))) continue;
      db.update("""
          insert into summer_menu_group(group_id,client_code,name,sort_order) values(?,?,?,?)
          on duplicate key update client_code=values(client_code),name=values(name),sort_order=values(sort_order)
          """, group.groupId(), group.clientCode(), group.name(), group.sortOrder());
    }
  }

  private static SummerException invalid(String message) {
    return SummerException.withMessage(PermissionReturnCode.INVALID, message);
  }
}
