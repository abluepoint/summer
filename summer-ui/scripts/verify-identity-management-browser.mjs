import { failureEnvelope } from './api-fixture.mjs';
import assert from 'node:assert/strict';
import { before, after, test } from 'node:test';
import { randomUUID } from 'node:crypto';
import { mkdir } from 'node:fs/promises';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { createServer } from 'vite';
import { chromium } from 'playwright-core';
let vite, browser, origin, pageErrors = 0;
const envelope = (data) => ({ code: 10000, data, requestId: 'identity-fixture' });
const row = { username: 'fixture-account', active: true };
const json = (route, data, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(status < 400 ? envelope(data) : failureEnvelope({ code: 30001, message: 'controlled failure', requestId: 'identity-conflict' })) });
before(async () => {
  vite = await createServer({ root: fileURLToPath(new URL('..', import.meta.url)), logLevel: 'error', cacheDir: process.env.SUMMER_IDENTITY_COMPONENT_CACHE_DIR || fileURLToPath(new URL('../../.git/summer4-closeout-20261015/frontend/identity-claims-fix/vite-cache/', import.meta.url)), server: { port: 0, strictPort: false, hmr: false, watch: { ignored: ['**/*'] } }, plugins: [{ name: 'identity-fixture', configureServer(server) { server.middlewares.use(async (req, res, next) => { if (!req.url.startsWith('/__identity/')) return next(); res.setHeader('Content-Type', 'text/html'); res.end(await server.transformIndexHtml(req.url, '<div id="root"></div><script type="module" src="/scripts/identity-management-browser-fixture.tsx"></script>')); }); } }] });
  await vite.listen(); origin = `http://127.0.0.1:${vite.httpServer.address().port}`;
  browser = await chromium.launch({ headless: true, executablePath: process.env.CHROME_PATH || '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome' });
});
after(async () => { await browser?.close(); vite?.httpServer.closeAllConnections(); await vite?.close(); assert.equal(pageErrors, 0, 'component pages must not throw unhandled browser errors'); });
async function open(pageName, handler, query = '', managedActions = {}) { const page = await browser.newPage(); page.on('pageerror', () => pageErrors++); page.setDefaultTimeout(5000); page.setDefaultNavigationTimeout(30000); await page.route('**/api/**', handler);
  if (pageName === 'users') {
    const allowed = !query.includes('readOnly') && !query.includes('foreignGrant');
    await page.route('**/platform/authorization/operations?*', (route) => json(route, { actions: { 'identity.users.create': allowed, 'identity.users.write': allowed, ...managedActions } }));
  } await page.goto(`${origin}/__identity/${pageName}${query}`); return page; }
async function capture(page, name) { if (process.env.SUMMER_UI_CAPTURE_VISUALS !== '1') return; const directory = process.env.SUMMER_IDENTITY_COMPONENT_VISUAL_DIR ? pathToFileURL(process.env.SUMMER_IDENTITY_COMPONENT_VISUAL_DIR + '/') : new URL('../../.git/summer4-closeout-20261015/frontend/identity-claims-fix/screenshots/', import.meta.url); await mkdir(directory, { recursive: true }); await page.screenshot({ path: fileURLToPath(new URL(name, directory)), fullPage: true }); }

test('authenticated user management queries, creates and changes account login status through the real API contract', async () => {
  let records = [row], created = false, changed = false;
  const page = await open('users', (route) => {
    const request = route.request();
    if (request.method() === 'POST') { const body = request.postDataJSON(); created = body.username === 'new-account' && !('role' in body) && typeof body.password === 'string' && body.password.length >= 12; records = [...records, { username: body.username, active: true }]; return json(route, records[1], 201); }
    if (request.method() === 'PATCH') { changed = request.postDataJSON().active === false && new URL(request.url()).pathname === '/api/users/new-account'; records = records.map((item) => item.username === 'new-account' ? { ...item, active: false } : item); return json(route, records[1]); }
    assert.equal(new URL(request.url()).pathname, '/api/users'); return json(route, records);
  });
  try {
    await page.getByRole('cell', { name: 'fixture-account', exact: true }).waitFor();
    await capture(page, 'auth-users.png');
    await page.getByRole('button', { name: '新建用户', exact: true }).click();
    await page.getByRole('textbox', { name: '用户名', exact: true }).fill('new-account');
    await page.locator('input[type="password"]').fill(randomUUID());
    await page.locator('.arco-drawer').getByRole('button', { name: '创建', exact: true }).click();
    await page.locator('.arco-drawer').waitFor({ state: 'hidden' }); assert.equal(created, true);
    await page.getByRole('textbox', { name: '搜索用户名', exact: true }).fill('new-account');
    assert.equal(await page.getByRole('cell', { name: 'fixture-account', exact: true }).count(), 0);
    await page.getByRole('button', { name: '停用', exact: true }).click();
    await page.getByRole('button', { name: '恢复', exact: true }).waitFor(); assert.equal(changed, true);
    assert.equal(await page.locator('input[type="password"]').count(), 0);
  } finally { await page.close(); }
});

test('platform reviewers can view their own application and approve another user after seeing both originals', async () => {
  const ownRow = { username: 'ui-fixture', active: true };
  const reviewUrl = '/api/v1/platform/users/' + row.username + '/identity-verification';
  const queueUrl = '/api/v1/platform/users/identity-verification';
  const ownReviewUrl = '/api/v1/platform/users/' + ownRow.username + '/identity-verification';
  const submittedAt = '2026-11-29T08:00:00Z';
  const facts = {
    legalName: '示例用户',
    identityBirthDate: '1990-01-01',
    identityNumber: '000000199001010015',
    identityAddress: '示例地址',
  };
  const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jPioAAAAASUVORK5CYII=', 'base64');
  const readSides = new Set();
  let decision;
  const page = await open('users', (route) => {
    const path = new URL(route.request().url()).pathname;
    if (path === '/api/users') return json(route, [row, ownRow]);
    if (path === queueUrl) return json(route, [{
      username: row.username,
      status: decision ? 'APPROVED' : 'PENDING',
    }, { username: ownRow.username, status: 'PENDING' }]);
    if (path === ownReviewUrl) return json(route, { status: 'PENDING', submittedAt, revision: 1 });
    if (path.startsWith(ownReviewUrl + '/1/documents/')) {
      return route.fulfill({ contentType: 'image/png', body: png });
    }
    if (path === reviewUrl) return json(route, { status: 'PENDING', submittedAt, revision: 1 });
    if (path.startsWith(reviewUrl + '/1/documents/')) {
      readSides.add(path.split('/').at(-1));
      return route.fulfill({ contentType: 'image/png', body: png });
    }
    if (path === reviewUrl + '/approve') {
      decision = route.request().postDataJSON();
      return json(route, { status: 'APPROVED', submittedAt, ...decision });
    }
    return json(route, null, 404);
  }, '', {
    'identity.platform.identityQueue': true,
    'identity.platform.approveIdentity': true,
    'identity.platform.rejectIdentity': true,
  });
  try {
    await page.getByRole('button', { name: '查看实名资料', exact: true }).click();
    await page.getByText('这是你的实名认证申请，请由其他有审核权限的平台管理员处理。', { exact: true }).waitFor();
    await page.getByRole('img', { name: '身份证人像面', exact: true }).waitFor();
    assert.equal(await page.getByRole('button', { name: '通过并保存实名档案', exact: true }).count(), 0);
    assert.equal(await page.getByRole('button', { name: '退回并允许重新提交', exact: true }).count(), 0);
    await page.getByRole('button', { name: '返回平台用户列表', exact: true }).click();
    await page.getByRole('button', { name: '查看审核' }).click();
    await page.getByLabel('法定姓名', { exact: true }).fill(facts.legalName);
    await page.getByLabel('身份证出生日期', { exact: true }).fill(facts.identityBirthDate);
    await page.getByLabel('身份证号码', { exact: true }).fill(facts.identityNumber);
    await page.getByLabel('身份证地址', { exact: true }).fill(facts.identityAddress);
    await page.getByRole('button', { name: '通过并保存实名档案' }).click();
    await page.getByText('审核通过，实名档案已保存', { exact: true }).waitFor();
    assert.deepEqual(readSides, new Set(['portrait', 'emblem']));
    assert.deepEqual(decision, { revision: 1, ...facts });
    await page.getByText(facts.identityAddress, { exact: true }).waitFor();
    await page.getByRole('button', { name: '返回平台用户列表' }).click();
    await page.getByText('已认证', { exact: true }).waitFor();
    assert.equal(await page.getByText(facts.identityNumber, { exact: true }).count(), 0);
  } finally {
    await page.close();
  }
});

test('user conflict keeps the form but never displays rejected password details or stores the password', async () => {
  const password = randomUUID();
  let writes = 0;
  const page = await open('users', (route) => {
    if (route.request().method() !== 'POST') return json(route, [row]);
    if (++writes === 1) return route.fulfill({ status: 409, contentType: 'application/json', body: JSON.stringify(failureEnvelope({ code: 30001, message: password, requestId: 'identity-conflict', violations: [{ rejectedValue: password }] })) });
    return json(route, row, 201);
  });
  try {
    await page.getByRole('button', { name: '新建用户', exact: true }).click();
    await page.getByRole('textbox', { name: '用户名', exact: true }).fill('duplicate-account');
    const input = page.locator('input[type="password"]'); await input.fill(password);
    const submit = page.locator('.arco-drawer').getByRole('button', { name: '创建', exact: true }); await submit.click();
    await page.getByText('用户已存在或数据发生冲突，请保留表单并核对后重试 (identity-conflict)', { exact: true }).first().waitFor();
    assert.equal(await page.getByRole('textbox', { name: '用户名', exact: true }).inputValue(), 'duplicate-account');
    assert.equal((await input.inputValue()) === password, true);
    assert.equal((await page.locator('body').innerText()).includes(password), false);
    assert.equal(await page.evaluate((value) => [...Object.values(localStorage), ...Object.values(sessionStorage)].some((item) => item.includes(value)), password), false);
    await submit.click(); await page.locator('.arco-drawer').waitFor({ state: 'hidden' }); assert.equal(writes, 2);
  } finally { await page.close(); }
});

test('invalid user input submits nothing and read-only identities have no account mutations', async () => {
  let writes = 0;
  const page = await open('users', (route) => { if (route.request().method() !== 'GET') writes++; return json(route, [row]); });
  try {
    await page.getByRole('button', { name: '新建用户', exact: true }).click();
    await page.getByRole('textbox', { name: '用户名', exact: true }).fill('new-account');
    await page.locator('input[type="password"]').fill(randomUUID().slice(0, 8));
    await page.locator('.arco-drawer').getByRole('button', { name: '创建', exact: true }).click();
    await page.getByText('密码需要 12–200 个字符', { exact: true }).waitFor(); assert.equal(writes, 0);
  } finally { await page.close(); }
  const reader = await open('users', (route) => json(route, [row]), '?readOnly=1');
  try { await reader.getByRole('cell', { name: row.username, exact: true }).waitFor(); assert.equal(await reader.getByRole('button', { name: '新建用户', exact: true }).count(), 0); assert.equal(await reader.getByRole('button', { name: '停用', exact: true }).count(), 0); }
  finally { await reader.close(); }
});

test('user creation protects dirty cancellation, navigation and a pending request', async () => {
  let started, release;
  const pending = new Promise((resolve) => { started = resolve; }); const deferred = new Promise((resolve) => { release = resolve; });
  const page = await open('users', async (route) => { if (route.request().method() === 'POST') { started(); await deferred; return json(route, row, 201); } return json(route, [row]); });
  try {
    await page.getByRole('button', { name: '新建用户', exact: true }).click();
    const username = page.getByRole('textbox', { name: '用户名', exact: true }); await username.fill('draft-account');
    const drawer = page.locator('.arco-drawer'); await drawer.getByRole('button', { name: '取消', exact: true }).click();
    await page.getByRole('button', { name: '继续编辑', exact: true }).click(); await page.locator('.arco-modal-wrapper').waitFor({ state: 'hidden' });
    assert.equal(await username.inputValue(), 'draft-account');
    const dialog = page.waitForEvent('dialog'); const click = page.getByRole('link', { name: '离开测试页' }).dispatchEvent('click'); await (await dialog).dismiss(); await click;
    await page.locator('input[type="password"]').fill(randomUUID()); await drawer.getByRole('button', { name: '创建', exact: true }).click(); await pending;
    assert.equal(await drawer.getByRole('button', { name: '创建', exact: true }).isDisabled(), true); assert.equal(await drawer.getByRole('button', { name: '取消', exact: true }).isDisabled(), true);
    await page.getByRole('link', { name: '离开测试页' }).dispatchEvent('click'); assert.equal(new URL(page.url()).pathname, '/__identity/users');
  } finally { release(); await page.close(); }
});

test('denied user reload removes previously displayed accounts and retains request correlation', async () => {
  let reads = 0;
  const page = await open('users', (route) => ++reads === 1 ? json(route, [row]) : json(route, null, 403));
  try { await page.getByRole('cell', { name: row.username, exact: true }).waitFor(); await page.getByRole('button', { name: '刷新', exact: true }).click(); await page.getByText('无权管理认证用户 (identity-conflict)', { exact: true }).waitFor(); assert.equal(await page.getByRole('cell', { name: row.username, exact: true }).count(), 0); }
  finally { await page.close(); }
});

const grants = ['departments.create','departments.edit','departments.delete','departments.staff','roster.add','roster.groups','roster.remove','members.disable','members.enable','roles.assign'];
const departmentSnapshot = (name = '工程部') => ({
  version: 8, all: true,
  writable: Object.fromEntries(['create','edit','delete','staff'].map((op) => [op,{all:true,ids:[]}])),
  departments: [{id:'unit',name,parentId:null,sortOrder:0,enabled:true},{id:'child',name:'后端组',parentId:'unit',sortOrder:0,enabled:true}],
  people: [{username:'ada',displayName:'艾达',active:true},{username:'bob',displayName:'鲍勃',active:true}],
  memberships: [{username:'ada',departmentId:'child',primary:true,leader:false}]
});
async function openDirectory(path, handler, query='') {
  return open(path, route => {
    const url = new URL(route.request().url());
    if(url.pathname.endsWith('/authorization/operations')) return json(route, {actions: Object.fromEntries(grants.map(key => [key,!query.includes('readOnly')]))});
    return handler(route,url);
  },query);
}

test('department tree filters unassigned, direct and descendant members, and confirms staffing per department', async () => {
  const directory=departmentSnapshot();
  const writes=[];
  const page=await openDirectory('organization',(route,url)=>{
    if(route.request().method()==='PUT') {
      writes.push({path:url.pathname,body:route.request().postDataJSON(),version:route.request().headers()['if-match']});
      return json(route,{saved:true});
    }
    return json(route,directory);
  });
  try {
    const tree=page.getByRole('tree',{name:'企业部门'});
    await tree.getByText('工程部',{exact:true}).click();
    assert.equal(await page.getByRole('cell',{name:'艾达'}).count(),0);
    await page.getByText('包含下级部门',{exact:true}).click();
    await page.getByRole('cell',{name:'艾达'}).waitFor();
    await tree.getByText('后端组',{exact:true}).click();
    await page.getByRole('button',{name:'指定负责人',exact:true}).click();
    const modal=page.getByRole('dialog');
    await modal.locator('.arco-btn-secondary').click();
    assert.equal(writes.length,0);
    await page.getByRole('button',{name:'指定负责人',exact:true}).click();
    await modal.locator('.arco-btn-primary').click(); await modal.waitFor({state:'hidden'});
    assert.deepEqual(writes,[{path:'/api/v1/enterprises/tenant-a/departments/child/members/ada',body:{action:'LEADER',newPrimaryId:null},version:'"8"'}]);
    await tree.getByText('企业组织机构',{exact:true}).click();
    await page.locator('label.arco-checkbox').filter({hasText:'未分配部门'}).click();
    await page.getByRole('cell',{name:'鲍勃'}).waitFor();
    assert.equal(await page.getByRole('cell',{name:'艾达'}).count(),0);
  }finally{await page.close();}
});

test('department metadata keeps a rejected versioned draft and read-only operators see no writes', async()=>{
  const page=await openDirectory('organization',(route)=>route.request().method()==='PUT'?json(route,null,412):json(route,departmentSnapshot()));
  try{
    await page.getByRole('tree').getByText('工程部',{exact:true}).click();
    await page.getByRole('button',{name:'编辑部门'}).click();
    const modal=page.getByRole('dialog'); const field=modal.getByLabel('部门名称');
    await field.fill('工程中心');await modal.locator('.arco-btn-primary').click();
    await modal.getByText(/controlled failure/).waitFor();assert.equal(await field.inputValue(),'工程中心');
  }finally{await page.close();}
  const reader=await openDirectory('organization',route=>json(route,departmentSnapshot()),'?readOnly=1');
  try{
    await reader.getByRole('tree').getByText('工程部',{exact:true}).click();
    assert.equal(await reader.getByRole('button',{name:'编辑部门'}).count(),0);
    assert.equal(await reader.getByRole('button',{name:'添加成员'}).count(),0);
  }finally{await reader.close();}
});

test('switching enterprises ignores late department responses and clears selections', async()=>{
  let resume,started;const pending=new Promise(r=>{started=r});const delay=new Promise(r=>{resume=r});
  const page=await openDirectory('organization',async(route,url)=>{
    if(url.pathname.includes('/tenant-a/')) {started();await delay;return json(route,departmentSnapshot('旧企业部门'));}
    return json(route,departmentSnapshot('新企业部门'));
  });
  try{
    await pending;await page.evaluate(()=>window.selectFixtureEnterprise('tenant-b'));
    await page.getByRole('tree').getByText('新企业部门',{exact:true}).waitFor();resume();
    await page.waitForTimeout(100);assert.equal(await page.getByText('旧企业部门',{exact:true}).count(),0);
  }finally{resume();await page.close();}
});

test('enterprise users share roster tabs and isolate status updates to the selected membership',async()=>{
  const person={username:'ada',displayName:'艾达',active:true,memberId:'member-a'};
  const writes=[];
  const page=await openDirectory('enterprise/users',(route,url)=>{
    if(route.request().method()==='POST'){writes.push(url.pathname);person.active=false;return json(route,{});}
    return json(route,{people:[person],memberRevision:'members-v1',version:1,groups:[],roles:[],assignments:[]});
  });
  try{
    for(const tab of ['成员','用户组','角色']) await page.getByRole('tab',{name:tab,exact:true}).waitFor();
    await page.getByRole('button',{name:'停用',exact:true}).click();const modal=page.getByRole('dialog');
    await modal.getByRole('button',{name:'确认停用'}).click();
    await page.getByRole('button',{name:'启用',exact:true}).waitFor();
    assert.deepEqual(writes,['/api/v1/enterprises/tenant-a/members/member-a:disable']);
  }finally{await page.close();}
});

test('changing group and direct role rosters preserves other assignments and writes only to the active enterprise',async()=>{
  const person={username:'ada',displayName:'艾达',active:true,memberId:'member-a'};
  const group={id:'quality',name:'质量组',administrators:[]};
  const data={people:[person],version:4,groups:[group],roles:[{roleId:'review',name:'审核员',status:'ACTIVE'}],assignments:[{username:'ada',version:3,roleId:'existing'}]};
  const writes=[];
  const page=await openDirectory('enterprise/users',(route,url)=>{
    const req=route.request();
    if(req.method()==='PUT'){
      const body=req.postDataJSON();writes.push([url.pathname,req.headers()['if-match'],body]);
      if(url.pathname.includes('/user-groups/'))group.administrators=body.administrators.map(p=>p.username);
      else data.assignments=body.roleIds.map(roleId=>({username:'ada',version:4,roleId}));
      data.version++;
    }
    return json(route,data);
  });
  try{
    for(const kind of ['用户组','角色']){
      await page.getByRole('tab',{name:kind,exact:true}).click();
      await page.getByRole('button',{name:'分配成员',exact:true}).click();
      const modal=page.getByRole('dialog');
      await modal.getByRole('row').filter({has:page.getByRole('cell',{name:'ada',exact:true})}).locator('label.arco-checkbox').click();
      await modal.getByRole('button',{name:'确认分配'}).click();await modal.waitFor({state:'hidden'});
    }
    assert.deepEqual(writes,[
      ['/api/v1/enterprises/tenant-a/user-roster/user-groups/quality','"4"',{administrators:[{username:'ada'}]}],
      ['/api/v1/enterprises/tenant-a/users/ada/roles','"3"',{roleIds:['existing','review']}],
    ]);
  }finally{await page.close();}
});

test('platform qualification allows authorized user creation', async () => {
  const page = await open('users', (route) => json(route, [row]));
  try {
    await page.getByRole('cell', { name: row.username, exact: true }).waitFor();
    assert.equal(await page.getByRole('button', { name: '新建用户', exact: true }).count(), 1);
  } finally { await page.close(); }
});
test('platform-qualified account management is independent of Sample membership', async () => {
  const page = await open('users', (route) => json(route, [row]), '?inactiveSample=1');
  try {
    await page.getByRole('cell', { name: row.username, exact: true }).waitFor();
    assert.equal(await page.getByRole('button', { name: '新建用户', exact: true }).count(), 1);
  } finally { await page.close(); }
});
test('unloading the authenticated identity hides previously granted account actions', async () => {
  const page = await open('users', (route) => json(route, [row]));
  try {
    const create = page.getByRole('button', { name: '新建用户', exact: true });
    await create.waitFor();
    await page.evaluate(async () => { await window.__summerOidcManager.removeUser(); });
    await create.waitFor({ state: 'hidden' });
  } finally { await page.close(); }
});
