import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';
import ts from 'typescript';
const entry = fs.readFileSync(new URL('../src/main.tsx', import.meta.url), 'utf8');
assert.equal(entry.includes("generatePermission('admin')"), false, 'backend failures must not grant administrator UI permissions');
const source = fs.readFileSync(new URL('../src/menu/permissions.ts', import.meta.url), 'utf8');
const code = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2020 } }).outputText;
const exports = {};
vm.runInNewContext(code, { exports });
const load = exports.loadMenuPermissions;
const manifest = (items) => ({ manifestVersion: 1, items });
const plain = (value) => JSON.parse(JSON.stringify(value));
let reads = 0;
const visible = manifest([{ menuId: 'customer/list', capabilityCode: 'customer.read', actions: ['read'] }]);
const ordinary = await load(async () => { throw new Error('403'); }, async () => { reads++; return visible; });
assert.equal(reads, 1, 'platform sync denial must not skip user grants');
assert.deepEqual(plain(ordinary), { 'customer/list': ['read'], customer: ['read'] });
assert.deepEqual(plain(await load(async () => {}, async () => manifest([]))), {}, 'empty grants stay empty');
assert.deepEqual(plain(await load(async () => {}, async () => { throw new Error('503'); })), {}, 'read failure must fail closed');
assert.deepEqual(plain(await load(async () => { throw new Error('403'); }, async () => { throw new Error('403'); })), {}, 'two failures never create administrator grants');
for (const status of [0, 408, 421, 429, 502, 503, 504, 401, 403]) {
  let items = visible.items;
  const result = await load(async () => {}, async () => { throw { status }; }, next => { items = next; });
  if (status === 401 || status === 403) {
    assert.deepEqual(plain(items), []);
    assert.deepEqual(plain(result), {});
  } else {
    assert.equal(items, visible.items, 'temporary outages must not unmount the active route');
    assert.equal(result, undefined, 'no permissions supplied during an outage');
  }
}
let revoked = visible.items;
await load(async () => {}, async () => manifest([]), next => { revoked = next; });
assert.deepEqual(plain(revoked), [], 'successful empty menus still revoke routes');
const both = await load(async () => {}, async () => manifest([
  { menuId: 'customer/read', capabilityCode: 'customer.read', actions: ['read'] },
  { menuId: 'customer/edit', capabilityCode: 'customer.write', actions: ['write'] },
]));
assert.deepEqual(plain(both.customer), ['read', 'write'], 'allowed actions on the same resource are combined');
function evaluateModule(path, dependencies = {}) {
  const source = fs.readFileSync(new URL(path, import.meta.url), 'utf8');
  const code = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2020 } }).outputText;
  const result = {};
  vm.runInNewContext(code, { exports: result, require(name) {
    assert.ok(name in dependencies, `unexpected runtime dependency: ${name}`);
    return dependencies[name];
  } });
  return result;
}
const authentication = evaluateModule('../src/utils/authentication.ts');
const menu = evaluateModule('../src/menu/manifest.ts');
const access = evaluateModule('../src/menu/access.ts', {
  react: { createContext: () => ({}) },
  '@/auth/interfaceOperations': { useOperationHints: () => ({ actions: {} }) },
});
const routes = evaluateModule('../src/routes.ts', {
  '@/utils/authentication': authentication,
  '@/menu/manifest': menu,
  '@/menu/access': access,
  '@/menu/managementNavigation': evaluateModule('../src/menu/managementNavigation.ts'),
  react: {},
});
assert.equal(routes.menuManifest.items.some(item => item.menuId === 'plugins/customer-insights'), false);
assert.equal(routes.menuManifest.manifestVersion, 22, 'changed metadata must have a new version');
for (const id of ['plugins', 'plugin-data-sources']) {
  const page = routes.menuManifest.items.find(item => item.menuId === id);
  assert.equal(page.parentMenuId, 'plugin-management');
  assert.equal(page.path, '/' + id);
}
const agent = routes.menuManifest.items.find(item => item.menuId === 'agent-management-directory');
assert.equal(agent.titleKey, '智能体');
assert.equal(agent.clientCode, 'web-business');
assert.equal(agent.parentMenuId, undefined);
const agentPages = routes.menuManifest.items.filter(item => item.parentMenuId === agent.menuId);
assert.deepEqual(plain(agentPages.map(item => [item.titleKey, item.clientCode, item.path])), [
  ['智能体会话', 'web-business', '/agent-execution'],
  ['运行时管理', 'web-business', '/agent-management'],
]);
assert.equal(agentPages[0].sortOrder < agentPages[1].sortOrder, true);
assert.equal(routes.menuManifest.items.find((item) => item.menuId === 'page-settings').parentMenuId, 'system-management');
const applicationAccess = routes.menuManifest.items.find(item => item.menuId === 'application-access');
const applicationManagement = routes.menuManifest.items.find(item => item.menuId === 'oauth-clients');
assert.equal(applicationAccess.parentMenuId, undefined);
assert.equal(applicationManagement.parentMenuId, applicationAccess.menuId);
assert.equal(applicationManagement.path, '/oauth-clients');
const dictionaryGroups = routes.menuManifest.items.find(item => item.menuId === 'dictionary/groups');
assert.equal(dictionaryGroups.parentMenuId, 'dictionary');
assert.equal(dictionaryGroups.path, '/dictionary/groups');
assert.equal(dictionaryGroups.capabilityCode, 'platform.dictionary.read');
const divisions = routes.menuManifest.items.find(item => item.menuId === 'dictionary/divisions');
assert.equal(divisions.parentMenuId, 'dictionary');
assert.equal(divisions.capabilityCode, 'platform.dictionary.read');
const rootMenus = routes.menuManifest.items.filter(item => !item.parentMenuId).map(item => item.menuId);
assert.equal(rootMenus[rootMenus.indexOf('platform-management') + 1], 'message-management');
assert.equal(routes.menuManifest.items.find(item => item.menuId === 'system-message-admin').parentMenuId, 'message-management');
assert.equal(routes.menuManifest.items.find(item => item.menuId === 'system-messages').parentMenuId, 'message-management');
assert.equal(rootMenus[rootMenus.indexOf('dictionary') + 1], 'system-management');
const systemParameters = routes.menuManifest.items.find(item => item.menuId === 'system-parameters');
assert.equal(systemParameters.parentMenuId, 'system-management');
assert.equal(systemParameters.path, '/system-parameters');
const bootstrapCodes = {
  'diagnostics/release': 'internal.release.read',
  plugins: 'platform.plugins.read',
  roles: 'enterprise.roles.read',
  'interface-resources': 'platform.interface-resources.read',
  'auth-users': 'enterprise.members.read',
  organization: 'enterprise.organization.read',
  audit: 'enterprise.audit.read',
  'diagnostics/redis': 'platform.capabilities.read',
  'diagnostics/runtime': 'platform.capabilities.read',
};
for (const [key, code] of Object.entries(bootstrapCodes)) {
  const route = routes.routes.flatMap((item) => [item, ...(item.children || [])]).find((item) => item.key === key);
  const item = routes.menuManifest.items.find((item) => item.menuId === key);
  assert.equal(item.capabilityCode, code);
  const permissions = await load(async () => {}, async () => manifest([{ ...item, actions: ['read'] }]));
  assert.equal(authentication.default(route, permissions), true, `${key} must be navigable with its backend grant`);
  assert.equal(authentication.default(route, {}), false, `${key} must remain hidden without a grant`);
}
console.log('Menu permissions: 5 failure/action regressions and 8 navigation contracts passed');

const directory = { menuId: 'roles', path: '/roles', enabled: true, navOnly: true, pageEligible: false, sortOrder: 1, actions: ['read'] };
const child = { menuId: 'permissions', path: '/permissions', parentMenuId: 'roles', enabled: true, pageEligible: true, sortOrder: 2, actions: [] };
const projected = access.resolveMenuRoutes([{ key: 'roles' }, { key: 'permissions' }, { key: 'sibling' }], [directory, child]);
assert.equal(projected[0].navOnly, true);
assert.deepEqual(plain(projected[0].children.map(x => x.key)), ['permissions']);
assert.deepEqual(plain(await load(async () => {}, async () => manifest([directory]))), {}, 'directory actions cannot grant a page');
assert.equal(access.customerRouteAllowed('/customer/page/arbitrary/path', [{ menuId: 'customer/page', enabled: true, actions: ['read'] }]), false);
assert.equal(access.customerRouteAllowed('/customer/detail/alice', [{ menuId: 'customer/page', enabled: true, pageEligible: true, actions: [] }]), true);
assert.equal(access.customerRouteAllowed('/customer/detail/alice', [{ menuId: 'customer/page', enabled: true, navOnly: true, actions: ['read'] }]), false);
const currentCustomerPage = [{ menuId: 'customer/page', enabled: true, pageEligible: true, actions: [] }];
assert.equal(access.customerRouteAllowed('/customer/page/create', currentCustomerPage, { engineMode: 'MANAGED', actions: { 'customer.create': true } }), true);
assert.equal(access.customerRouteAllowed('/customer/page/edit/alice', currentCustomerPage, { engineMode: 'MANAGED', actions: { 'customer.update': true } }), true);
assert.equal(access.customerRouteAllowed('/customer/page/create', currentCustomerPage, { engineMode: 'MANAGED', actions: { 'customer.update': true } }), false);
assert.equal(access.customerRouteAllowed('/customer/page/edit/alice', currentCustomerPage, { engineMode: 'MANAGED', actions: { 'customer.create': true } }), false);
assert.equal(access.customerRouteAllowed('/customer/page/create', [{ ...currentCustomerPage[0], actions: ['create'] }], { engineMode: 'MANAGED', actions: {} }), false, 'old MENU actions cannot authorize a managed API operation');
assert.equal(access.customerRouteAllowed('/customer/page/create', [{ ...currentCustomerPage[0], navOnly: true }], { engineMode: 'MANAGED', actions: { 'customer.create': true } }), false, 'INTERFACE hints cannot grant a missing page');
assert.equal(access.customerRouteAllowed('/customer/page/create', currentCustomerPage, { actions: { 'customer.create': true } }), false, 'unknown mode fails closed');
const { requestEnvelope: apiRequest } = await import('../src/utils/apiResponse.mjs');
let calls = [], modeResponse;
const fakeAxios = { get: async url => { calls.push(url); if (modeResponse instanceof Error) throw modeResponse; return { status: 200, data: { code: 10000, data: calls.length === 1 ? modeResponse : { manifestVersion: 1, items: [] } } }; }, isAxiosError: () => false };
const navigationApi = evaluateModule('../src/menu/api.ts', { './client': {menuClientCode:'web'}, axios: { default: fakeAxios }, '@/utils/apiRequest': { apiRequest }, './managementNavigation': evaluateModule('../src/menu/managementNavigation.ts') });
modeResponse = { engineMode: 'LEGACY', items: [] };
await navigationApi.getVisibleMenuManifest('ent-acme');
assert.equal(calls.length, 3);assert.equal(calls[1], '/api/v1/enterprises/ent-acme/menu-manifest');
assert.equal(calls[2], '/api/v1/platform/authorization/navigation');
assert.deepEqual(plain(routes.menuManifest.items.filter(item => item.parentMenuId === 'user-management')
  .map(item => item.menuId)), ['personal-center', 'personal-devices', 'personal-sessions']);
assert.equal(routes.menuManifest.items.find(item => item.menuId === 'auth-users').parentMenuId, 'platform-management');
calls = [];modeResponse = { engineMode: 'MANAGED', items: [] };
await navigationApi.getVisibleMenuManifest('ent-acme');assert.equal(calls.length, 2);assert.equal(calls[1], '/api/v1/platform/authorization/navigation');
for (const failure of [new Error('403'), new Error('503'), { engineMode: 'UNKNOWN', items: [] }]) {
  calls = [];modeResponse = failure;
  await assert.rejects(() => navigationApi.getVisibleMenuManifest('ent-acme'));assert.equal(calls.length, 1, 'managed/unknown failures never fall back to legacy facts');
}
console.log('Menu navigation: directory, explicit-owner, engine-mode and fail-closed contracts passed');
const managedEditorApi = evaluateModule('../src/pages/menu-manifest/api.ts', { '@/menu/client': {menuClientCode:'web'}, axios: { default: fakeAxios }, '@/utils/apiRequest': { apiRequest } });
calls = [];modeResponse = { engineMode: 'LEGACY', items: [] };
await managedEditorApi.getPlatformManifest();
assert.equal(calls.length, 2);
assert.equal(calls[1], '/api/v1/platform/menu-manifest', 'explicit legacy mode retains the original management read');
calls = [];modeResponse = { engineMode: 'MANAGED', items: [] };
await managedEditorApi.getPlatformManifest();assert.equal(calls[1], '/api/v1/platform/authorization/menu-manifest');
calls = [];modeResponse = new Error('503');
await assert.rejects(() => managedEditorApi.getPlatformManifest());assert.equal(calls.length, 1);
console.log('Menu editor selects explicit LEGACY or MANAGED and never falls back on dependency failure');

assert.equal(routes.menuManifest.items.some(item => item.menuId === 'dictionary/form'), false);

assert.equal(routes.menuManifest.items.some(item => item.menuId.startsWith('platform/')), false, 'local platform aliases must not publish duplicate permission resources');

const navigation = evaluateModule('../src/menu/managementNavigation.ts');
const regionPage = { ...divisions, enabled: true, pageEligible: true };
const dictParent = { menuId: 'dictionary', enabled: true };
const tenantRegion = navigation.managementNavigation([dictParent, regionPage], 'TENANT', 'web');
assert.ok(!tenantRegion.some(row => row.menuId === regionPage.menuId));
const qualifiedRegion = navigation.managementNavigation([dictParent, regionPage], 'PLATFORM', 'web');
assert.ok(navigation.withPlatformEntries([], qualifiedRegion).some(row => row.menuId === regionPage.menuId && row.pageEligible));
assert.ok(navigation.withPlatformEntries([], qualifiedRegion).some(row => row.menuId === 'dictionary' && row.navOnly));

const exampleRoot = { menuId: 'arco-examples', enabled: true, navOnly: true };
const formDirectory = { menuId: 'form', parentMenuId: 'arco-examples', enabled: true, navOnly: true };
const stepPage = { menuId: 'form/step', parentMenuId: 'form', enabled: true, pageEligible: true };
const groupPage = { ...dictionaryGroups, enabled: true, pageEligible: true };
const tenantRoles = { menuId: 'roles', enabled: true, pageEligible: true };
const workspace = { menuId: 'platform-workspace', enabled: true, pageEligible: true };
const managementPlugin = { menuId: 'plugins', titleKey: '插件管理', clientCode: 'web', enabled: true, pageEligible: true };
assert.equal(navigation.managementNavigation([managementPlugin], 'TENANT', 'web').length, 0);
assert.deepEqual(plain(navigation.withPlatformEntries([], navigation.managementNavigation([managementPlugin], 'PLATFORM', 'web'))
  .map(item => item.path)), ['/plugins']);
assert.equal(navigation.withPlatformEntries([], [{ ...managementPlugin, pageEligible: false, navOnly: true }]).length, 0);
const diagnostics = { menuId: 'diagnostics', parentMenuId: workspace.menuId, enabled: true, navOnly: true, pageEligible: false };
const runtime = { menuId: 'diagnostics/runtime', parentMenuId: diagnostics.menuId, enabled: true, pageEligible: true };
assert.deepEqual(plain(navigation.withPlatformEntries([], [workspace, diagnostics, runtime]).map(row => row.menuId).sort()),
  ['diagnostics', 'diagnostics/runtime', 'platform-workspace']);
assert.equal(navigation.withPlatformEntries([], [{ ...workspace, navOnly: true }, diagnostics, runtime]).length, 0);
assert.equal(navigation.withPlatformEntries([], [workspace, diagnostics, { ...runtime, pageEligible: false }]).length, 0);
const merged = navigation.withPlatformEntries([tenantRoles], [
  dictParent, groupPage, exampleRoot, formDirectory, stepPage,
  { ...stepPage, menuId: 'form/group', navOnly: true, pageEligible: false },
  { ...stepPage, menuId: 'statistics' },
]);
assert.deepEqual(plain(merged.map(row => row.menuId).sort()), [
  'arco-examples', 'dictionary', 'dictionary/groups', 'form', 'form/step', 'roles',
]);
assert.ok(merged.find(row => row.menuId === 'arco-examples').navOnly);
