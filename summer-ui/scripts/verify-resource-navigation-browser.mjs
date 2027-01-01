import assert from 'node:assert/strict';
import { before, after, test } from 'node:test';
import { mkdir, writeFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { createServer } from 'vite';
import { chromium } from 'playwright-core';

const clientCode = process.env.VITE_MENU_CLIENT_CODE || 'web';
const output = process.env.MANAGEMENT_SCREENSHOTS || fileURLToPath(
  new URL('../../.scratch/access-control-navigation-20261121/', import.meta.url)
);
let vite, browser, origin;
before(async () => {
  await mkdir(output, { recursive: true });
  vite = await createServer({
    root: fileURLToPath(new URL('..', import.meta.url)),
    cacheDir: 'node_modules/.vite-resource-navigation',
    logLevel: 'error',
    server: { port: 0, strictPort: false },
    plugins: [
      {
        name: 'resource-navigation-fixture',
        configureServer(server) {
          server.middlewares.use(async (req, res, next) => {
            if (!req.headers.accept?.includes('text/html')) return next();
            res.setHeader('Content-Type', 'text/html');
            res.end(
              await server.transformIndexHtml(
                req.url,
                '<div id="root"></div><script type="module" src="/scripts/fixtures/resource-navigation.tsx"></script>'
              )
            );
          });
        },
      },
    ],
  });
  await vite.listen();
  origin = `http://127.0.0.1:${vite.httpServer.address().port}`;
  browser = await chromium.launch({
    headless: true,
    executablePath:
      process.env.CHROME_PATH ||
      '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
  });
});
after(async () => {
  console.log('Closing navigation fixture browser');
  await browser?.close();
  console.log('Closing navigation fixture server');
  vite?.httpServer.closeAllConnections();
  await vite?.close();
  console.log('Navigation fixture closed');
});

async function capture(page, grants, errors, calls) {
  await writeFile(
    output + grants + '-diagnostics.json',
    JSON.stringify(
      {
        errors,
        calls,
        text: await page.locator('body').innerText(),
        menu: await page
          .locator('.arco-layout-sider')
          .innerHTML()
          .catch(() => ''),
      },
      null,
      2
    )
  );
  await page.screenshot({ path: output + grants + '-last-page.png' });
}

async function open(path, grants, catalog, options = {}) {
  const page = await browser.newPage({
    viewport: { width: 1440, height: 960 },
    ...options,
  });
  page.setDefaultTimeout(10000);
  const errors = [],
    calls = [];
  page.on('pageerror', (error) => errors.push(error.message));
  if (catalog) await page.routeWebSocket(/\/ws\/v1\/agent-executions/, socket => socket.close());
  await page.route('**/api/**', async (route) => {
    const req = route.request(),
      url = new URL(req.url());
    calls.push({ path: url.pathname, method: req.method() });
    const platform = url.pathname.includes('/platform/');
    let data = {
      items: [],
      total: 0,
      page: 0,
      size: 10,
      revision: 1,
      complete: true,
      issues: [],
    };
    if (url.pathname.endsWith('/profile/messages/events')) {
      return route.fulfill({ status: 204 });
    }
    if (url.pathname.endsWith('/authorization/navigation')) {
      assert.equal(url.searchParams.get('clientCode'), clientCode);
      // The editor also probes the platform mode with just the primary client.
      // The initial shell navigation in each domain must request both clients.
      if (clientCode === 'web' && calls.filter(call => call.path === url.pathname).length === 1)
        assert.equal(url.searchParams.get('businessClientCode'), 'web-business');
      // Resolve after the first layout render to exercise asynchronous ancestor expansion.
      await new Promise((resolve) => setTimeout(resolve, 50));
      const allowed =
        grants === 'both' ||
        (platform ? grants === 'platform' : grants === 'tenant');
      data = {
        engineMode: 'MANAGED',
        manifestVersion: 9,
        items: catalog ? catalog(platform) : allowed
          ? [
              'catalog-operations',
              'roles',
              'permissions',
              'interface-resources',
              'menu-manifest',
              ...(path.startsWith('/dictionary/') ? ['dictionary/manage', 'dictionary/groups'] : []),
            ].map((menuId, index) => ({
              menuId,
              path: '/' + menuId,
              parentMenuId: menuId === 'catalog-operations' ? undefined : 'catalog-operations',
              titleKey: {'catalog-operations':'业务设置', roles:'岗位配置', permissions:'权限管理',
                'interface-resources':'接口资源', 'menu-manifest':'菜单管理',
                'dictionary/manage':'字典管理', 'dictionary/groups':'字典组管理'}[menuId],
              clientCode,
              enabled: true,
              pageEligible: true,
              navOnly: false,
              sortOrder: index,
              version: 1,
              actions: [],
            }))
          : [],
      };
    } else if (url.pathname.endsWith('/agent-runtimes') || url.pathname.endsWith('/runtime-connections')) {
      data = [];
    } else if (url.pathname.endsWith('/agent-executions')) {
      data = { sessions: [], projects: [], available: false };
    } else if (url.pathname.endsWith('/authorization/operations')) {
      data = {
        actions: Object.fromEntries(
          (url.searchParams.get('actions') || '')
            .split(',')
            .map((action) => [action, true])
        ),
      };
    } else if (/\/authorization\/menu-(layout|manifest)$/.test(url.pathname)) {
      data = { engineMode: 'MANAGED', manifestVersion: 9, items: [] };
    } else if (
      url.pathname === '/api/v1/platform/dictionaries' ||
      url.pathname.endsWith('/data-resources') ||
      url.pathname === '/api/message/list'
    ) {
      data = [];
    }
    await route.fulfill({
      contentType: 'application/json',
      body: JSON.stringify(
        url.pathname === '/api/message/list'
          ? data
          : { code: 10000, data, requestId: 'resource-navigation-fixture' }
      ),
    });
  });
  await page.goto(`${origin}${path}?grants=${grants}`);
  const menu = page.locator('.arco-layout-sider .arco-menu');
  return { page, menu, calls, errors };
}

const item = (menuId, titleKey, extra = {}) => ({
  menuId, titleKey, path: '/' + menuId, enabled: true, pageEligible: true, clientCode,
  actions: [], sortOrder: 10, version: 1, ...extra,
});

test('settings reopens multi-dimensional analysis and keeps the sidebar usable', async () => {
  const analysis = 'visualization/multi-dimension-data-analysis';
  const { page, menu, errors, calls } = await open('/page-settings', 'both', platform => platform
    ? [item('page-settings', 'settings.title'), item(analysis, '多维数据分析')]
    : [item('agent-execution', '智能体', { clientCode: 'web-business' })]);
  try {
    const header = page.locator('header').first();
    const content = page.locator('.arco-layout-content');
    const loaded = process.env.VITE_ENABLE_MOCK === 'false' ? '当前环境未启用示例数据' : '数据总览';
    await menu.getByText('多维数据分析', { exact: true }).click();
    await content.getByText(loaded, { exact: true }).waitFor();
    await header.getByRole('button', { name: '智能体', exact: true }).click();
    await page.waitForURL(origin + '/agent-execution');
    await header.getByRole('button', { name: '设置', exact: true }).click();
    await page.waitForURL(origin + '/' + analysis);
    await content.getByText(loaded, { exact: true }).waitFor();
    await menu.getByText('页面设置', { exact: true }).click();
    await page.getByRole('button', { name: '复制配置' }).waitFor();
    assert.equal(calls.some(call => call.path.startsWith('/api/multi-dimension/')), false);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('settings keeps navigation available if a page module fails', async () => {
  const analysis = 'visualization/multi-dimension-data-analysis';
  const { page, menu } = await open('/page-settings', 'both', platform => platform
    ? [item('page-settings', 'settings.title'), item(analysis, '多维数据分析')]
    : []);
  try {
    await page.route(url => url.pathname.endsWith('/' + analysis + '/index.tsx'),
      route => route.abort('failed'));
    await menu.getByText('多维数据分析', { exact: true }).click();
    await page.getByText(/当前页面加载失败/).waitFor();
    await menu.getByText('页面设置', { exact: true }).click();
    await page.getByRole('button', { name: '复制配置' }).waitFor();
    assert.equal(await page.getByText(/当前页面加载失败/).count(), 0);
  } finally {
    await page.close();
  }
});

test('top-level business pages, independent settings, mobile navigation and revocation', async () => {
  const folder = {navOnly:true, pageEligible:false};
  let grantPage = true;
  const catalog = (platform) => platform ? [
    item('system-management','系统管理',folder),
    item('menu-manifest','菜单管理',{parentMenuId:'system-management',sortOrder:1}),
    ...(grantPage ? [item('page-settings','settings.title',{parentMenuId:'system-management'})] : []),
  ] : [
    item('agent-management','运行时管理'),
    item('agent-execution','智能体',{clientCode:'web-business'}),
    item('roles','岗位配置',{clientCode:'web-business',sortOrder:25}),
  ];
  const { page, menu, errors } = await open('/dashboard/workplace','both',catalog);
  try {
    const header = page.locator('header').first();
    const agent = header.getByRole('button',{name:'智能体',exact:true});
    const settings = header.getByRole('button',{name:'设置',exact:true});
    await page.waitForURL(origin + '/agent-execution');
    await agent.waitFor();
    assert.equal(await agent.getAttribute('aria-current'),'page');
    assert.equal(await settings.textContent(), '');
    assert.equal(await settings.locator('svg').count(), 1);
    assert.ok(await settings.evaluate((button) => button.classList.contains('arco-btn-shape-circle')));
    assert.equal(await menu.count(),0);
    await settings.click();
    await page.waitForURL(origin + '/page-settings');
    assert.equal(await settings.getAttribute('aria-current'), 'page');
    await menu.getByText('运行时管理',{exact:true}).click();
    await page.waitForURL(origin + '/agent-management');
    await menu.getByText('运行时管理',{exact:true}).waitFor();
    assert.equal(await menu.getByText('Agent 管理',{exact:true}).count(),0);
    assert.equal(await menu.getByText('智能体',{exact:true}).count(),0);
    await menu.getByText('系统管理',{exact:true}).click();
    await menu.getByText('页面设置',{exact:true}).click();
    await page.waitForURL(origin + '/page-settings');
    await page.getByRole('button',{name:'复制配置'}).waitFor();
    await agent.click();
    await page.waitForURL(origin + '/agent-execution');
    await page.reload();
    await settings.click();
    await page.waitForURL(origin + '/page-settings');
    await page.setViewportSize({width:320,height:740});
    await page.getByRole('button',{name:'打开导航菜单'}).click();
    await page.getByRole('dialog',{name:'导航菜单'}).getByText('页面设置',{exact:true}).waitFor();
    await page.keyboard.press('Escape');
    await page.getByRole('dialog',{name:'导航菜单'}).waitFor({state:'hidden'});
    await header.getByRole('button', { name: '业务菜单', exact: true }).click();
    const drawer = page.getByRole('dialog', { name: '业务菜单' });
    assert.equal(await drawer.getByRole('textbox').count(), 0);
    await drawer.getByRole('button', { name: '岗位配置' }).click();
    await page.waitForURL(origin + '/roles');
    await drawer.waitFor({ state: 'hidden' });
    assert.equal(await page.getByRole('button',{name:'打开导航菜单'}).count(),0);
    await page.setViewportSize({width:1440,height:900});
    await agent.click();
    await page.waitForURL(origin + '/agent-execution');
    grantPage = false;
    await page.reload();
    await settings.click();
    await page.waitForURL(origin + '/agent-management');
    assert.equal(await menu.getByText('页面设置',{exact:true}).count(),0);
    assert.deepEqual(errors,[]);
  } catch (error) {
    await capture(page, 'areas', errors, []);
    throw error;
  } finally {
    await page.close();
  }
});

test('agent directory opens a desktop sidebar and keeps both pages in the mobile left drawer', async () => {
  const clientCode = 'web-business';
  const parentMenuId = 'agent-management-directory';
  const pages = [
    item('agent-execution', '智能体会话', { clientCode, parentMenuId }),
    item('agent-management', '运行时管理', { clientCode, parentMenuId, sortOrder: 20 }),
  ];
  const { page, menu, errors } = await open('/page-settings', 'both', platform => platform
    ? [item('page-settings', 'settings.title')]
    : [item(parentMenuId, '智能体', { clientCode, navOnly: true, pageEligible: false }), ...pages]
  );
  try {
    const entry = page.locator('header').getByRole('button', { name: '智能体', exact: true });
    await entry.waitFor();
    assert.equal(await entry.getAttribute('aria-haspopup'), null);
    assert.equal(await menu.getByText('运行时管理').count(), 0);
    await entry.click();
    await page.waitForURL(origin + '/agent-execution');
    await page.locator('#execution-session-list').waitFor();
    const labels = pages.map(page => page.titleKey);
    assert.deepEqual((await menu.getByRole('menuitem').allInnerTexts()).map(t => t.trim()), labels);
    await menu.getByRole('menuitem', { name: '运行时管理' }).click();
    await page.waitForURL(origin + '/agent-management');
    await page.getByText('暂无运行时', { exact: true }).waitFor();
    await menu.locator('[aria-current="page"]').filter({ hasText: '运行时管理' }).waitFor();
    await page.setViewportSize({ width: 390, height: 844 });
    await menu.waitFor({ state: 'detached' });
    await page.getByRole('button', { name: '智能体 · 业务菜单' }).click();
    const drawer = page.getByRole('dialog', { name: '业务菜单' });
    const group = drawer.getByRole('group', { name: '智能体' });
    await group.waitFor();
    assert.deepEqual(await group.getByRole('button').allInnerTexts(), labels);
    await group.getByRole('button', { name: '智能体会话' }).click();
    await page.waitForURL(origin + '/agent-execution');
    await drawer.waitFor({ state: 'hidden' });
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test('agent navigation follows each sidebar and honors published icons, labels and access', async () => {
  const agent = item('agent-execution', '智能体', {
    clientCode: 'web-business', parentMenuId: 'agent-management-directory', iconKey: '',
  });
  const folder = item('agent-management-directory', 'Agent 管理', {
    navOnly: true, pageEligible: false,
  });
  const { page, errors } = await open('/agent-execution', 'both', (platform) =>
    platform ? [item('page-settings', 'settings.title')] : [folder, agent]
  );
  const nav = page.getByRole('navigation', { name: '业务菜单' });
  const entry = nav.getByRole('button');
  const settings = page.getByRole('button', { name: '设置', exact: true });
  const sessions = '#execution-session-list';
  const sidebar = '.arco-layout-sider';
  async function aligned(selector, width) {
    await page.waitForFunction(({selector, width}) => {
      const edge = document.querySelector(selector)?.getBoundingClientRect();
      const button = document.querySelector('header nav button')?.getBoundingClientRect();
      return edge && button && (width === undefined || edge.width === width) &&
        Math.abs(edge.right - button.left) < 1;
    }, {selector, width});
    assert.equal(await nav.evaluate(el => el.scrollWidth - el.clientWidth), 0);
  }
  try {
    await entry.locator('svg[viewBox="0 0 24 24"][aria-hidden="true"]').waitFor();
    await aligned(sessions);
    const resize = page.getByRole('separator', { name:'调整会话栏宽度' });
    await resize.press('End');
    await aligned(sessions, 480);
    await page.setViewportSize({width:390, height:844});
    await page.locator(sessions).waitFor({state:'detached'});
    await entry.locator('svg').waitFor();
    await page.setViewportSize({width:1440, height:960});
    await aligned(sessions, 480);
    await settings.click();
    await aligned(sidebar);
    const grip = page.getByRole('separator',{name:'调整左侧菜单宽度'});
    await grip.press('ArrowRight');
    await aligned(sidebar, Number(await grip.getAttribute('aria-valuenow')));
    await page.getByRole('button', {name:'收起左侧菜单'}).click();
    await aligned(sidebar, 48);
    await page.getByRole('button', {name:'展开左侧菜单'}).click();
    await grip.press('End');
    await aligned(sidebar, Number(await grip.getAttribute('aria-valuemax')));
    agent.titleKey = '工作助手';
    agent.iconKey = 'platform-management-files';
    await page.reload();
    await nav.getByRole('button', { name: '工作助手' }).locator('svg.arco-icon-folder').waitFor();
    agent.iconKey = 'none';
    await page.reload();
    await entry.waitFor();
    assert.equal(await entry.locator('svg').count(), 0);
    for (const denied of [{enabled:false}, {pageEligible:false}]) {
      Object.assign(agent, {enabled:true, pageEligible:true}, denied);
      await page.reload();
      await settings.waitFor();
      assert.equal(await nav.count(), 0);
    }
    agent.pageEligible = true;
    folder.enabled = false;
    await page.reload();
    await settings.waitFor();
    assert.equal(await nav.count(), 0);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('published client groups drive the settings headings, desktop dropdown and mobile drawer', async () => {
  const tools = { groupId:'tools', name:'工作工具', sortOrder:30, clientCode:'web-business' };
  const admin = { groupId:'admin', name:'偏好管理', sortOrder:10, clientCode };
  const catalog = platform => platform ? [
    item('page-settings','settings.title',{group:admin}),
    item('system-messages','系统消息',{group:null}),
  ] : [
    item('agent-execution','智能体',{group:tools,clientCode:tools.clientCode,iconKey:'agent-execution'}),
    item('roles','角色管理',{group:tools,clientCode:tools.clientCode,sortOrder:20}),
  ];
  const {page,menu,errors} = await open('/page-settings','both',catalog);
  try {
    await menu.getByText('偏好管理',{exact:true}).waitFor();
    assert.deepEqual(await menu.locator('.arco-menu-group-title').allInnerTexts(),['偏好管理']);
    await menu.getByText('系统消息',{exact:true}).waitFor();
    const nav = page.getByRole('navigation',{name:'业务菜单'});
    await nav.getByRole('button',{name:'工作工具'}).click();
    const agent = page.getByRole('menuitem',{name:'智能体',exact:true});
    await agent.locator('svg[aria-hidden="true"]').waitFor();
    await agent.click();
    await page.waitForURL(origin+'/agent-execution');
    await page.setViewportSize({width:390,height:844});
    await nav.getByRole('button',{name:'智能体 · 业务菜单'}).click();
    const drawer=page.getByRole('dialog',{name:'业务菜单'});
    await drawer.getByRole('group',{name:'工作工具'}).getByRole('button',{name:'角色管理'}).click();
    await page.waitForURL(origin+'/roles');
    assert.deepEqual(errors,[]);
  } finally { await page.close(); }
});

test('mobile entry follows the number of accessible pages inside one business directory', async () => {
  let count = 2;
  const catalog = (platform) => platform ? [item('page-settings', 'settings.title')] : [
    item('work', '工作空间', { clientCode: 'web-business', navOnly: true, pageEligible: false }),
    item('agent-execution', '智能体', { clientCode: 'web-business', parentMenuId: 'work', pageEligible: count > 0 }),
    item('agent-management', '运行时管理', { clientCode: 'web-business', parentMenuId: 'work', pageEligible: count > 1 }),
  ];
  const { page, errors } = await open('/page-settings', 'both', catalog, {
    viewport: { width: 390, height: 844 },
  });
  try {
    const header = page.locator('header').first();
    const nav = header.getByRole('navigation', { name: '业务菜单' });
    const settings = header.getByRole('button', { name: '设置', exact: true });
    await nav.getByRole('button', { name: '业务菜单' }).click();
    const drawer = page.getByRole('dialog', { name: '业务菜单' });
    await drawer.getByRole('group', { name: '工作空间' }).waitFor();
    await page.mouse.click(380, 300);
    await drawer.waitFor({ state: 'hidden' });

    count = 1;
    await page.reload();
    const direct = nav.getByRole('button', { name: '智能体', exact: true });
    assert.equal(await direct.getAttribute('aria-haspopup'), null);
    await direct.click();
    await page.waitForURL(origin + '/agent-execution');
    await settings.click();
    await page.waitForURL(origin + '/page-settings');

    count = 0;
    await page.reload();
    await settings.waitFor();
    assert.equal(await nav.count(), 0);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('mobile business navigation scales to long grouped catalogs and keeps the last page reachable', async () => {
  const business = { clientCode: 'web-business' };
  const longTitle = 'CustomerOrdersAndSupportTickets'.repeat(3);
  const catalog = (platform) => platform ? [
    item('page-settings', 'settings.title'),
    item('system-messages', '系统消息'),
  ] : [
    item('agent-execution', '智能体', business),
    item('team', '团队协作', { ...business, navOnly: true, pageEligible: false, sortOrder: 20 }),
    ...['enterprise/users', 'organization', 'enterprise/user-groups', 'roles'].map((id, index) =>
      item(id, ['成员管理', '部门管理', '用户组管理', '岗位配置'][index], { ...business, parentMenuId: 'team', sortOrder: index })),
    item('messages', '不可访问', { ...business, parentMenuId: 'team', pageEligible: false }),
    item('tasks', '已停用', { ...business, enabled: false }),
    item('sessions', longTitle, { ...business, sortOrder: 30 }),
    item('agent-management', '运行时管理', { ...business, sortOrder: 40 }),
  ];
  const { page, errors } = await open('/agent-execution', 'both', catalog, {
    viewport: { width: 320, height: 480 }, hasTouch: true,
  });
  try {
    const header = page.locator('header').first();
    const nav = header.getByRole('navigation', { name: '业务菜单' });
    const trigger = nav.getByRole('button', { name: '智能体 · 业务菜单', exact: true });
    const settings = header.getByRole('button', { name: '设置', exact: true });
    const drawer = page.getByRole('dialog', { name: '业务菜单' });
    const search = drawer.getByRole('textbox', { name: '搜索业务菜单' });
    await trigger.waitFor();
    assert.equal(await nav.getByRole('button').count(), 1);
    assert.equal(await settings.textContent(), '');
    assert.ok((await settings.boundingBox()).width >= 44);
    assert.ok(await trigger.locator('span').evaluate(el => el.scrollWidth <= el.clientWidth));
    await trigger.tap();
    await search.waitFor();
    assert.equal(await trigger.getAttribute('aria-expanded'), 'true');
    assert.equal(await drawer.locator('[aria-current="page"]').innerText(), '智能体');
    assert.equal(await drawer.getByText(/不可访问|已停用|页面设置|系统消息/).count(), 0);
    assert.equal(await drawer.getByRole('group', { name: '团队协作' }).getByRole('button').count(), 4);
    const wrapped = drawer.getByRole('button', { name: longTitle });
    assert.ok(await wrapped.evaluate(el => el.scrollWidth <= el.clientWidth));
    assert.ok(await drawer.evaluate(el => el.scrollWidth <= el.clientWidth && el.offsetHeight <= innerHeight));
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
    await search.fill(' 团队 ');
    assert.equal(await drawer.getByRole('group').getByRole('button').count(), 4);
    assert.equal(await wrapped.count(), 0);
    await search.fill('supporttickets');
    await wrapped.waitFor();
    assert.equal(await drawer.getByRole('group').count(), 0);
    await search.fill('没有这样的页面');
    await drawer.getByRole('status').waitFor();
    await page.keyboard.press('Escape');
    await drawer.waitFor({ state: 'hidden' });
    await trigger.press('Enter');
    assert.equal(await search.inputValue(), '');
    await page.setViewportSize({ width: 640, height: 320 });
    await drawer.getByRole('button', { name: '运行时管理' }).tap();
    await page.waitForURL(origin + '/agent-management');
    await drawer.waitFor({ state: 'hidden' });
    const selected = nav.getByRole('button', { name: '运行时管理 · 业务菜单', exact: true });
    await selected.press('Enter');
    const active = drawer.locator('[aria-current="page"]');
    assert.equal(await active.innerText(), '运行时管理');
    await page.waitForFunction(() => {
      const item = document.querySelector('dialog[open] [aria-current="page"]');
      return item && item.getBoundingClientRect().bottom <= innerHeight;
    });
    await page.keyboard.press('Escape');
    await page.waitForFunction(() => document.activeElement?.getAttribute('aria-expanded') === 'false');
    assert.ok(await selected.evaluate(el => document.activeElement === el));
    await selected.tap();
    await page.setViewportSize({ width: 1200, height: 800 });
    await drawer.waitFor({ state: 'hidden' });
    await nav.getByRole('button', { name: '团队协作' }).click();
    await page.getByRole('menuitem', { name: '岗位配置' }).click();
    await page.waitForURL(origin + '/roles');
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('login falls back to the first authorized page when the workplace is unavailable', async () => {
  const { page, menu, errors } = await open('/dashboard/workplace', 'tenant');
  try {
    await page.waitForURL(origin + '/roles');
    await menu.locator('[aria-current="page"]').filter({ hasText: '岗位配置' }).waitFor();
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('resizing the navigation menu keeps the content aligned and restores the expanded width', async () => {
  const { page } = await open('/platform/roles', 'both');
  try {
    const sidebar = page.locator('.arco-layout-sider');
    const grip = sidebar.getByRole('separator', { name: '调整左侧菜单宽度' });
    await grip.waitFor();
    assert.equal(await grip.evaluate(el => getComputedStyle(el, '::after').content), 'none');
    assert.equal(await grip.evaluate(el => getComputedStyle(el).cursor), 'col-resize');
    const original = Number(await grip.getAttribute('aria-valuenow'));
    const bounds = await grip.boundingBox();
    const x = bounds.x + bounds.width / 2;
    const y = bounds.y + bounds.height / 2;
    const expectWidth = (width) => page.waitForFunction((expected) => {
      const sidebar = document.querySelector('.arco-layout-sider');
      return sidebar?.getBoundingClientRect().width === expected &&
        parseFloat(getComputedStyle(sidebar.nextElementSibling).paddingLeft) === expected;
    }, width);
    await page.mouse.move(x, y);
    await page.mouse.down();
    await page.mouse.move(x + 96, y);
    await expectWidth(original + 96);
    await page.mouse.up();
    await page.reload();
    await expectWidth(original + 96);
    await grip.press('ArrowLeft');
    await expectWidth(original + 86);
    await sidebar.getByRole('button', { name: '收起左侧菜单' }).press('Enter');
    await expectWidth(48);
    assert.equal(await grip.count(), 0);
    await sidebar.getByRole('button', { name: '展开左侧菜单' }).press('Enter');
    await expectWidth(original + 86);
    await grip.press('Home');
    await expectWidth(Number(await grip.getAttribute('aria-valuemin')));
    await grip.press('End');
    const desktopMax = Number(await grip.getAttribute('aria-valuemax'));
    await expectWidth(desktopMax);
    await page.setViewportSize({ width: 390, height: 844 });
    const trigger = page.getByRole('button', { name: '打开导航菜单' });
    const drawer = page.getByRole('dialog', { name: '导航菜单' });
    await trigger.waitFor();
    assert.equal(await sidebar.count(), 0);
    await trigger.click();
    await drawer.waitFor();
    assert.ok((await drawer.boundingBox()).width <= 390);
    await page.keyboard.press('Escape');
    await drawer.waitFor({ state: 'hidden' });
    await page.reload();
    await trigger.waitFor();
    assert.equal(await trigger.getAttribute('aria-expanded'), 'false');
    assert.equal(await sidebar.count(), 0);
    await page.setViewportSize({ width: 1440, height: 960 });
    await expectWidth(desktopMax);
  } finally {
    await page.close();
  }
});

test('published menu folder and page names are used for the sidebar and deep links', async () => {
  const { page, menu, calls, errors } = await open(
    '/platform/roles',
    'both'
  );
  try {
    await menu
      .locator('[aria-current="page"]')
      .filter({ hasText: '岗位配置' })
      .waitFor();
    const root = menu
      .locator('.arco-menu-inline')
      .filter({
        has: page.locator('.arco-menu-inline-header', {
          hasText: '业务设置',
        }),
      })
      .first();
    await root.waitFor();
    const categories = root.locator(':scope > .arco-menu-inline-content > *');
    assert.equal(await categories.count(), 5);
    assert.equal(
      await root
        .locator(':scope > .arco-menu-inline-header .arco-icon-settings')
        .count(),
      0
    );
    assert.equal(await root.getByText('岗位配置', { exact: true }).count(), 2);
    await page.reload();
    await root
      .locator('[aria-current="page"]')
      .filter({ hasText: '岗位配置' })
      .waitFor();
    assert.match(
      await page.locator('.arco-breadcrumb').innerText(),
      /业务设置[\s\S]*岗位配置/
    );
    await page.screenshot({ path: output + 'platform-roles.png' });
    await menu.getByText('权限管理', { exact: true }).click();
    await page.waitForURL('**/platform/permissions');
    await page.locator('.arco-card-header-title').filter({ hasText: /^权限管理$/ }).waitFor();
    assert.equal(
      await menu.getByText('租户权限管理', { exact: true }).count(),
      0
    );
    assert.equal(await menu.getByText('权限管理', { exact: true }).count(), 1);
    await menu.getByText('菜单管理', { exact: true }).click();
    await page.waitForURL('**/platform/menu-manifest');
    await page
      .locator('.arco-card-header-title')
      .filter({ hasText: '菜单管理' })
      .waitFor();
    assert.equal(await menu.getByText('租户菜单管理', { exact: true }).count(), 0);
    await page.waitForFunction(
      () => !document.querySelector('.arco-spin-loading')
    );
    assert.ok(
      calls.some(
        (call) => call.path === '/api/v1/platform/authorization/menu-manifest'
      )
    );
    assert.ok(
      !calls.some(
        (call) =>
          call.path === '/api/v1/enterprises/tenant-a/authorization/menu-layout'
      )
    );
    assert.equal(
      await page
        .locator(
          '[aria-label="授权域"], [aria-label="权限管理域"], [aria-label="活动租户"]'
        )
        .count(),
      0
    );
    await page.screenshot({ path: output + 'combined-grants.png' });
    await page.reload();
    await menu
      .locator('[aria-current="page"]')
      .filter({ hasText: '菜单管理' })
      .waitFor();
    assert.deepEqual(errors, []);
    assert.ok(calls.every((call) => call.method === 'GET'));
  } finally {
    await capture(page, 'both', errors, calls);
    await page.close();
  }
});

for (const domain of ['tenant', 'platform'])
  test(`${domain}-only grants keep domain menus but permission management belongs only to platform`, async () => {
    const prefix = domain === 'platform' ? '/platform' : '';

    const { page, menu, calls, errors } = await open(
      domain === 'platform' ? prefix + '/menu-manifest' : '/roles',
      domain
    );
    try {
      await menu
        .locator('[aria-current="page"]')
        .filter({ hasText: domain === 'platform' ? '菜单管理' : '岗位配置' })
        .waitFor();
      if (domain === 'tenant') {
        assert.equal(await menu.getByText('菜单管理', { exact: true }).count(), 0);

      }
      await menu.getByText('接口资源', { exact: true }).waitFor();
      assert.equal(
        await menu.getByText('权限管理', { exact: true }).count(),
        domain === 'platform' ? 1 : 0
      );
      assert.equal(
        await menu.getByText('岗位配置', { exact: true }).count(),
        1
      );
      await page
        .locator('.arco-card-header-title')
        .filter({ hasText: domain === 'platform' ? '菜单管理' : '角色管理' })
        .waitFor();
      assert.equal(
        await menu
          .getByText(domain === 'platform' ? '租户权限管理' : '平台权限管理', {
            exact: true,
          })
          .count(),
        0
      );
      await menu.getByText('接口资源', { exact: true }).click();
      await page.waitForURL('**/interface-resources');
      await page
        .locator('.arco-card-header-title')
        .filter({ hasText: '接口资源' })
        .waitFor();
      await page.getByRole('tab', { name: '当前版本' }).waitFor();
      assert.equal(await page.locator('[aria-label="全局活动租户"]').count(), 0);
      assert.ok(calls.some(({ path }) => path === '/api/v1/platform/interface-resources'));
      assert.ok(calls.some(({ path }) => path === '/api/v1/platform/interface-resources/history'));
      assert.ok(!calls.some(({ path }) => path.startsWith('/api/v1/enterprises/') && path.includes('/interface-resources')));
      await page.screenshot({ path: output + domain + '-only.png' });
      assert.deepEqual(errors, []);
      assert.ok(calls.every((call) => call.method === 'GET'));
    } finally {
      await capture(page, domain, errors, calls);
      await page.close();
    }
  });

for (const path of ['/dictionary/manage', '/dictionary/groups', '/permissions', '/platform/permissions', '/menu-manifest', '/platform/menu-manifest'])
  test(`tenant permission grant cannot open ${path}`, async () => {
    const { page, menu, calls, errors } = await open(path, 'tenant');
    try {
      await menu
        .getByText('接口资源', { exact: true })
        .waitFor({ state: 'attached' });
      await page.getByText('对不起，您没有访问该资源的权限').waitFor();
      for (const title of ['权限管理', '字典管理', '字典组管理'])
        assert.equal(await menu.getByText(title, { exact: true }).count(), 0);
      assert.equal(
        calls.some((call) => /\/(permissions|dictionaries)$/.test(call.path)),
        false
      );
      assert.deepEqual(errors, []);
    } finally {
      await page.close();
    }
  });

test('no visible resource grants leave no empty directory or accessible resource page', async () => {
  const { page, menu, calls, errors } = await open('/permissions', 'none');
  try {
    await page.getByText('对不起，您没有访问该资源的权限').waitFor();
    await page.waitForFunction(
      () => !document.querySelector('.arco-spin-loading')
    );
    assert.equal(
      await menu.getByText('业务设置', { exact: true }).count(),
      0
    );
    assert.equal(
      calls.some((call) => /\/permissions$/.test(call.path)),
      false
    );
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

for (const [id, title] of [['dictionary/manage', '字典管理'], ['dictionary/groups', '字典组管理']])
  test(`platform grant opens ${id} with an active tenant`, async () => {
    const { page, menu, calls, errors } = await open('/' + id, 'both');
    try {
      await menu.locator('[aria-current="page"]').filter({ hasText: title }).waitFor();
      await page.locator('.arco-card-header-title').filter({ hasText: title }).waitFor();
      assert.equal(await page.locator('[aria-label="全局活动租户"]').count(), 0);
      await page.waitForFunction(() => !document.querySelector('.arco-spin-loading'));
      assert.ok(calls.some(call => call.path === '/api/v1/platform/dictionaries'));
      assert.deepEqual(errors, []);
    } finally {
      await page.close();
    }
  });
