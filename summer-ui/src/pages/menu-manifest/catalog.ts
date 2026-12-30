import { orderedMenuItems } from '@/menu/access';
import type { VisibleMenuItem } from '@/menu/api';
import { businessMenuClientCode, menuClientCode } from '@/menu/client';
import type { MenuGroup } from '@/menu/manifest';
import { groupMenuRoots } from '@/menu/navigationAreas';
import { menuTree } from '@/menu/tree';

export type CatalogRow = {
  key: string;
  item?: VisibleMenuItem;
  heading?: MenuGroup;
  children?: CatalogRow[];
};

const headingKey = (id: string) => '@' + id;

// New branches start open even if a move kept the total row count unchanged.
// Existing branches remain under the user's control across saves and filters.
export function expandedMenuKeys(rows: CatalogRow[], collapsed: Set<string>) {
  const result: string[] = [];
  function visit(row: CatalogRow) {
    if (!row.children?.length) return;
    if (!collapsed.has(row.key)) result.push(row.key);
    row.children.forEach(visit);
  }
  rows.forEach(visit);
  return result;
}

export function revealMenu(
  items: VisibleMenuItem[],
  id: string,
  collapsed: Set<string>
) {
  if (!collapsed.size) return collapsed;
  const next = new Set(collapsed);
  const byId = new Map(items.map((item) => [item.menuId, item]));
  let item = byId.get(id);
  const visited = new Set<string>();
  while (item && !visited.has(item.menuId)) {
    visited.add(item.menuId);
    if (item.groupId) next.delete(headingKey(item.groupId));
    if (item.parentMenuId) next.delete(item.parentMenuId);
    item = byId.get(item.parentMenuId);
  }
  return next;
}

// Filter only the display tree. A save always uses the complete original
// manifest, including other clients and disabled or currently hidden items.
export function menuCatalog(
  items: VisibleMenuItem[],
  groups: MenuGroup[],
  client?: string
) {
  const clients = new Set([
    ...items.map((item) => item.clientCode || menuClientCode),
    ...groups.map((group) => group.clientCode),
  ]);
  const rows: CatalogRow[] = [];
  const codes = client
    ? [client]
    : Array.from(clients).sort(
        (a, b) =>
          Number(b === businessMenuClientCode) -
          Number(a === businessMenuClientCode)
      );
  for (const code of codes) {
    const headings = groups.filter((group) => group.clientCode === code);
    const byId = new Map(headings.map((group) => [group.groupId, group]));
    const filtered = items.filter(
      (item) => (item.clientCode || menuClientCode) === code
    );
    const roots = menuTree(
      orderedMenuItems(filtered).map((item) => ({
        key: item.menuId,
        menuId: item.menuId,
        parentMenuId: item.parentMenuId,
        item,
        group: byId.get(item.groupId),
      }))
    );
    const placed = groupMenuRoots(roots, headings);
    const entries: CatalogRow[] = placed.groups.map(({ group, items }) => ({
      key: headingKey(group.groupId),
      heading: group,
      children: items.length ? items : undefined,
    }));
    entries.push(...placed.ungrouped);
    if (code === businessMenuClientCode)
      entries.sort(
        (a, b) =>
          (a.heading || a.item).sortOrder - (b.heading || b.item).sortOrder
      );
    rows.push(...entries);
  }
  return rows;
}
