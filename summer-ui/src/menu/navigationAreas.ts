import type { IRoute } from '@/routes';
import type { MenuGroup } from './manifest';
import { personalUserPages } from './managementNavigation';

export type BusinessMenu = {
  root: IRoute;
  pages: IRoute[];
  grouped?: boolean;
};

// Older servers have no group metadata. Explicitly ungrouped entries from the
// current catalog must not be moved back into a built-in heading.
const categories = [
  {
    name: 'layout.accounts',
    keys: ['user-management', 'family-management', 'enterprise-management'],
  },
  {
    name: 'layout.services',
    keys: [
      'application-access',
      'agent-management-directory',
      'agent-management',
      'message-management',
      'platform-management-files',
    ],
  },
  {
    name: 'layout.platform',
    keys: [
      'platform-management',
      'access-control',
      'dictionary',
      'system-management',
      'plugins',
      'plugin-management',
      'plugin-data-sources',
      'tasks',
    ],
  },
];
const section = new Map<string, number>();
categories.forEach(({ keys }, index) =>
  keys.forEach((key) => section.set(key, index))
);

export function groupMenuRoots<T extends { group?: MenuGroup | null }>(
  roots: T[],
  allGroups: MenuGroup[] = []
) {
  const entries = new Map<string, { group: MenuGroup; items: T[] }>();
  const ungrouped: T[] = [];
  for (const group of allGroups)
    entries.set(group.groupId, { group, items: [] });
  for (const item of roots) {
    const group = item.group;
    if (!group) {
      ungrouped.push(item);
      continue;
    }
    const entry = entries.get(group.groupId) || { group, items: [] };
    entry.items.push(item);
    entries.set(group.groupId, entry);
  }
  const groups = Array.from(entries.values()).sort(
    (a, b) =>
      a.group.sortOrder - b.group.sortOrder ||
      a.group.groupId.localeCompare(b.group.groupId)
  );
  return { groups, ungrouped };
}

// The shell receives only authorized routes and also excludes branches with
// no locally resolvable page. Group captions cannot make a route accessible.
function navigationSections(routes: IRoute[], available: Set<string>) {
  const settings: IRoute[] = [];
  const business: IRoute[] = [];
  const settingsKeys = new Set<string>();
  const businessKeys = new Set<string>();
  function visit(route: IRoute, parent?: IRoute[], parentBusiness = false) {
    if (route.ignore) return;
    const area = route.navigationArea;
    const inBusiness =
      area === 'BUSINESS' || (parentBusiness && area !== 'SETTINGS');
    const children: IRoute[] = [];
    route.children?.forEach((child) => visit(child, children, inBusiness));
    const page = !route.navOnly && available.has(route.key);
    if (!page && !children.length) return;
    if (page) (inBusiness ? businessKeys : settingsKeys).add(route.key);
    const target =
      parent && parentBusiness === inBusiness
        ? parent
        : inBusiness
        ? business
        : settings;
    // Compatibility for older catalogs. Explicitly retained custom folders
    // in a client-based catalog remain visible in both the editor and sidebar.
    const directRuntime =
      !inBusiness &&
      route.group === undefined &&
      route.key === 'agent-management-directory' &&
      !page &&
      children.length === 1 &&
      children[0].key === 'agent-management';
    target.push(
      directRuntime
        ? { ...children[0], sortOrder: route.sortOrder }
        : { ...route, children: children.length ? children : undefined }
    );
  }
  routes.forEach((route) => visit(route));
  const groups: { key: string; name: string; items: IRoute[] }[] = [];
  if (settings.some((item) => item.group !== undefined)) {
    const placed = groupMenuRoots(settings);
    for (const { group, items } of placed.groups) {
      groups.push({ key: group.groupId, name: group.name, items });
    }
    if (placed.ungrouped.length)
      groups.push({ key: '', name: '', items: placed.ungrouped });
  } else {
    for (const { name } of categories)
      groups.push({ key: name, name, items: [] });
    for (const item of settings) {
      const index = section.get(item.key) ?? (item.plugin ? 1 : 2);
      groups[index].items.push(item);
    }
  }
  return {
    business,
    businessKeys,
    settingsKeys,
    settings,
    groups: groups.filter(({ items }) => items.length),
  };
}

export function navigationAreas(routes: IRoute[], available: Set<string>) {
  const { business, settings, groups, settingsKeys, businessKeys } =
    navigationSections(routes, available);
  function pagesIn(items: IRoute[]) {
    const pages: IRoute[] = [];
    function collect(route: IRoute) {
      if (businessKeys.has(route.key)) pages.push(route);
      route.children?.forEach(collect);
    }
    items.forEach(collect);
    return pages;
  }
  const { groups: businessGroups, ungrouped } = groupMenuRoots(business);
  const top: BusinessMenu[] = [];
  for (const { group, items } of businessGroups) {
    top.push({
      root: {
        key: '@' + group.groupId,
        name: group.name,
        sortOrder: group.sortOrder,
        navOnly: true,
        iconKey: 'none',
      },
      pages: pagesIn(items),
      grouped: true,
    });
  }
  // As in menu management, a group precedes an ungrouped page at the same position.
  for (const root of ungrouped) top.push({ root, pages: pagesIn([root]) });
  top.sort((a, b) => (a.root.sortOrder || 0) - (b.root.sortOrder || 0));
  const firstSetting = settingsKeys.has('page-settings')
    ? 'page-settings'
    : settingsKeys.values().next().value || '';
  const defaultRoute = businessKeys.has('agent-execution')
    ? 'agent-execution'
    : top[0]?.pages[0].key ||
      Array.from(settingsKeys).find((key) => !personalUserPages.has(key)) ||
      firstSetting;
  return {
    business: top,
    businessKeys,
    settings,
    settingsKeys,
    groups,
    firstSetting,
    defaultRoute,
  };
}

export function settingsDestination(
  storageKey: string,
  keys: Set<string>,
  fallback: string
) {
  try {
    const saved = storageKey && localStorage.getItem(storageKey);
    if (saved && keys.has(saved)) return saved;
  } catch {
    // Browsers can disable storage. Only use currently available pages.
  }
  return fallback;
}
