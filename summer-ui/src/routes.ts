import { AuthParams } from '@/utils/authentication';
import { useMemo } from 'react';
import { createMenuManifest, MenuGroup, NavigationArea } from '@/menu/manifest';
import { resolveMenuRoutes, useMenuItems } from '@/menu/access';

export type IRoute = AuthParams & {
  name: string;
  key: string;
  // Local group routes must not prefix-match disabled descendants.
  exact?: boolean;
  navOnly?: boolean;
  // A business directory can open its pages in the desktop side menu.
  businessSidebar?: boolean;
  plugin?: boolean;
  navigationAlias?: boolean;
  navigationArea?: NavigationArea;
  clientCode?: string;
  group?: MenuGroup | null;
  sortOrder?: number;
  iconKey?: string;
  capabilityCode?: string;
  // 当前页是否展示面包屑
  breadcrumb?: boolean;
  children?: IRoute[];
  // 当前路由是否渲染菜单项，为 true 的话不会在菜单中显示，但可通过路由地址访问。
  ignore?: boolean;
};

const officialExampleRoutes: IRoute[] = [
  {
    name: 'menu.welcome',
    key: 'welcome',
  },
  {
    name: 'menu.dashboard',
    key: 'dashboard',
    children: [
      {
        name: 'menu.dashboard.workplace',
        key: 'dashboard/workplace',
      },
      {
        name: 'menu.dashboard.monitor',
        key: 'dashboard/monitor',
        requiredPermissions: [
          { resource: 'menu.dashboard.monitor', actions: ['write'] },
        ],
      },
      {
        name: 'menu.statistics',
        key: 'statistics',
        capabilityCode: 'enterprise.statistics.read',
      },
    ],
  },
  {
    name: 'menu.visualization',
    key: 'visualization',
    children: [
      {
        name: 'menu.visualization.dataAnalysis',
        key: 'visualization/data-analysis',
        requiredPermissions: [
          { resource: 'menu.visualization.dataAnalysis', actions: ['read'] },
        ],
      },
      {
        name: 'menu.visualization.multiDimensionDataAnalysis',
        key: 'visualization/multi-dimension-data-analysis',
        requiredPermissions: [
          {
            resource: 'menu.visualization.dataAnalysis',
            actions: ['read', 'write'],
          },
          {
            resource: 'menu.visualization.multiDimensionDataAnalysis',
            actions: ['write'],
          },
        ],
        oneOfPerm: true,
      },
    ],
  },
  {
    name: 'menu.list',
    key: 'list',
    children: [
      {
        name: 'menu.list.searchTable',
        key: 'list/search-table',
      },
      {
        name: 'menu.list.cardList',
        key: 'list/card',
      },
    ],
  },
  {
    name: 'menu.form',
    key: 'form',
    children: [
      {
        name: 'menu.form.group',
        key: 'form/group',
        requiredPermissions: [
          { resource: 'menu.form.group', actions: ['read', 'write'] },
        ],
      },
      {
        name: 'menu.form.step',
        key: 'form/step',
        requiredPermissions: [
          { resource: 'menu.form.step', actions: ['read'] },
        ],
      },
    ],
  },
  {
    name: 'menu.profile',
    key: 'profile',
    children: [
      {
        name: 'menu.profile.basic',
        key: 'profile/basic',
      },
    ],
  },

  {
    name: 'menu.result',
    key: 'result',
    children: [
      {
        name: 'menu.result.success',
        key: 'result/success',
        breadcrumb: false,
      },
      {
        name: 'menu.result.error',
        key: 'result/error',
        breadcrumb: false,
      },
    ],
  },
  {
    name: 'menu.exception',
    key: 'exception',
    children: [
      {
        name: 'menu.exception.403',
        key: 'exception/403',
      },
      {
        name: 'menu.exception.404',
        key: 'exception/404',
      },
      {
        name: 'menu.exception.500',
        key: 'exception/500',
      },
    ],
  },
  {
    name: 'menu.user',
    key: 'user',
    children: [
      {
        name: 'menu.user.info',
        key: 'user/info',
      },
      {
        name: 'menu.user.setting',
        key: 'user/setting',
      },
    ],
  },
];

/**
 * Summer-owned navigation stays first. The official routes are kept intact
 * below one menu group, while their public paths remain unchanged so direct
 * links from the upstream baseline continue to work.
 */
export const routes: IRoute[] = [
  {
    name: 'menu.userManagement',
    key: 'user-management',
    iconKey: 'user',
    navOnly: true,
    children: [
      { name: 'menu.user', key: 'personal-center', exact: true },
      { name: 'menu.personalDevices', key: 'personal-devices', exact: true },
      { name: 'menu.personalSessions', key: 'personal-sessions', exact: true },
    ],
  },
  {
    name: '平台管理',
    key: 'platform-management',
    navOnly: true,
    children: [
      {
        name: 'menu.authUsers',
        key: 'auth-users',
        requiredPermissions: [
          { resource: 'enterprise.members', actions: ['read'] },
        ],
        capabilityCode: 'enterprise.members.read',
      },
    ],
  },
  {
    name: '消息管理',
    key: 'message-management',
    navOnly: true,
    children: [
      { name: '系统消息', key: 'system-messages', exact: true },
      { name: '系统消息管理', key: 'system-message-admin', exact: true },
    ],
  },
  {
    name: 'menu.permissions',
    key: 'permissions',
    capabilityCode: 'enterprise.roles.read',
    requiredPermissions: [{ resource: 'enterprise.roles', actions: ['read'] }],
  },
  {
    name: 'menu.applicationAccess',
    key: 'application-access',
    navOnly: true,
    children: [
      {
        name: 'menu.oauthClients',
        key: 'oauth-clients',
        requiredPermissions: [{ resource: 'menu.oauthClients', actions: ['read'] }],
        capabilityCode: 'security.oauth-client.read',
      },
    ],
  },
  {
    name: '智能体',
    key: 'agent-management-directory',
    clientCode: 'web-business',
    navOnly: true,
    businessSidebar: true,
    children: [
      { name: '智能体会话', key: 'agent-execution', clientCode: 'web-business' },
      { name: '运行时管理', key: 'agent-management', clientCode: 'web-business' },
    ],
  },
  {
    name: 'menu.plugins',
    key: 'plugin-management',
    navOnly: true,
    children: [
      {
        name: 'menu.pluginList',
        key: 'plugins',
        requiredPermissions: [{ resource: 'platform.plugins', actions: ['read'] }],
        capabilityCode: 'platform.plugins.read',
      },
      {
        name: 'menu.pluginDataSources',
        key: 'plugin-data-sources',
        requiredPermissions: [{ resource: 'platform.plugins', actions: ['read'] }],
        capabilityCode: 'platform.plugins.read',
      },
    ],
  },
  {
    name: 'menu.sessions',
    key: 'sessions',
    requiredPermissions: [{ resource: 'menu.sessions', actions: ['read'] }],
    capabilityCode: 'platform.capabilities.read',
  },
  {
    name: 'menu.securityKeys',
    key: 'security-keys',
    requiredPermissions: [{ resource: 'menu.securityKeys', actions: ['read'] }],
  },
  {
    name: 'menu.interfaceResources',
    key: 'interface-resources',
    requiredPermissions: [
      { resource: 'platform.interface-resources', actions: ['read'] },
    ],
    capabilityCode: 'platform.interface-resources.read',
  },
  {
    name: 'menu.audit',
    key: 'audit',
    requiredPermissions: [{ resource: 'enterprise.audit', actions: ['read'] }],
    capabilityCode: 'enterprise.audit.read',
  },
  {
    name: '家庭管理',
    key: 'family-management',
    children: [
      { name: '家庭成员', key: 'family/members' },
      { name: '家庭信息', key: 'family/information' },
    ],
  },
  {
    name: '企业管理',
    key: 'enterprise-management',
    children: [
      { name: '企业信息管理', key: 'enterprise/information' },
      {
        name: '成员管理',
        key: 'enterprise/users',
        capabilityCode: 'enterprise.members.read',
        requiredPermissions: [{ resource: 'enterprise.members', actions: ['read'] }],
      },
      {
        name: 'menu.organization',
        key: 'organization',
        requiredPermissions: [
          { resource: 'enterprise.organization', actions: ['read'] },
        ],
        capabilityCode: 'enterprise.organization.read',
      },
      {
        name: '用户组管理',
        key: 'enterprise/user-groups',
        capabilityCode: 'enterprise.roles.read',
        requiredPermissions: [{ resource: 'enterprise.roles', actions: ['read'] }],
      },
      {
        name: 'menu.roles',
        key: 'roles',
        requiredPermissions: [{ resource: 'enterprise.roles', actions: ['read'] }],
        capabilityCode: 'enterprise.roles.read',
      },
    ],
  },
  {
    name: 'menu.tasks',
    key: 'tasks',
    requiredPermissions: [{ resource: 'platform.tasks', actions: ['read'] }],
    capabilityCode: 'platform.tasks.read',
  },
  {
    name: 'menu.messages',
    key: 'messages',
    requiredPermissions: [
      { resource: 'enterprise.messages', actions: ['read'] },
    ],
    capabilityCode: 'enterprise.messages.read',
  },
  {
    name: 'menu.menuManifest',
    key: 'menu-manifest',
    requiredPermissions: [{ resource: 'menu.menuManifest', actions: ['read'] }],
  },
  {
    name: 'menu.dictionary',
    key: 'dictionary',
    children: [
      {
        name: '字典管理',
        key: 'dictionary/manage',
        capabilityCode: 'platform.dictionary.read',
        requiredPermissions: [
          { resource: 'platform.dictionary', actions: ['read'] },
        ],
      },
      {
        name: 'menu.dictionary.groups',
        key: 'dictionary/groups',
        capabilityCode: 'platform.dictionary.read',
        requiredPermissions: [
          { resource: 'platform.dictionary', actions: ['read'] },
        ],
      },
      {
        name: '省市区管理',
        key: 'dictionary/divisions',
        capabilityCode: 'platform.dictionary.read',
        requiredPermissions: [
          { resource: 'platform.dictionary', actions: ['read'] },
        ],
      },
    ],
  },
  {
    name: 'menu.systemManagement',
    key: 'system-management',
    children: [
      {
        name: 'menu.systemParameters',
        key: 'system-parameters',
        requiredPermissions: [
          { resource: 'menu.systemParameters', actions: ['read'] },
        ],
      },
      {
        name: 'menu.systemSettings',
        key: 'system-settings',
        requiredPermissions: [
          { resource: 'menu.systemSettings', actions: ['read'] },
        ],
      },
      { name: 'settings.title', key: 'page-settings', exact: true },
      {
        name: 'menu.networkConnections',
        key: 'network-connections',
        children: [
          {
            name: 'menu.connectionServers',
            key: 'connection-servers',
            requiredPermissions: [
              { resource: 'menu.connectionServers', actions: ['read'] },
            ],
          },
          {
            name: 'menu.connectionClients',
            key: 'connection-clients',
            requiredPermissions: [
              { resource: 'menu.connectionClients', actions: ['read'] },
            ],
          },
        ],
      },
      {
        name: 'menu.mailManagement',
        key: 'mail-management',
        children: [
          {
            name: 'menu.mailAccounts',
            key: 'mail-accounts',
            requiredPermissions: [
              { resource: 'menu.mailAccounts', actions: ['read'] },
            ],
          },
          {
            name: 'menu.mailTemplates',
            key: 'mail-templates',
            requiredPermissions: [
              { resource: 'menu.mailTemplates', actions: ['read'] },
            ],
          },
          {
            name: 'menu.mailSendRecords',
            key: 'mail-send-records',
            requiredPermissions: [
              { resource: 'menu.mailSendRecords', actions: ['read'] },
            ],
          },
        ],
      },
      {
        name: 'menu.logManagement',
        key: 'log-management',
        children: [
          {
            name: 'menu.loginLogs',
            key: 'login-logs',
            requiredPermissions: [
              { resource: 'menu.loginLogs', actions: ['read'] },
            ],
          },
        ],
      },
    ],
  },
  {
    name: 'menu.diagnostics',
    key: 'diagnostics',
    children: [
      {
        name: 'menu.diagnostics.redis',
        key: 'diagnostics/redis',
        capabilityCode: 'platform.capabilities.read',
        requiredPermissions: [
          { resource: 'platform.capabilities', actions: ['read'] },
        ],
      },
      {
        name: 'menu.diagnostics.runtime',
        key: 'diagnostics/runtime',
        capabilityCode: 'platform.capabilities.read',
        requiredPermissions: [
          { resource: 'platform.capabilities', actions: ['read'] },
        ],
      },
      {
        name: 'menu.diagnostics.release',
        key: 'diagnostics/release',
        capabilityCode: 'internal.release.read',
        requiredPermissions: [
          { resource: 'internal.release', actions: ['read'] },
        ],
      },
      {
        name: 'menu.diagnostics.resilience',
        key: 'diagnostics/resilience',
        requiredPermissions: [
          { resource: 'menu.diagnostics.resilience', actions: ['read'] },
        ],
      },
    ],
  },
  {
    name: 'menu.customer',
    key: 'customer',
    children: [
      {
        name: 'menu.customer.drawer',
        key: 'customer/drawer',
      },
      {
        name: 'menu.customer.modal',
        key: 'customer/modal',
      },
      {
        name: 'menu.customer.page',
        key: 'customer/page',
      },
    ],
  },
  {
    name: 'customer.detail',
    key: 'customer/detail',
    ignore: true,
    breadcrumb: false,
  },
  {
    name: 'menu.oauth2Callback',
    key: 'oauth2/callback',
    ignore: true,
    breadcrumb: false,
  },
  {
    name: 'menu.arcoExamples',
    key: 'arco-examples',
    children: officialExampleRoutes,
  },
  { name: '权限管理', key: 'platform/permissions', navigationAlias: true },
  {
    name: '平台管理员管理',
    key: 'platform/administrators',
    navigationAlias: true,
  },
  {
    name: '平台组织机构管理',
    key: 'platform/organization',
    navigationAlias: true,
  },
  { name: '个人用户组管理', key: 'platform/personal-user-groups', navigationAlias: true },
  { name: '个人角色管理', key: 'platform/personal-roles', navigationAlias: true },
  { name: '平台用户组管理', key: 'platform/user-groups', navigationAlias: true },
  { name: '文件管理器', key: 'platform/files', navigationAlias: true },
  { name: '平台家庭管理', key: 'platform/family-information', navigationAlias: true },
  { name: '家庭用户组管理', key: 'platform/family-user-groups', navigationAlias: true },
  { name: '家庭角色管理', key: 'platform/family-roles', navigationAlias: true },
  { name: '平台企业管理', key: 'platform/enterprise-information', navigationAlias: true },
  { name: '文件存储库', key: 'platform/file-repositories', navigationAlias: true },
  {
    name: '文件存储策略',
    key: 'platform/file-storage-policies',
    navigationAlias: true,
  },
  { name: '平台角色管理', key: 'platform/roles', navigationAlias: true },
  { name: '菜单管理', key: 'platform/menu-manifest', navigationAlias: true },
];

export const menuManifest = createMenuManifest(routes);

export const getName = (path: string, routes) => {
  return routes.find((item) => {
    const itemPath = `/${item.key}`;
    if (path === itemPath) {
      return item.name;
    } else if (item.children) {
      return getName(path, item.children);
    }
  });
};

export const generatePermission = (role: string) => {
  const actions = role === 'admin' ? ['*'] : ['read'];
  const result = {};
  const visit = (items: IRoute[]) => {
    items.forEach((item) => {
      if (item.children?.length) {
        visit(item.children);
      } else {
        result[item.name] = actions;
      }
    });
  };
  visit(routes);
  return result;
};

const useRoute = (): IRoute[] => {
  const menuItems = useMenuItems();
  return useMemo(() => {
    const pluginRoutes: IRoute[] = [];
    for (const item of menuItems) {
      const page = item.pluginPage;
      if (!page || !item.enabled || item.navOnly || !item.pageEligible ||
        !/^[a-z][a-z0-9-]{2,119}$/.test(page.pluginId) ||
        !/^[a-zA-Z][a-zA-Z0-9_-]{0,79}$/.test(page.pageId) ||
        !/^[0-9a-f-]{36}$/.test(page.installId) || !Number.isSafeInteger(page.revision) ||
        item.menuId !== 'plugins/' + page.pluginId + '/' + page.pageId ||
        item.path !== '/' + item.menuId) continue;
      pluginRoutes.push({ key: item.menuId, name: item.titleKey, plugin: true, exact: true });
    }
    return resolveMenuRoutes([...routes, ...pluginRoutes], menuItems);
  }, [menuItems]);
};

export default useRoute;
