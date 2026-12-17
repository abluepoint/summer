import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';
import ts from 'typescript';
function module(path, deps = {}) {
  const exports = {};
  vm.runInNewContext(
    ts.transpileModule(
      fs.readFileSync(new URL(path, import.meta.url), 'utf8'),
      {
        compilerOptions: {
          module: ts.ModuleKind.CommonJS,
          target: ts.ScriptTarget.ES2020,
        },
      }
    ).outputText,
    {
      exports,
      require(name) {
        assert.ok(name in deps, name);
        return deps[name];
      },
    }
  );
  return exports;
}
const mapping = module('../src/menu/managementNavigation.ts');
const row = (menuId, extra = {}) => ({
  menuId,
  path: '/' + menuId,
  titleKey: menuId,
  sortOrder: 1,
  enabled: true,
  pageEligible: true,
  navOnly: false,
  actions: [],
  version: 1,
  ...extra,
});
function fixture({
  tenant = [row('roles')],
  platform = [row('roles')],
  denied = false,
  clientCode = 'web',
} = {}) {
  const calls = [];
  const api = module('../src/menu/api.ts', {
    './managementNavigation': mapping,
    './client': {menuClientCode: clientCode},
    '@/utils/apiRequest': {
      apiRequest: async (call) => (await call()).data,
    },
    axios: {
      default: {
        isAxiosError: () => false,
        get: async (path, config) => {
          assert.equal(config.params.clientCode, clientCode);
          calls.push(path);
          const isPlatform = path.includes('/platform/');
          if (isPlatform && denied) throw Error('denied');
          return {
            status: 200,
            data: {
              engineMode: 'MANAGED',
              manifestVersion: 6,
              items: isPlatform ? platform : tenant,
            },
          };
        },
      },
    },
  });
  return { api, calls };
}
const plain = (x) => JSON.parse(JSON.stringify(x));
test('personal devices and sessions follow independent platform grants under User management', async () => {
  const folder = row('user-management', { navOnly: true, pageEligible: false });
  const sessions = row('personal-sessions', { parentMenuId: folder.menuId });
  const devices = row('personal-devices', { parentMenuId: folder.menuId });
  const { api } = fixture({ tenant: [], platform: [folder, devices, sessions] });
  const granted = await api.getVisibleMenuManifest('tenant');
  assert.deepEqual(
    Object.fromEntries(granted.items.map((item) => [item.menuId, item.parentMenuId])),
    {
      'user-management': undefined,
      'personal-devices': 'user-management',
      'personal-sessions': 'user-management',
    }
  );
  const onlySessions = fixture({ tenant: [folder, devices], platform: [folder, sessions] });
  assert.ok(!(await onlySessions.api.getVisibleMenuManifest('tenant')).items.some(
    (item) => item.menuId === 'personal-devices'
  ));
  const denied = fixture({ tenant: [folder, devices, sessions], denied: true });
  const noGrant = await denied.api.getVisibleMenuManifest('tenant');
  assert.ok(!noGrant.items.some((item) => mapping.personalUserPages.has(item.menuId)));
});

test('one identity can reach distinct platform and tenant entries from independently qualified grants', async () => {
  const { api, calls } = fixture();
  const view = await api.getVisibleMenuManifest('tenant/a');
  assert.deepEqual(
    plain(view.items.map((x) => [x.menuId, x.path, x.titleKey])),
    [
      ['roles', '/roles', 'roles'],
      ['platform/roles', '/platform/roles', 'roles'],
    ]
  );
  assert.deepEqual(calls, [
    '/api/v1/enterprises/tenant%2Fa/authorization/navigation',
    '/api/v1/platform/authorization/navigation',
  ]);
});
test('tenant grant cannot create platform entry when platform authorization fails', async () => {
  const { api } = fixture({
    tenant: [
      row('roles'),
      row('platform/permissions'),
      row('platform/enterprise-information'),
    ],
    denied: true,
  });
  const view = await api.getVisibleMenuManifest('tenant-a');
  assert.deepEqual(plain(view.items.map((x) => x.menuId)), ['roles']);
});
test('platform grants never create tenant entry or inherit enterprise qualification', async () => {
  const { api } = fixture({
    platform: [
      row('roles', { navOnly: true, pageEligible: false }),
      row('permissions'),
      row('enterprise/information'),
    ],
  });
  const view = await api.getManagedMenuManifest();
  assert.deepEqual(plain(view.items.map((x) => x.menuId)), [
    'platform/roles',
    'platform/permissions',
  ]);
  assert.equal(view.items[0].pageEligible, false);
  assert.equal(view.items[0].navOnly, true);
});
test('platform revocation clears old platform entry on the next navigation read', async () => {
  let allowed = true;
  const platform = [row('roles')];
  const { api } = fixture({ platform });
  assert.equal((await api.getVisibleMenuManifest('tenant-a')).items.length, 2);
  platform.length = 0;
  assert.deepEqual(
    plain(
      (await api.getVisibleMenuManifest('tenant-a')).items.map((x) => x.menuId)
    ),
    ['roles']
  );
});
test('disabled entries and parent relationships retain their access semantics', () => {
  const result = mapping.managementNavigation(
    [row('roles', { enabled: false }), row('child', { parentMenuId: 'roles' })],
    'PLATFORM', 'web'
  );
  assert.equal(result[0].enabled, false);
  assert.equal(result[1].parentMenuId, 'platform/roles');
});

const route = (key, extra = {}) => ({ key, name: key, exact: true, ...extra });
const flatten = (routes) =>
  routes.flatMap((item) => [item, ...flatten(item.children || [])]);
test('platform entries carry their published ancestors into a tenant shell as directories', async () => {
  const {api} = fixture({tenant:[], platform:[
    row('folder'), row('platform-only-unrelated'), row('permissions',{parentMenuId:'folder',titleKey:'自定义权限'}),
  ]});
  const view = await api.getVisibleMenuManifest('tenant-a');
  assert.deepEqual(plain(view.items.map(x=>x.menuId).sort()), ['folder','platform/permissions']);
  const parent = view.items.find(x=>x.menuId==='folder');
  assert.equal(parent.pageEligible,false);
  assert.equal(parent.navOnly,true);
  assert.equal(view.items[0].parentMenuId,'folder');
  assert.equal(view.items[0].titleKey,'自定义权限');
});

test('application management stays available after activating a tenant with a separate platform grant', async () => {
  const platform = [
    row('application-access', { navOnly: true, pageEligible: false }),
    row('oauth-clients', { parentMenuId: 'application-access' }),
  ];
  const granted = await fixture({ tenant: [], platform }).api.getVisibleMenuManifest('tenant-a');
  assert.equal(granted.items.find((item) => item.menuId === 'application-access')?.navOnly, true);
  assert.equal(granted.items.find((item) => item.menuId === 'oauth-clients')?.parentMenuId, 'application-access');
  const denied = await fixture({ tenant: [], denied: true }).api.getVisibleMenuManifest('tenant-a');
  assert.deepEqual(plain(denied.items), []);
});

test('registered pages use catalog-only folders, published sibling order and names', () => {
  const access = module('../src/menu/access.ts', {
    react: {createContext:()=>({})}, '@/auth/interfaceOperations': {},
  });
  const tree = access.resolveMenuRoutes([route('platform/permissions', {children:[route('unpublished-page')]}),route('interface-resources')], [
    row('folder',{titleKey:'业务入口'}), row('platform/permissions',{parentMenuId:'folder',sortOrder:10}),
    row('interface-resources',{parentMenuId:'folder',sortOrder:3}), row('unknown-leaf')
  ]);
  assert.deepEqual(plain(flatten(tree).map(x=>x.key)), ['folder','interface-resources','platform/permissions']);
  assert.equal(tree[0].navOnly,true);
  assert.equal(tree[0].name,'业务入口');
  assert.deepEqual(plain(mapping.menuAncestorKeys(tree,'platform/permissions')),['folder']);
});

test('tenant permission grants never restore a custom permission page or qualify platform management', async () => {
  const { api } = fixture({
    tenant: [
      row('permissions'),
      row('interface-resources', { parentMenuId: 'permissions' }),
    ],
    denied: true,
  });
  const view = await api.getVisibleMenuManifest('tenant-a');
  assert.deepEqual(plain(view.items.map((item) => item.menuId)), [
    'interface-resources',
  ]);
  assert.equal(view.items[0].parentMenuId, undefined);
});

test('retiring the tenant permission entry preserves disabled ancestors of its children', () => {
  const access = module('../src/menu/access.ts', {
    react: { createContext: () => ({}) },
    '@/auth/interfaceOperations': {},
  });
  for (const disabled of ['permissions', 'parent']) {
    const items = mapping.managementNavigation(
      [
        row('parent', { enabled: disabled !== 'parent' }),
        row('permissions', {
          parentMenuId: 'parent',
          enabled: disabled !== 'permissions',
        }),
        row('interface-resources', { parentMenuId: 'permissions' }),
      ],
      'TENANT', 'web'
    );
    const visible = access.resolveMenuRoutes(
      ['parent', 'permissions', 'interface-resources'].map((key) => route(key)),
      items
    );
    assert.equal(
      flatten(visible).some((item) => item.key === 'interface-resources'),
      false
    );
  }
});

test('web navigation uses platform menu management and web client assignments', async () => {
  const { api } = fixture({ tenant: [row('menu-manifest'), row('mobile-page', { clientCode: 'mobile' })],
    platform: [row('menu-manifest', { clientCode: 'web' })] });
  const view = await api.getVisibleMenuManifest('tenant-a');
  assert.deepEqual(plain(view.items.map(item => item.menuId)), ['platform/menu-manifest']);
});

test('a different frontend client requests and renders only that client', async () => {
  const {api} = fixture({clientCode:'tablet', tenant:[row('root'),row('tablet-page',{parentMenuId:'root',clientCode:'tablet'})]});
  const view = await api.getVisibleMenuManifest('tenant-a');
  assert.deepEqual(plain(view.items.map(x=>x.menuId)), ['tablet-page']);
  assert.equal(view.items[0].parentMenuId,undefined);
});

test('published folders place platform roles under platform management and keep tenant roles separate', async () => {
  const folder = 'access-control';
  const platformFolder = 'platform-management';
  const pages = ['interface-resources', 'permissions', 'menu-manifest'];
  const {api} = fixture({tenant: [row('roles'), row('platform/roles')], platform: [
    row(folder, {navOnly:true, pageEligible:false}),
    ...pages.map((id, sortOrder) => row(id, {parentMenuId:folder, sortOrder})),
    row(platformFolder, {titleKey:'平台管理', navOnly:true, pageEligible:false}),
    row('platform/roles', {titleKey:'平台角色管理', parentMenuId:platformFolder}),
  ]});
  const view = await api.getVisibleMenuManifest('tenant-a');
  assert.deepEqual(plain(view.items.filter(x=>x.parentMenuId===folder).map(x=>x.path)), [
    '/interface-resources', '/platform/permissions', '/platform/menu-manifest',
  ]);
  const root = view.items.find(item => item.menuId === platformFolder);
  assert.equal(root.titleKey, '平台管理');
  assert.equal(root.parentMenuId, undefined);
  assert.deepEqual(plain(view.items.filter(item => item.menuId === 'platform/roles')
    .map(item => [item.parentMenuId, item.path, item.titleKey])), [
    [platformFolder, '/platform/roles', '平台角色管理'],
  ]);
  assert.equal(view.items.find(x=>x.menuId==='roles').parentMenuId,undefined);
});

test('platform directories in a tenant shell require a platform grant and keep their platform parent', async () => {
  const ids = ['platform/administrators','platform/organization'];
  const tenant = ids.map(id=>row(id));
  const platform = [row('platform-management',{navOnly:true,pageEligible:false}),
    ...ids.map(id=>row(id,{parentMenuId:'platform-management'}))];
  const visible = await fixture({tenant,platform}).api.getVisibleMenuManifest('tenant-a');
  for (const id of ids)
    assert.equal(visible.items.find(item=>item.menuId===id)?.parentMenuId,'platform-management');
  const denied = await fixture({tenant,denied:true}).api.getVisibleMenuManifest('tenant-a');
  assert.deepEqual(plain(denied.items),[]);
});

test('dictionary management and groups require independent platform menu grants', async () => {
  const ids = ['dictionary/manage', 'dictionary/groups'];
  const tenant = ids.map((id) => row(id));
  const platform = ids.map((id) => row(id, { parentMenuId: 'dictionary' }));
  const { api } = fixture({ tenant, platform: [row('dictionary'), ...platform] });
  const visible = await api.getVisibleMenuManifest('tenant-a');
  for (const id of ids)
    assert.equal(visible.items.find((item) => item.menuId === id)?.parentMenuId, 'dictionary');
  const denied = fixture({ tenant, denied: true });
  assert.deepEqual(plain((await denied.api.getVisibleMenuManifest('tenant-a')).items), []);
});

test('a network connection grant exposes its own page under the shared directory', async () => {
  const directory = { navOnly: true, pageEligible: false };
  for (const role of ['servers', 'clients']) {
    const leaf = 'connection-' + role;
    const other = 'connection-' + (role === 'servers' ? 'clients' : 'servers');
    const { api } = fixture({
      tenant: [row(other, { parentMenuId: 'network-connections' })],
      platform: [
        row('system-management', directory),
        row('network-connections', { ...directory, parentMenuId: 'system-management' }),
        row(leaf, { parentMenuId: 'network-connections' }),
      ],
    });
    const { items } = await api.getVisibleMenuManifest('tenant/a');
    assert.deepEqual(
      plain(items.map(({ menuId, parentMenuId, pageEligible }) => [menuId, parentMenuId, pageEligible])),
      [[leaf, 'network-connections', true],
        ['network-connections', 'system-management', false],
        ['system-management', null, false]]
    );
  }
});

test('family information remains reachable before joining, without exposing the roster', async () => {
  const folder = row('family-management', {navOnly:true, pageEligible:false});
  const info = row('family/information', {parentMenuId:folder.menuId});
  const members = row('family/members', {parentMenuId:folder.menuId});
  const {api} = fixture({tenant:[], platform:[folder, info, members]});
  const view = await api.getVisibleMenuManifest('personal');
  assert.deepEqual(plain(view.items.map(x=>x.menuId).sort()), ['family-management','family/information']);
  const joined = fixture({tenant:[folder,info,members], platform:[folder,info]});
  const family = await joined.api.getVisibleMenuManifest('family');
  assert.equal(family.items.filter(x=>x.menuId==='family/information').length,1);
  assert.ok(family.items.some(x=>x.menuId==='family/members' && x.pageEligible));
});

test('family group and role management are independently granted platform entries', async () => {
  const platform = row('platform-management', {navOnly:true,pageEligible:false});
  const directory = row('family-user-management', {parentMenuId:platform.menuId,navOnly:true,pageEligible:false});
  const groups = row('platform/family-user-groups', {parentMenuId:directory.menuId});
  const roles = row('platform/family-roles', {parentMenuId:directory.menuId});
  const families = row('platform/family-information', {parentMenuId:platform.menuId});
  const {api} = fixture({tenant:[groups,roles,families],platform:[platform,directory,groups]});
  const view = await api.getVisibleMenuManifest('family');
  assert.deepEqual(plain(view.items.map(x=>x.menuId).sort()),
    ['family-user-management','platform-management','platform/family-user-groups']);
  assert.equal(view.items.find(x=>x.menuId===directory.menuId).pageEligible,false);
});
