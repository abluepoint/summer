import { failureEnvelope } from './api-fixture.mjs';
import assert from 'node:assert/strict';
import { before, after, test } from 'node:test';
import { createServer } from 'vite';
import { fileURLToPath } from 'node:url';
import { chromium } from 'playwright-core';
let vite, browser, origin;
const envelope = (data) => ({ code: 10000, data, requestId: 'menu-fixture' });
const item = { menuId: 'child', parentMenuId: 'root', path: '/child', titleKey: 'menu.child', iconKey: 'child', sortOrder: 20, clientCode: 'web', enabled: false, actions: ['read'], version: 1 };
const manifest = { manifestVersion: 7, clientOptions: [
  {value:'web', label:'Web 管理端', enabled:true}, {value:'mobile',label:'移动端',enabled:true},
  {value:'off',label:'已停用',enabled:false}], items: [{ ...item, menuId: 'root', titleKey:'业务目录', path: '/root', parentMenuId: null, enabled: true }, item] };
before(async () => {
  vite = await createServer({ root: fileURLToPath(new URL('..', import.meta.url)), cacheDir: 'node_modules/.vite-menu-editor', logLevel: 'error', server: { port: 0, strictPort: false }, plugins: [{ name: 'menu-browser-fixture', configureServer(server) { server.middlewares.use(async (req, res, next) => { if (!req.url.startsWith('/__menu/')) return next(); res.setHeader('Content-Type', 'text/html'); res.end(await server.transformIndexHtml(req.url, '<div id="root"></div><script type="module" src="/scripts/menu-manifest-browser-fixture.tsx"></script>')); }); } }] });
  await vite.listen(); origin = `http://127.0.0.1:${vite.httpServer.address().port}`;
  browser = await chromium.launch({ headless: true, executablePath: process.env.CHROME_PATH || '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome' });
});
after(async () => { await browser?.close(); vite?.httpServer.closeAllConnections(); await vite?.close(); });
async function open(handler, suffix = '') { const page = await browser.newPage(); page.setDefaultTimeout(4000); await page.route('**/api/**', route => {
  const path = new URL(route.request().url()).pathname;
  if (path.endsWith('/authorization/navigation')) return reply(route, {engineMode:'MANAGED',items:[]});
  if (path.endsWith('/authorization/operations')) return reply(route, {actions:{'menu.manifest.write': !suffix.includes('readOnly')}});
  return handler(route);
}); await page.goto(`${origin}/__menu/page${suffix}`); return page; }
const reply = (route, data = manifest, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(status === 200 ? envelope(data) : failureEnvelope({ code: 30001, message: 'menu fixture error', requestId: 'menu-failure' })) });

function menuRow(page, id) {
  return page.getByRole('row').filter({ has: page.getByRole('cell', {name: '/' + id, exact:true}) });
}

async function editClient(page, row) {
  await row.getByRole('button', {name:'编辑'}).click();
  await page.getByRole('dialog').getByLabel('所属客户端', {exact:true}).click();
  const option = page.getByRole('option', { name: '移动端' });
  await option.click();
  await option.waitFor({ state: 'hidden' });
}

test('client is edited in the menu dialog and only the selected menu changes', async () => {
  let stored = manifest;
  const writes = [];
  const page = await open(route => {
    assert.equal(new URL(route.request().url()).pathname, '/api/v1/platform/authorization/menu-manifest');
    if (route.request().method() === 'PUT') {
      const body = route.request().postDataJSON();
      assert.equal(route.request().headers()['if-match'], '"' + stored.manifestVersion + '"');
      assert.equal(body.manifestVersion, stored.manifestVersion + 1);
      assert.ok(route.request().headers()['idempotency-key']);
      writes.push(body.items.map(item => item.clientCode));
      stored = {...stored, ...body};
    }
    return reply(route, stored);
  });
  try {
    const child = menuRow(page,'child'), root = menuRow(page,'root');
    assert.equal(await root.locator('.arco-select').count(), 0);
    await editClient(page, child);
    const dialog = page.getByRole('dialog');
    await dialog.getByText(/所属客户端由平台字典/).waitFor();
    assert.deepEqual(writes, []);
    await dialog.getByRole('button',{name:'保存'}).click();
    await child.getByText('移动端', {exact:true}).waitFor();
    assert.deepEqual(writes, [['web','mobile']]);
    await page.reload();
    await root.getByText('Web 管理端', {exact:true}).waitFor();
    await child.getByText('移动端', {exact:true}).waitFor();
  } finally { await page.close(); }
});

test('top-level menu icons can be previewed, saved, hidden and reset', async () => {
  let stored = manifest;
  const writes = [];
  const page = await open(route => {
    if (route.request().method() === 'PUT') {
      const body = route.request().postDataJSON();
      writes.push(body.items.map(item => item.iconKey));
      stored = {...stored, ...body, items: body.items.map(item => ({...item, version: 1}))};
    }
    return reply(route, stored);
  });
  try {
    const root = menuRow(page, 'root');
    const child = menuRow(page, 'child');
    const dialog = page.getByRole('dialog');
    const picker = dialog.getByRole('combobox', {name:'菜单图标'});
    const selected = picker.locator('.arco-select-view-value');
    const edit = row => row.getByRole('button', {name:'编辑'}).click();
    const save = async () => {
      await dialog.getByRole('button', {name:'保存'}).click();
      await dialog.waitFor({state:'hidden'});
    };
    const rootName = root.getByRole('cell', {name:'业务目录', exact:true});
    await rootName.locator('svg.arco-icon-menu').waitFor();
    await edit(child);
    assert.equal(await picker.count(), 0);
    await dialog.getByRole('button', {name:'取消'}).click();
    await edit(root);
    await selected.filter({hasText:'默认图标'}).waitFor();
    await picker.click();
    const search = picker.locator('input');
    await search.fill('文件夹');
    await page.getByRole('option', {name:'文件夹', exact:true}).locator('svg').waitFor();
    await search.press('Enter');
    await selected.filter({hasText:'文件夹'}).waitFor();
    assert.deepEqual(writes, []);
    await save();
    await rootName.locator('svg.arco-icon-folder').waitFor();

    await page.reload();
    await rootName.locator('svg.arco-icon-folder').waitFor();
    await edit(root);
    await selected.filter({hasText:'文件夹'}).waitFor();
    await picker.click();
    await page.getByRole('option', {name:'无图标', exact:true}).click();
    await save();
    await rootName.locator('svg.arco-icon-folder').waitFor({state:'detached'});
    await edit(root);
    await picker.click();
    await page.getByRole('option', {name:'默认图标', exact:true}).click();
    await save();
    await rootName.locator('svg.arco-icon-menu').waitFor();
    assert.deepEqual(writes, [['platform-management-files','child'], ['none','child'], ['','child']]);
  } finally { await page.close(); }
});

test('read-only platform view resolves the client label without publication controls', async () => {
  const page = await open(route=>reply(route), '?readOnly=1');
  try {
    await page.getByRole('cell', {name:'Web 管理端'}).first().waitFor();
    assert.equal(await page.getByRole('button',{name:'新建菜单'}).isDisabled(),true);
    for (const label of ['编辑','删除']) assert.equal(await menuRow(page, 'child').getByRole('button',{name:label}).isDisabled(),true);
    assert.equal(await page.getByRole('button',{name:'保存'}).count(),0);
  } finally { await page.close(); }
});

test('a version conflict retains the row selection and refresh asks before discarding it', async () => {
  let puts = 0;
  const page = await open(route => {
    if (route.request().method() === 'PUT') { puts++; return reply(route, null, 412); }
    return reply(route);
  });
  try {
    const child = menuRow(page, 'child');
    await editClient(page, child);
    await page.getByRole('dialog').getByRole('button',{name:'保存'}).click();
    await page.getByText('菜单已被修改，请重新加载后重试 (menu-failure)').waitFor();
    assert.equal(puts, 1);
    await page.getByRole('button', { name: '重新加载' }).click();
    await page.getByRole('button', { name: '继续编辑' }).click();
    await page.getByRole('dialog').getByText('移动端', {exact:true}).waitFor();
    await page.getByRole('dialog').getByRole('button',{name:'保存'}).waitFor();
  } finally { await page.close(); }
});

test('denied platform reads never expose the creation or editing controls', async () => {
  const page = await open(route => reply(route, null, 403));
  try {
    await page.getByText('无权管理菜单 (menu-failure)', { exact: true }).waitFor();
    assert.equal(await page.getByRole('button', { name: '新建菜单' }).count(), 0);
  } finally { await page.close(); }
});

test('tree menus can be created under a parent, renamed, disabled, and deleted', async () => {
  let stored = manifest;
  const page = await open(route => {
    if (route.request().method() === 'PUT') {
      const body = route.request().postDataJSON();
      assert.deepEqual(body.layoutVersions, Object.fromEntries(stored.items.map(i => [i.menuId,i.version])));
      stored = {...stored, manifestVersion:body.manifestVersion, items:body.items.map(i=>({...i, version:2}))};
    }
    return reply(route, stored);
  });
  try {
    const root = menuRow(page,'root');
    await root.getByRole('button',{name:'删除'}).click();
    await page.getByText('请先移动或删除子菜单').waitFor();
    assert.equal(await page.getByRole('button',{name:'刷新',exact:true}).count(),0);
    await page.getByRole('button',{name:'新建菜单'}).click();
    const dialog = page.getByRole('dialog');
    await dialog.getByLabel('菜单名称',{exact:true}).fill('订单列表');
    await dialog.getByLabel('菜单 ID',{exact:true}).fill('orders');
    await dialog.getByLabel('父菜单',{exact:true}).click();
    await page.getByRole('option',{name:'业务目录',exact:true}).click();
    await dialog.getByRole('button',{name:'保存'}).click();
    const row = menuRow(page,'orders');
    await row.getByText('订单列表').waitFor();
    assert.equal(stored.items.find(i=>i.menuId==='orders').parentMenuId,'root');
    const toggle = root.locator('.arco-table-cell-expand-icon').first();
    await toggle.click(); await row.waitFor({state:'hidden'});
    await toggle.click(); await row.waitFor();
    await row.getByRole('button',{name:'编辑'}).click();
    await dialog.getByLabel('菜单名称',{exact:true}).fill('历史订单');
    await dialog.getByRole('switch').click();
    await dialog.getByRole('button',{name:'保存'}).click();
    await row.getByText('停用').waitFor();
    await page.reload();
    await row.getByText('历史订单').waitFor();
    await row.getByRole('button',{name:'删除'}).click();
    await dialog.getByRole('button',{name:'取消'}).click();
    await row.getByText('历史订单').waitFor();
    await row.getByRole('button',{name:'删除'}).click();
    await dialog.getByRole('button',{name:'删除'}).click();
    await row.waitFor({state:'detached'});
    assert.deepEqual(stored.items.map(i=>i.menuId), ['root','child']);
  } finally { await page.close(); }
});

test('the full catalog opens directly, including menus outside the current navigation', async () => {
  const role = {...item, menuId:'roles', path:'/roles', parentMenuId:null, titleKey:'角色与权限', enabled:true};
  const page = await open(route => reply(route, {...manifest, items:[role, ...manifest.items]}));
  try {
    await page.getByRole('button', {name:'新建菜单'}).waitFor();
    assert.equal(await page.getByText('当前菜单', {exact:true}).count(), 0);
    assert.equal(await page.getByRole('radiogroup').count(), 0);
    await menuRow(page,'child').getByText('停用').waitFor();
    const roles = menuRow(page,'roles');
    await roles.getByText('角色与权限').waitFor();
    assert.equal(await menuRow(page,'platform/roles').count(), 0);
    await roles.getByRole('button',{name:'编辑'}).click();
    const dialog = page.getByRole('dialog');
    assert.equal(await dialog.getByLabel('路径',{exact:true}).inputValue(),'/roles');
    await dialog.getByText(/共用此菜单配置/).waitFor();
  } finally { await page.close(); }
});

test('client filters keep pinned choices and preserve the full menu hierarchy when saving', async () => {
  const mobile = {
    ...item,
    menuId: 'phone',
    path: '/phone',
    titleKey: '手机菜单',
    clientCode: 'mobile',
  };
  const legacy = {
    ...item,
    menuId: 'legacy',
    path: '/legacy',
    parentMenuId: 'phone',
    clientCode: 'legacy',
  };
  let stored = { ...manifest, items: [...manifest.items, mobile, legacy] };
  const writes = [];
  const page = await open((route) => {
    if (route.request().method() === 'PUT') {
      const body = route.request().postDataJSON();
      writes.push(body);
      stored = { ...stored, ...body };
    }
    return reply(route, stored);
  });
  try {
    const filter = page.getByRole('search', { name: '按客户端筛选' });
    const all = filter.getByRole('button', { name: '全部客户端' });
    const select = filter.getByRole('combobox', { name: '搜索客户端' });
    const search = select.locator('input');
    const legacyButton = filter.getByRole('button', { name: 'legacy', exact: true });
    await menuRow(page, 'phone').waitFor();
    assert.equal(await all.getAttribute('aria-pressed'), 'true');
    assert.equal(await legacyButton.count(), 0);
    await select.click();
    await search.fill(' LEG ');
    await page.getByRole('button', { name: '设为常显：legacy' }).click();
    await legacyButton.waitFor();
    assert.equal(await all.getAttribute('aria-pressed'), 'true');
    await search.press('Escape');
    await legacyButton.click();
    await menuRow(page, 'legacy').waitFor();
    await menuRow(page, 'root').waitFor({ state: 'detached' });
    await page.reload();
    await legacyButton.waitFor();
    assert.equal(await all.getAttribute('aria-pressed'), 'true');

    await filter.getByRole('button', { name: 'Web 管理端' }).click();
    await menuRow(page, 'phone').waitFor({ state: 'detached' });
    await menuRow(page, 'child').waitFor();
    await select.click();
    await search.fill('移动');
    await page.getByRole('option', { name: '移动端', exact: true }).click();
    await menuRow(page, 'root').waitFor({ state: 'detached' });
    const phone = menuRow(page, 'phone');
    await phone.getByRole('button', { name: '删除' }).click();
    await page.getByText('请先移动或删除子菜单').waitFor();
    await phone.getByRole('button', { name: '编辑' }).click();
    const dialog = page.getByRole('dialog');
    await dialog.getByText('业务目录', { exact: true }).waitFor();
    await dialog.getByLabel('菜单名称', { exact: true }).fill('移动菜单');
    await dialog.getByRole('button', { name: '保存' }).click();
    await menuRow(page, 'phone').getByText('移动菜单').waitFor();
    assert.deepEqual(writes.map((body) => body.items.map((row) => row.menuId)), [
      ['root', 'child', 'phone', 'legacy'],
    ]);
    assert.equal(writes[0].items.find((row) => row.menuId === 'phone').parentMenuId, 'root');
    await all.click();
    await menuRow(page, 'root').waitFor();
    await menuRow(page, 'phone').waitFor();
  } finally { await page.close(); }
});

const clients = [
  { value: 'web', label: '设置菜单', enabled: true },
  { value: 'web-business', label: '业务菜单', enabled: true },
];
const groups = [
  { groupId:'accounts', clientCode:'web', name:'账号与组织', sortOrder:10 },
  { groupId:'services', clientCode:'web', name:'应用与服务', sortOrder:20 },
  { groupId:'platform', clientCode:'web', name:'平台与系统', sortOrder:30 },
];

async function groupedEditor() {
  const data = [
    ['agent-management','运行时管理','services',31],
    ['agent-execution','智能体',null,10,'web-business'],
    ['system-management','系统管理','platform',31],
    ['application-access','应用管理','services',31],
    ['user-management','用户管理','accounts',50],
    ['plugins/echo/demo','插件页面','services',51],
    ['log-management','日志管理',null,30,'web','system-management'],
  ];
  const initial=data.map(([menuId,titleKey,groupId,sortOrder,clientCode='web',parentMenuId=null],i)=>({
    menuId,titleKey,groupId,sortOrder,clientCode,parentMenuId,
    path:'/'+menuId,iconKey:'',enabled:i!==6,version:i+1,
  }));
  let saved = { ...manifest, items:initial, groups, clientOptions:clients };
  const writes=[];
  const page=await open(route=>{
    if (route.request().method()==='PUT') {
      const body=route.request().postDataJSON();
      writes.push(body);
      saved={...saved,...body,items:body.items.map((item,i)=>({...item,version:i+1}))};
    }
    return reply(route,saved);
  });
  const modal=page.getByRole('dialog');
  const edit=row=>row.getByRole('button',{name:'编辑',exact:true}).click();
  const save=async()=>{
    await modal.getByRole('button',{name:'保存'}).click();
    await modal.waitFor({state:'hidden'});
  };
  const filter=label=>page.getByRole('search',{name:'按客户端筛选'}).getByRole('button',{name:label,exact:true}).click();
  const groupRow=name=>page.getByRole('row').filter({has:page.getByRole('heading',{name,exact:true})});
  return {page,modal,writes,edit,save,filter,groupRow,initial};
}

test('one catalog shows the agent and the sidebar groups, without a second placement field', async () => {
  const {page,modal,writes,edit,save,initial}=await groupedEditor();
  const agent=menuRow(page,'agent-execution');
  const picker=modal.getByRole('combobox',{name:'菜单图标'});
  const star='svg[viewBox="0 0 24 24"][aria-hidden="true"]';
  try {
    await agent.waitFor();
    assert.equal(await page.getByText(/^(导航分组|完整目录|菜单归属)$/).count(),0);
    assert.deepEqual(await page.locator('tbody tr h2').allTextContents(),
      ['账号与组织','应用与服务','平台与系统']);
    assert.deepEqual(await page.locator('tbody tr td:first-child').allTextContents(),[
      '智能体','账号与组织','用户管理','应用与服务','应用管理','运行时管理',
      '插件页面','平台与系统','系统管理','日志管理',
    ]);
    await agent.locator(star).waitFor();
    await menuRow(page,'agent-management').locator('svg.arco-icon-tool').waitFor();
    await edit(agent);
    assert.equal(await modal.getByLabel('菜单归属').count(),0);
    assert.equal(await modal.getByLabel('父菜单').innerText(),'根菜单');
    assert.equal(await modal.getByLabel('所属客户端',{exact:true}).innerText(),'业务菜单');
    await picker.locator(star).waitFor();
    await picker.click();
    await page.getByRole('option',{name:'文件夹',exact:true}).click();
    await modal.getByLabel('菜单名称').fill('工作助手');
    await modal.getByRole('switch').click();
    await save();
    assert.equal(writes.length,1);
    assert.deepEqual(writes[0].groups,groups);
    assert.deepEqual(writes[0].layoutVersions,Object.fromEntries(initial.map(i=>[i.menuId,i.version])));
    assert.deepEqual(writes[0].items,initial.map(({version,...item})=>
      item.menuId==='agent-execution'
        ? {...item,parentMenuId:undefined,titleKey:'工作助手',iconKey:'platform-management-files',enabled:false}
        : item).map(item=>JSON.parse(JSON.stringify(item))));
    await page.reload();
    await agent.getByText('停用').waitFor();
    await agent.locator('svg.arco-icon-folder').waitFor();
    await page.setViewportSize({width:320,height:720});
    const compact=page.getByRole('row').filter({has:page.getByText('工作助手',{exact:true})});
    await agent.waitFor({state:'detached'});
    const action=compact.getByRole('button',{name:'编辑'});
    await action.waitFor();
    const box=await action.boundingBox();
    assert.ok(box.width>=44 && box.x+box.width<=320);
    await action.click();
    assert.equal(await modal.getByLabel('菜单名称').inputValue(),'工作助手');
    assert.equal(await modal.getByLabel('所属客户端',{exact:true}).innerText(),'业务菜单');
    await picker.locator('.arco-select-view-value').getByText('文件夹').waitFor();
    await modal.getByRole('button',{name:'取消'}).click();
    assert.equal(writes.length,1);
  } finally { await page.close(); }
});

test('client filters scope new groups and menus, protect populated groups and keep other clients intact', async () => {
  const {page,modal,writes,edit,save,filter,groupRow,initial}=await groupedEditor();
  const add=page.getByRole('button',{name:'新增分组',exact:true});
  const agent=menuRow(page,'agent-execution');
  const name=modal.getByLabel('分组名称');
  const chooseGroup=async label=>{
    await modal.getByLabel('所属分组').click();
    await page.getByRole('option',{name:label,exact:true}).click();
  };
  try {
    await filter('业务菜单');
    await agent.waitFor();
    assert.equal(await menuRow(page,'user-management').count(),0);
    await add.click();
    assert.equal(await modal.getByLabel('所属客户端',{exact:true}).innerText(),'业务菜单');
    await name.fill('我的工作');
    await save();
    const created=writes[0].groups.find(g=>g.name==='我的工作');
    assert.equal(created.clientCode,'web-business');
    assert.ok(created.groupId);
    assert.deepEqual(writes[0].items,initial.map(({version,...row})=>row));
    await groupRow('我的工作').waitFor();
    await edit(agent);
    await chooseGroup('我的工作');
    await save();
    assert.equal(writes[1].items.find(i=>i.menuId==='agent-execution').groupId,created.groupId);
    await agent.waitFor({state:'visible'});
    await groupRow('我的工作').locator('.arco-table-cell-expand-icon').click();
    await agent.waitFor({state:'hidden'});
    await groupRow('我的工作').locator('.arco-table-cell-expand-icon').click();
    await agent.waitFor({state:'visible'});
    await page.reload();
    await groupRow('我的工作').waitFor();
    await groupRow('我的工作').getByRole('button',{name:'删除'}).click();
    await page.getByText('请先移出分组中的菜单').waitFor();
    assert.equal(writes.length,2);
    await edit(groupRow('我的工作'));
    await name.fill('常用业务');
    await save();
    await groupRow('常用业务').waitFor();
    await add.click();
    await name.fill('账号与组织');
    await modal.getByRole('button',{name:'保存'}).click();
    await modal.getByText('同一客户端的分组名称不能重复').waitFor();
    await modal.getByRole('button',{name:'取消'}).click();
    await page.getByRole('button',{name:'放弃修改'}).click();
    await modal.waitFor({state:'hidden'});
    await filter('设置菜单');
    assert.equal(await agent.count(),0);
    assert.equal(await groupRow('常用业务').count(),0);
    await filter('业务菜单');
    await edit(agent);
    await chooseGroup('未分组');
    await save();
    await groupRow('常用业务').getByRole('button',{name:'删除'}).click();
    await modal.getByRole('button',{name:'删除'}).click();
    await groupRow('常用业务').waitFor({state:'detached'});
    assert.equal(writes.length,5);
    assert.deepEqual(writes.at(-1).groups,groups);
    assert.deepEqual(writes.at(-1).items.filter(i=>i.clientCode==='web'),
      initial.filter(i=>i.clientCode==='web').map(({version,...item})=>item));
    await page.getByRole('button',{name:'新建菜单'}).click();
    assert.equal(await modal.getByLabel('所属客户端',{exact:true}).innerText(),'业务菜单');
    await modal.getByRole('button',{name:'取消'}).click();
  } finally { await page.close(); }
});
