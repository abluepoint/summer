import type { VisibleMenuItem } from './api';
import type { IRoute } from '@/routes';

const platformPages = new Set(['roles', 'permissions', 'menu-manifest']);
const platformAliases = new Set(
  Array.from(platformPages, (id) => 'platform/' + id)
);
export const personalUserPages = new Set([
  'personal-center',
  'family/information',
  'personal-devices',
  'personal-sessions',
  'page-settings',
]);
export const managedUserPages = new Set([...Array.from(personalUserPages), 'auth-users']);

const platformDictionaryPages = [
  'dictionary/manage',
  'dictionary/groups',
  'dictionary/divisions',
];
const connectionPages = ['connection-servers', 'connection-clients'];

export const platformManagementPaths = [
  ...Array.from(managedUserPages, (id) => '/' + id),
  '/personal-center/settings',
  '/system-messages',
  '/system-message-admin',
  '/interface-resources',
  '/system-parameters',
  '/system-settings',
  '/plugins',
  '/plugin-data-sources',
  '/tasks',
  '/mail-accounts',
  '/mail-templates',
  '/mail-send-records',
  '/login-logs',
  ...connectionPages.map((id) => '/' + id),
  ...platformDictionaryPages.map((id) => '/' + id),
];

// These routes can open in a tenant shell using an independent platform menu grant.
// Tenant business routes (including statistics under Dashboard) keep tenant qualification.
const sharedPlatformPages = new Set([
  ...Array.from(managedUserPages),
  'system-messages',
  'system-message-admin',
  'oauth-clients',
  'interface-resources',
  'system-parameters',
  'system-settings',
  'plugins',
  'plugin-data-sources',
  'tasks',
  'mail-accounts',
  'mail-templates',
  'mail-send-records',
  'login-logs',
  ...connectionPages,
  'platform/administrators',
  'platform/organization',
  'platform/enterprise-information',
  'platform/family-information',
  'platform/family-user-groups',
  'platform/family-roles',
  'platform/file-repositories',
  'platform/file-storage-policies',
  'platform/user-groups',
  'platform/personal-user-groups',
  'platform/personal-roles',
  'platform/files',
  ...platformDictionaryPages,
  'welcome',
  'dashboard/workplace',
  'dashboard/monitor',
  'visualization/data-analysis',
  'visualization/multi-dimension-data-analysis',
  'list/search-table',
  'list/card',
  'form/group',
  'form/step',
  'profile/basic',
  'result/success',
  'result/error',
  'exception/403',
  'exception/404',
  'exception/500',
  'user/info',
  'user/setting',
]);

/** Map authorized menu identities to their local page destinations. Catalog metadata stays intact. */
export function managementNavigation(
  items: VisibleMenuItem[],
  domain: 'PLATFORM' | 'TENANT',
  clientCode: string,
  businessClientCode?: string
): VisibleMenuItem[] {
  const byId = new Map(items.map((item) => [item.menuId, item]));
  const destination = (id: string) =>
    domain === 'PLATFORM' && platformPages.has(id) ? 'platform/' + id : id;
  const included = (item: VisibleMenuItem) =>
    ((item.clientCode || 'web') === clientCode ||
      (!!businessClientCode && item.clientCode === businessClientCode)) &&
    (!item.pluginPage || item.pluginPage.domain === domain) &&
    (domain !== 'PLATFORM' || ![
      'family/members',
      'enterprise/information', 'enterprise/users', 'enterprise/user-groups',
      'agent-management-directory', 'agent-management', 'agent-execution', 'organization',
    ].includes(item.menuId)) &&
    (!platformAliases.has(item.menuId) ||
      (domain === 'PLATFORM' && item.menuId === 'platform/roles')) &&
    (domain === 'PLATFORM' ||
      (!platformDictionaryPages.includes(item.menuId) &&
        ![
          'permissions',
          'menu-manifest',
          'auth-users',
          'system-messages',
          'system-message-admin',
          'personal-devices',
          'personal-sessions',
          'page-settings',
          'system-parameters',
          'system-settings',
          'plugins',
          'plugin-management',
          'plugin-data-sources',
          'tasks',
          'mail-management',
          'mail-accounts',
          'mail-templates',
          'mail-send-records',
          'log-management',
          'login-logs',
          'network-connections',
          ...connectionPages,
          'platform/administrators',
          'platform/organization',
          'platform/enterprise-information',
          'platform/family-information',
          'platform/family-user-groups',
          'platform/family-roles',
          'platform/file-repositories',
          'platform/file-storage-policies',
          'platform/user-groups',
          'platform/personal-user-groups',
          'platform/personal-roles',
          'platform/files',
        ].includes(item.menuId)));
  return items.filter(included).map((item) => {
    let parent = item.parentMenuId;
    const seen = new Set<string>();
    while (parent && !seen.has(parent)) {
      seen.add(parent);
      const ancestor = byId.get(parent);
      if (!ancestor?.enabled || included(ancestor)) break;
      parent = ancestor.parentMenuId;
    }
    const id = destination(item.menuId);
    return {
      ...item,
      ...(businessClientCode && item.clientCode
        ? {
            navigationArea: item.clientCode === businessClientCode
              ? 'BUSINESS' as const : 'SETTINGS' as const,
            group: item.group ?? null,
          }
        : {}),
      menuId: id,
      path: '/' + id,
      parentMenuId: parent ? destination(parent) : undefined,
    };
  });
}

// Add independently authorized platform destinations and their directory ancestry in a tenant shell.
// Sharing a directory across domains must never make its page available in the tenant.
export function withPlatformEntries(
  tenant: VisibleMenuItem[],
  platform: VisibleMenuItem[],
  onlyPages?: ReadonlySet<string>
) {
  const result = new Map(tenant.map((item) => [item.menuId, item]));
  const byId = new Map(platform.map((item) => [item.menuId, item]));
  // A platform grant on the workspace directory opts into its individually granted
  // pages. Ancestor-only visibility does not qualify the directory or any child.
  const workspace = byId.get('platform-workspace');
  const inGrantedWorkspace = (item: VisibleMenuItem) => {
    if (
      !workspace?.enabled ||
      workspace.navOnly ||
      workspace.pageEligible !== true
    )
      return false;
    let parent = item.parentMenuId;
    const visited = new Set<string>();
    while (parent && !visited.has(parent)) {
      if (parent === workspace.menuId) return true;
      visited.add(parent);
      parent = byId.get(parent)?.parentMenuId;
    }
    return false;
  };
  for (const page of platform) {
    const included = onlyPages
      ? onlyPages.has(page.menuId)
      : page.pluginPage?.domain === 'PLATFORM' ||
        platformAliases.has(page.menuId) ||
        sharedPlatformPages.has(page.menuId) ||
        inGrantedWorkspace(page);
    if (
      !included ||
      page.navOnly ||
      page.pageEligible === false
    )
      continue;
    if (result.get(page.menuId)?.pageEligible === true) continue;
    result.set(page.menuId, page);
    let parent = page.parentMenuId;
    while (parent && !result.has(parent)) {
      const ancestor = byId.get(parent);
      if (!ancestor) break;
      result.set(parent, {
        ...ancestor,
        navOnly: true,
        pageEligible: false,
        actions: [],
      });
      parent = ancestor.parentMenuId;
    }
  }
  return Array.from(result.values());
}

export function menuTrail(routes: IRoute[], key?: string): IRoute[] {
  if (!key) return [];
  for (const route of routes) {
    if (route.ignore) continue;
    if (route.key === key) return [route];
    const nested = menuTrail(route.children || [], key);
    if (nested.length) return [route, ...nested];
  }
  return [];
}

export function menuAncestorKeys(routes: IRoute[], key: string): string[] {
  return menuTrail(routes, key).slice(0, -1).map((route) => route.key);
}
