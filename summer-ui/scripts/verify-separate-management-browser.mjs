import { failureEnvelope } from './api-fixture.mjs';
import assert from 'node:assert/strict';
import { before, after, afterEach, test } from 'node:test';
import { createServer } from 'vite';
import { fileURLToPath } from 'node:url';
import { chromium } from 'playwright-core';
let vite, browser, origin;
// Chromium sends <a download> requests outside Playwright's page.route handler.
const turnRoot = '/api/v1/enterprises/tenant-a/agent-executions';
const turnDownloads = new Map();
afterEach(() => turnDownloads.clear());
async function downloadTurn(page, link, path) {
  const [file] = await Promise.all([page.waitForEvent('download'), link.click()]);
  assert.equal(file.url(), origin + turnRoot + path);
  return file;
}
const output =
  process.env.MANAGEMENT_SCREENSHOTS ||
  fileURLToPath(
    new URL(
      '../../.scratch/platform-only-permissions-20261120/',
      import.meta.url
    )
  );
before(async () => {
  vite = await createServer({
    root: fileURLToPath(new URL('..', import.meta.url)),
    logLevel: 'error',
    ...(process.env.MANAGEMENT_VITE_CACHE && { cacheDir: process.env.MANAGEMENT_VITE_CACHE }),
    server: { port: 0, strictPort: false, hmr: false },
    plugins: [
      {
        name: 'separate-fixture',
        configureServer(server) {
          server.middlewares.use(async (req, res, next) => {
            if (req.url.startsWith(turnRoot + '/') && /\/turns\/[^/]+\/(files|images)\//.test(req.url)) {
              const file = turnDownloads.get(req.url.slice(turnRoot.length));
              if (!file || req.headers['sec-fetch-mode'] !== 'navigate')
                return res.writeHead(404).end();
              if (file.error) {
                const status = file.error;
                delete file.error;
                return res.writeHead(status, { 'Content-Type': 'application/json' }).end('{"code":10003}');
              }
              res.setHeader('Content-Disposition', file.name
                ? "attachment; filename*=UTF-8''" + encodeURIComponent(file.name)
                : 'attachment');
              res.setHeader('Content-Type', file.image ? 'image/png' : 'application/octet-stream');
              if (!file.large) return res.end(file.body);
              const block = Buffer.alloc(1024 * 1024, 42);
              res.writeHead(200, { 'Content-Length': 100 * block.length });
              for (let i = 0; i < 100 && !res.destroyed; i++) {
                res.write(block);
                await new Promise(resolve => setTimeout(resolve, 12));
              }
              return res.end();
            }
            if (!req.url.startsWith('/__separate/')) return next();
            res.setHeader('Content-Type', 'text/html');
            res.end(
              await server.transformIndexHtml(
                req.url,
                '<div id="root"></div><script type="module" src="/scripts/fixtures/separate-management.tsx"></script>'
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
  await browser?.close();
  vite?.httpServer.closeAllConnections();
  await vite?.close();
});
const manifest = {
  engineMode: 'MANAGED',
  manifestVersion: 6,
  items: [
    {
      menuId: 'roles',
      path: '/roles',
      titleKey: '角色管理',
      iconKey: 'roles',
      sortOrder: 1,
      enabled: true,
      version: 1,
      actions: [],
    },
  ],
};
const noRuntimeLimits = route => route.fulfill({ json: { code: 10000, data: { windows: [] } } });
async function open(key, suffix = '', catalog = false, preparePage, readLimits = noRuntimeLimits) {
  const page = await browser.newPage({
    viewport: { width: 1280, height: 900 },
  });
  page.setDefaultTimeout(6000);
  const calls = [],
    errors = [];
  page.on('pageerror', (e) => errors.push(e.message));
  await page.route('**/api/**', async (route) => {
    const request = route.request(),
      url = new URL(request.url()),
      path = url.pathname;
    calls.push({
      path,
      query: Object.fromEntries(url.searchParams),
      method: request.method(),
      body: request.postDataJSON(),
    });
    let data = { items: [], total: 0, page: 1, size: 200 };
    if (path.endsWith('/authorization/operations'))
      data = {
        actions: Object.fromEntries(
          (url.searchParams.get('actions') || '')
            .split(',')
            .map((x) => [x, true])
        ),
      };
    else if (
      path.endsWith('/authorization/navigation') ||
      path.endsWith('/authorization/menu-layout') ||
      path.endsWith('/authorization/menu-manifest')
    )
      data = manifest;
    else if (path.endsWith('/authorization/menu-directory'))
      data = { items: [{ menuId: 'reports', titleKey: '报表' }] };
    else if (path.endsWith('/menus'))
      data = { resourceIds: [], version: 0 };
    else if (catalog && (path.endsWith('/permission-groups') || url.searchParams.get('catalog') === 'permission-groups')) {
      const items = [
        {
          groupId: 'management',
          parentGroupId: null,
          name: '管理组',
          sortOrder: 1,
          version: 1,
        },
        {
          groupId: 'team',
          parentGroupId: 'management',
          name: '团队权限',
          sortOrder: 2,
          version: 1,
        },
        {
          groupId: 'reports',
          parentGroupId: 'team',
          name: '报表查询',
          sortOrder: 3,
          version: 1,
        },
        {
          groupId: 'operations',
          parentGroupId: null,
          name: '日常运维',
          sortOrder: 4,
          version: 1,
        },
      ];
      data = { items, total: items.length };
    } else if (catalog && request.method() === 'GET' && path.endsWith('/roles') && !url.searchParams.has('catalog'))
      data = {
        items: [
          {
            roleId: 'r1',
            name: '已有角色',
            code: 'existing',
            status: 'ACTIVE',
            permissionIds: ['shared-permission', 'legacy-permission'],
            legacyPermissions: [
              { permissionId: 'legacy-permission', name: '历史菜单授权' },
            ],
            version: 1,
          },
        ],
        total: 1,
      };
    else if (
      catalog &&
      key === 'platform/permissions' &&
      request.method() === 'GET' &&
      path.endsWith('/permissions')
    ) {
      const type = url.searchParams.get('type');
      const label = { BUSINESS: '业务', DATA: '数据' }[type];
      const current = Number(url.searchParams.get('page'));
      const size = Number(url.searchParams.get('size'));
      const rows = Array.from(
        { length: type === 'DATA' ? 21 : size === 200 ? 12 : 1 },
        (_, index) => ({
          permissionId: `${type}-${index + 1}`,
          name: `${label}条目${index + 1}`,
          ...(type === 'DATA' ? { dataScope: { interfacePermissionIds: [], scopePreset: 'SELF' } } : {}),
          code: `${type.toLowerCase()}.${index + 1}`,
          type,
          status: 'ACTIVE',
          accessMode: 'AUTHORIZED',
          groupId: 'reports',
          version: 1,
        })
      ).filter((row) => row.name.includes(url.searchParams.get('name') || ''));
      data = {
        items: rows.slice((current - 1) * size, current * size),
        total: rows.length,
        page: current,
        size,
      };
    } else if (
      catalog &&
      request.method() === 'GET' &&
      (path.endsWith('/permissions') || url.searchParams.get('catalog') === 'permissions')
    )
      data = {
        items: [
          {
            permissionId: 'shared-permission',
            name: '平台目录权限',
            code: 'catalog',
            type: 'MENU',
            status: 'ACTIVE',
            accessMode: 'AUTHORIZED',
            groupId: 'shared-group',
            version: 1,
          },
        ],
        total: 1,
      };
    else if (
      catalog &&
      request.method() === 'PUT' &&
      path.endsWith('/permissions')
    )
      data = {
        roleId: 'r1',
        name: '已有角色',
        code: 'existing',
        status: 'ACTIVE',
        permissionIds: request.postDataJSON().permissionIds,
        legacyPermissions: [],
        version: 2,
      };
    else if (path.endsWith('/data-resources')) data = [];
    else if (request.method() === 'POST')
      data = {
        roleId: 'r1',
        name: '测试角色',
        code: 'test',
        status: 'ACTIVE',
        permissionIds: [],
        version: 1,
      };
    await route.fulfill({
      contentType: 'application/json',
      body: JSON.stringify({
        code: 10000, data,
        requestId: 'separate-fixture',
      }),
    });
  });
  // HTTP fixtures exercise fallback without forwarding upgrades to the developer's backend.
  if (key === 'agent-execution')
    await page.routeWebSocket(/\/ws\/v1\/agent-executions/, socket => socket.close());
  if (preparePage) await preparePage(page);
  // The toolbar loads independently. Keep its requests out of catch-all session handlers.
  if (key === 'agent-execution')
    await page.route(url => url.pathname === turnRoot + '/rate-limits', readLimits);
  await page.goto(`${origin}/__separate/${key}${suffix}`, { timeout: 20000 });
  return { page, calls, errors };
}
const names = {
  roles: '角色管理',
  permissions: '权限管理',
  'menu-manifest': '菜单管理',
};
for (const platform of [false, true])
  for (const key of Object.keys(names).filter(
    (key) => platform || key === 'roles'
  ))
    test(`${
      platform ? 'platform' : 'tenant'
    } ${key} has fixed domain and no scope switch`, async () => {
      const { page, calls, errors } = await open(
        (platform ? 'platform/' : '') + key
      );
      try {
        await page
          .getByText(
            key === 'roles' && platform ? '平台角色管理' : names[key],
            {
              exact: true,
            }
          )
          .waitFor();
        await page.waitForFunction(
          () => document.querySelectorAll('.arco-spin-loading').length === 0
        );
        await page.waitForTimeout(150);
        assert.equal(
          await page
            .locator(
              '[aria-label="授权域"], [aria-label="权限管理域"], [aria-label="活动租户"]'
            )
            .count(),
          0
        );
        assert.equal(
          await page
            .getByRole('button', { name: '平台清单', exact: true })
            .count(),
          0
        );
        assert.equal(
          await page
            .getByRole('button', { name: '租户菜单', exact: true })
            .count(),
          0
        );
        // The filter dictionaries are shared by platform and tenant pages.
        const domainCalls = calls.filter(
          ({ method, path }) =>
            method !== 'GET' || path !== '/api/v1/profile/business-options'
        );
        assert.ok(domainCalls.length > 0);
        assert.ok(
          domainCalls.every((x) =>
            x.path.startsWith(
              platform ? '/api/v1/platform/' : '/api/v1/enterprises/tenant-a/'
            )
          ),
          JSON.stringify(calls)
        );
        assert.deepEqual(errors, []);
        await page.screenshot({
          path: output + `${platform ? 'platform' : 'tenant'}-${key}.png`,
        });
        if (platform && key === 'permissions') {
          await page.setViewportSize({ width: 390, height: 844 });
          await page.screenshot({
            path: output + 'platform-permissions-narrow.png',
          });
        }
      } finally {
        await page.close();
      }
    });
test('tenant roles without membership never fall back to platform', async () => {
  const { page, calls } = await open('roles', '?empty=1');
  try {
    await page.getByText('请先在顶部选择活动租户。', { exact: true }).waitFor();
    assert.deepEqual(calls, []);
  } finally {
    await page.close();
  }
});
for (const platform of [false, true])
  test(`${
    platform ? 'platform' : 'tenant'
  } role write stays in its domain`, async () => {
    const { page, calls } = await open((platform ? 'platform/' : '') + 'roles');
    try {
      await page.getByRole('button', { name: '新建角色' }).click();
      await page.getByPlaceholder('角色名称', { exact: true }).fill('测试角色');
      await page.getByPlaceholder('角色编码', { exact: true }).fill('test');
      await page.getByRole('button', { name: '创建角色', exact: true }).click();
      await page
        .getByText('角色已创建', { exact: true })
        .waitFor();
      const write = calls.find((x) => x.method === 'POST');
      assert.equal(
        write.path,
        (platform ? '/api/v1/platform' : '/api/v1/enterprises/tenant-a') +
          '/roles'
      );
      assert.equal(write.body.code, 'test');
    } finally {
      await page.close();
    }
  });
test('dirty role blocks navigation to separate platform entry', async () => {
  const { page } = await open('roles');
  try {
    await page.getByRole('button', { name: '新建角色' }).click();
    await page.getByPlaceholder('角色名称', { exact: true }).fill('未保存');
    const dialog = page.waitForEvent('dialog');
    const click = page
      .getByRole('link', { name: 'platform/roles', exact: true })
      .evaluate(link => link.click());
    await (await dialog).dismiss();
    await click;
    assert.ok(page.url().endsWith('/__separate/roles'));
    assert.equal(
      await page.getByPlaceholder('角色名称', { exact: true }).inputValue(),
      '未保存'
    );
  } finally {
    await page.close();
  }
});
test('platform entry works without tenant membership', async () => {
  const { page, calls } = await open('platform/menu-manifest', '?empty=1');
  try {
    await page.getByRole('cell', { name: '/roles', exact: true }).waitFor();
    assert.equal(await page.getByRole('button', { name: '管理客户端字典' }).count(), 0);
    assert.ok(
      calls.length > 0 &&
        calls.every((x) => x.path.startsWith('/api/v1/platform/'))
    );
  } finally {
    await page.close();
  }
});

test('platform menu editor cancels, saves and reopens navigation placement without replacing other items', async () => {
  const writes = [];
  let saved = {
    engineMode: 'MANAGED',
    manifestVersion: 68,
    clientOptions: [{ value: 'web', label: '设置菜单', enabled: true }, { value: 'web-business', label: '业务菜单', enabled: true }],
    groups: [],
    items: [
      { menuId: 'tools', path: '/tools', titleKey: '工具' },
      { menuId: 'agent-execution', path: '/agent-execution', titleKey: '智能体', clientCode: 'web-business' },
      { menuId: 'plugins/orders/report', path: '/plugins/orders/report', titleKey: '订单报表', parentMenuId: 'tools', enabled: false },
    ].map((item, i) => ({ iconKey: '', enabled: true, clientCode: 'web', version: i+1, sortOrder: i, ...item })),
  };
  const { page, errors } = await open('platform/menu-manifest', '', false, async (page) => {
    await page.route('**/api/v1/platform/authorization/menu-manifest', async (route) => {
      const req = route.request();
      if (req.method() === 'PUT') {
        const body = req.postDataJSON();
        writes.push({ body, headers: req.headers() });
        saved = { ...saved, manifestVersion: body.manifestVersion, items: body.items.map((item,i) => ({...item,version:i+1})) };
      }
      await route.fulfill({ json: {code: 10000, data: saved, requestId: 'navigation-editor'} });
    });
  });
  const row = page.getByRole('row').filter({ has: page.getByRole('cell', {name: 'agent-execution', exact: true}) });
  const dialog = page.locator('.arco-modal:visible').filter({hasText:'编辑菜单'});
  const change = async () => {
    await row.getByRole('button', {name: '编辑'}).click();
    assert.equal(await dialog.getByLabel('菜单归属').count(),0);
    const select = dialog.getByLabel('所属客户端',{exact:true});
    assert.equal(await select.innerText(), '业务菜单');
    await select.click();
    await page.locator('.arco-select-option:visible').getByText('设置菜单', { exact: true }).click();
  };
  try {
    await change();
    await dialog.getByRole('button', { name: '取消' }).click();
    await page.getByRole('button', {name: '放弃修改'}).click();
    await dialog.waitFor({ state: 'hidden' });
    assert.equal(writes.length, 0);
    await change();
    await dialog.getByRole('button', { name: '保存' }).click();
    await dialog.waitFor({ state: 'hidden' });
    assert.equal(writes.length, 1);
    assert.equal(writes[0].headers['if-match'], '"68"');
    assert.ok(writes[0].headers['idempotency-key']);
    assert.deepEqual(writes[0].body.layoutVersions, {tools:1,'agent-execution':2,'plugins/orders/report':3});
    assert.ok(writes[0].body.items.every(item => !('navigationArea' in item)));
    assert.deepEqual(writes[0].body.items.map(i=>[i.clientCode,i.enabled]),
      [['web',true],['web',true],['web',false]]);
    await page.reload();
    await row.getByRole('button', {name:'编辑'}).click();
    assert.equal(await dialog.getByLabel('所属客户端',{exact:true}).innerText(), '设置菜单');
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('tenant role edits use catalog choices and let users explicitly remove historical grants', async () => {
  const { page, calls, errors } = await open('roles', '', true);
  try {
    const list = page.getByRole('region', { name: '租户角色列表' });
    await list.getByText('已有角色').waitFor();
    assert.ok(!calls.some(x => x.query.catalog));
    let deleteCount = 0;
    let role = {
      roleId: 'r1', name: '已有角色', code: 'existing', status: 'ACTIVE',
      permissionIds: ['shared-permission', 'legacy-permission'],
      legacyPermissions: [{ permissionId: 'legacy-permission', name: '历史菜单授权' }],
      version: 1,
    };
    await page.route('**/api/v1/enterprises/tenant-a/roles/r1', async route => {
      if (route.request().method() === 'DELETE') {
        assert.equal(route.request().headers()['if-match'], '"' + role.version + '"');
        deleteCount++;
      }
      if (route.request().method() === 'PATCH') {
        assert.equal(route.request().headers()['if-match'], '"1"');
        role = { ...role, ...route.request().postDataJSON(), version: 2 };
      }
      await route.fulfill({ json: { code: 10000, data: role } });
    });
    await list.getByRole('button', { name: '查看' }).click();
    await page.getByRole('region', { name: '已授权限' }).getByText('历史菜单授权').waitFor();
    await page.getByRole('button', { name: '关闭', exact: true }).click();
    await list.getByRole('button', { name: '编辑' }).click();
    await page.getByLabel('角色名称').fill('修改名称');
    await page.getByRole('button', { name: '保存', exact: true }).click();
    await list.getByText('修改名称').waitFor();
    await list.getByRole('button', { name: '配置权限' }).click();
    await page.getByText('历史授权（可保留或移除）', { exact: true }).waitFor();
    assert.equal(
      await page
        .getByRole('checkbox', { name: '授予 平台目录权限' })
        .isChecked(),
      true
    );
    const legacy = page.getByRole('checkbox', {
      name: '历史菜单授权',
      exact: true,
    });
    assert.equal(await legacy.isChecked(), true);
    await page.getByText('历史菜单授权', { exact: true }).click();
    assert.equal(await legacy.isChecked(), false);
    await page
      .getByRole('button', { name: '保存', exact: true })
      .click();
    await page.waitForFunction(
      () => document.querySelectorAll('.arco-spin-loading').length === 0
    );
    const saved = calls.find(
      (x) => x.method === 'PUT' && x.path.endsWith('/roles/r1/permissions')
    );
    assert.deepEqual(saved?.body.permissionIds, ['shared-permission']);
    assert.equal(
      calls.some((x) => x.path.startsWith('/api/v1/platform/')),
      false
    );
    assert.deepEqual(errors, []);
    await list.getByRole('button', { name: '删除' }).click();
    await page.getByRole('button', { name: '取消', exact: true }).click();
    await page.locator('.arco-modal-wrapper:visible').waitFor({ state: 'hidden' });
    assert.equal(deleteCount, 0);
    await list.getByRole('button', { name: '删除' }).click();
    await page.getByRole('button', { name: '确认删除', exact: true }).click();
    await list.getByText('existing', { exact: true }).waitFor({ state: 'hidden' });
    assert.equal(deleteCount, 1);
    await page.screenshot({ path: output + 'tenant-shared-catalog-role.png' });
  } finally {
    await page.close();
  }
});

test('platform role list supports search, details, edit and confirmed delete', async () => {
  const { page, calls, errors } = await open('platform/roles', '', true);
  try {
    let role = {
      roleId: 'r1',
      name: '已有角色',
      code: 'existing',
      status: 'ACTIVE',
      permissionIds: ['shared-permission'],
      version: 1,
    };
    let deleted = false;
    await page.route('**/api/v1/platform/roles/r1', async (route) => {
      const req = route.request();
      if (req.method() === 'PATCH') {
        assert.equal(req.headers()['if-match'], '"1"');
        role = { ...role, ...req.postDataJSON(), version: 2 };
      }
      if (req.method() === 'DELETE') {
        assert.equal(req.headers()['if-match'], '"2"');
        deleted = true;
      }
      await route.fulfill({ json: { code: 10000, data: role } });
    });
    const list = page.getByRole('region', { name: '平台角色列表' });
    await list.getByText('已有角色').waitFor();
    assert.ok(!calls.some((x) => x.path.endsWith('/permissions')));
    await page.getByLabel('搜索角色').fill('missing');
    await list.getByText('已有角色').waitFor({ state: 'hidden' });
    await page.getByLabel('搜索角色').fill('EXIST');
    await list.getByRole('button', { name: '查看' }).click();
    await page
      .getByRole('region', { name: '已授权限' })
      .getByText('平台目录权限', { exact: true })
      .waitFor();
    await page
      .getByRole('button', { name: '关闭', exact: true })
      .last()
      .click();
    await list.getByRole('button', { name: '编辑' }).click();
    await page.getByLabel('角色名称').fill('更新角色');
    await page.getByRole('button', { name: '保存', exact: true }).click();
    await list.getByText('更新角色').waitFor();
    await page
      .locator('.arco-modal-wrapper:visible')
      .waitFor({ state: 'hidden' });
    await page
      .getByText('角色已更新', { exact: true })
      .waitFor({ state: 'hidden' });
    await page.screenshot({ path: output + 'platform-roles-list.png' });
    await page.setViewportSize({ width: 390, height: 844 });
    assert.ok(
      await page.evaluate(
        () => document.documentElement.scrollWidth <= innerWidth
      )
    );
    await page.screenshot({ path: output + 'platform-roles-list-narrow.png' });
    await list.getByRole('button', { name: '删除' }).click();
    await page.getByRole('button', { name: '取消', exact: true }).click();
    assert.equal(deleted, false);
    await list.getByRole('button', { name: '删除' }).click();
    await page.getByRole('button', { name: '确认删除', exact: true }).click();
    await list.getByText('更新角色').waitFor({ state: 'hidden' });
    assert.equal(deleted, true);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

for (const slow of ['administrators', 'operations']) {
  test(`administrator actions render together when ${slow} arrive last`, async () => {
    let release;
    const gate = new Promise(resolve => { release = resolve; });
    const { page, errors } = await open('platform/administrators', '', false, async page => {
      await page.route('**/api/v1/platform/administrators', async route => {
        if (slow === 'administrators') await gate;
        await route.fulfill({ json: { code: 10000, data: {
          version: 1, people: [{ username: 'operator', displayName: '运营人员', active: true }],
        } } });
      });
      await page.route('**/platform/authorization/operations?**', async route => {
        if (slow === 'operations') await gate;
        await route.fulfill({ json: { code: 10000, data: { actions: {
          'platformDirectory.add': true,
          'platformDirectory.assignGroup': true,
          'platformDirectory.remove': false,
        } } } });
      });
    });
    try {
      await page.locator('.summer-loading-section').waitFor();
      assert.equal(await page.locator('.arco-card button').count(), 0);
      release();
      await page.getByRole('button', { name: '添加管理员' }).waitFor();
      assert.equal(await page.getByRole('button', { name: '分配用户组' }).count(), 1);
      assert.equal(await page.getByRole('button', { name: '移出名单' }).count(), 0);
      assert.deepEqual(errors, []);
    } finally {
      release();
      await page.close();
    }
  });
}

test('platform administrator row assigns roles to its displayed account', async () => {
  const {page,errors} = await open('platform/administrators','',true, async page => {
    await page.route('**/api/v1/platform/administrators', route => route.fulfill({json:{code: 10000, data:{
      version:1,people:[{username:'operator',displayName:'运营人员',active:true}],
      roles:[{roleId:'r1',name:'审核员',status:'ACTIVE'}],
      assignments:[{username:'operator',version:3,roleId:null}]
    }}}));
  });
  try {
    const writes=[];
    await page.route('**/api/v1/platform/users/operator/roles', async route=>{
      writes.push([route.request().headers()['if-match'],route.request().postDataJSON()]);
      await route.fulfill({json:{code: 10000, data:{version:4}}});
    });
    await page.getByRole('button',{name:'分配角色',exact:true}).click();
    await page.getByRole('dialog').locator('label.arco-checkbox').filter({hasText:'审核员'}).click();
    await page.locator('.arco-modal-footer .arco-btn-primary').click();
    await page.locator('.arco-modal-wrapper:visible').waitFor({state:'hidden'});
    assert.deepEqual(writes,[['"3"',{roleIds:['r1']}]]);
    assert.deepEqual(errors,[]);
  } finally {await page.close();}
});

test('platform organization counts people once and filters direct or descendant affiliations', async () => {
  const {page,errors}=await open('platform/organization','',false,async page=>{
    await page.route('**/api/v1/platform/platform-departments',route=>route.fulfill({json:{code: 10000, data:{
      version:1,all:true,departments:[{id:'a',name:'运营部',enabled:true},{id:'b',parentId:'a',name:'夜班组',enabled:true}],
      people:[{username:'one',displayName:'李明'},{username:'two',displayName:'张三'},{username:'three',displayName:'王五'}],
      memberships:[{username:'one',departmentId:'a',primary:true},{username:'one',departmentId:'b'},{username:'two',departmentId:'b',primary:true}]
    }}}));
  });
  try {
    await page.getByRole('heading',{name:'平台组织机构 · 3 人'}).waitFor();
    await page.getByText('未分配部门',{exact:true}).first().click();
    await page.getByRole('heading',{name:'平台组织机构 · 1 人'}).waitFor();
    await page.locator('.arco-tree-node-title').getByText('运营部',{exact:true}).click();
    await page.getByRole('heading',{name:'运营部 · 1 人'}).waitFor();
    await page.getByText('包含下级部门',{exact:true}).click();
    await page.getByRole('heading',{name:'运营部 · 2 人'}).waitFor();
    assert.deepEqual(errors,[]);
  } finally {await page.close();}
});

test('assigns an unassigned administrator to an enabled department in staff scope', async () => {
  const directory = {
    version: 7, all: true, writable: { staff: { all: false, ids: ['ops', 'closed'] } },
    departments: [
      { id: 'hq', name: '管理中心', enabled: true },
      { id: 'ops', parentId: 'hq', name: '运营部', enabled: true },
      { id: 'closed', name: '停用部', enabled: false },
      { id: 'outside', name: '其他部', enabled: true },
    ],
    people: [{ username: 'operator', displayName: '王五', active: true }],
    memberships: [],
  };
  const writes = [];
  const { page, errors } = await open('platform/organization', '', false, async (page) => {
    await page.route('**/api/v1/platform/platform-departments', route =>
      route.fulfill({ json: { code: 10000, data: directory } }));
    await page.route('**/api/v1/platform/platform-departments/*/members/*', async route => {
      const request = route.request();
      writes.push([request.method(), new URL(request.url()).pathname,
        request.headers()['if-match'], request.postDataJSON()]);
      directory.memberships.push({ username: 'operator', departmentId: 'ops', primary: true });
      directory.version++;
      await route.fulfill({ json: { code: 10000, data: { saved: true } } });
    });
  });
  try {
    await page.getByText('未分配部门', { exact: true }).first().click();
    const row = page.getByRole('row').filter({ hasText: 'operator' });
    await row.getByRole('button', { name: '分配部门' }).click();
    const modal = page.locator('.arco-modal:visible');
    const ok = modal.locator('.arco-modal-footer .arco-btn-primary');
    assert.equal(await ok.isDisabled(), true);
    const search = modal.locator('.arco-tree-select input');
    await search.click();
    const popup = page.locator('.arco-tree-select-popup:visible');
    const parent = popup.getByRole('treeitem').filter({ hasText: '管理中心' });
    const toggle = parent.locator('.arco-tree-node-switcher-icon');
    if (await parent.getAttribute('aria-expanded') === 'true') await toggle.click();
    await toggle.click();
    await popup.getByText('运营部', { exact: true }).waitFor();
    await toggle.click();
    await popup.getByText('管理中心', { exact: true }).click();
    assert.equal(await ok.isDisabled(), true);
    assert.equal(await popup.getByText(/停用部|其他部/).count(), 0);
    await search.fill('不存在');
    await popup.getByText('无匹配部门').waitFor();
    await search.fill(' 营 ');
    await popup.getByText('运营部', { exact: true }).click();
    await modal.getByText('管理中心 / 运营部', { exact: true }).first().waitFor();
    await modal.getByRole('button', { name: '取消' }).click();
    await modal.waitFor({ state: 'hidden' });
    assert.deepEqual(writes, []);
    await row.getByRole('button', { name: '分配部门' }).click();
    assert.equal(await ok.isDisabled(), true);
    await search.click();
    await search.fill('营');
    await popup.getByText('运营部', { exact: true }).click();
    await ok.click();
    await page.getByRole('heading', { name: '平台组织机构 · 0 人' }).waitFor();
    assert.deepEqual(writes, [['PUT', '/api/v1/platform/platform-departments/ops/members/operator',
      '"7"', { action: 'JOIN' }]]);
    await page.locator('.arco-tree-node-title').getByText('运营部', { exact: true }).click();
    assert.match(await row.innerText(), /运营部（主属）/);
    assert.equal(await row.getByRole('button', { name: '分配部门' }).count(), 0);
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test('permission group search reveals ancestors and preserves the selected list filter', async () => {
  const { page, calls, errors } = await open('platform/permissions', '', true);
  try {
    const panel = page.getByRole('complementary', { name: '权限组' });
    const button = (name) => panel.getByRole('button', { name, exact: true });
    await button('报表查询').waitFor();
    await page.getByRole('tabpanel', { name: '权限', exact: true })
      .getByTitle('管理组 / 团队权限 / 报表查询', { exact: true }).waitFor();
    const divider = panel.getByRole('separator', { name: '调整权限组宽度' });
    const original = (await panel.boundingBox()).width;
    assert.equal(original, 320);
    const expand = button('全部展开');
    const collapse = button('全部收起');
    assert.equal(await expand.isDisabled(), true);
    await collapse.press('Enter');
    assert.equal(await button('团队权限').count(), 0);
    assert.equal(await collapse.isDisabled(), true);
    await button('展开管理组').click();
    assert.equal(await button('报表查询').count(), 0);
    await expand.press('Space');
    await button('报表查询').waitFor();
    assert.equal(await expand.isDisabled(), true);
    await panel.screenshot({ path: output + 'permission-group-bulk.png' });
    const grip = await divider.boundingBox();
    await page.mouse.move(grip.x + grip.width / 2, grip.y + 16);
    await page.mouse.down();
    await page.mouse.move(grip.x + grip.width / 2 + 80, grip.y + 16);
    await page.mouse.up();
    assert.equal((await panel.boundingBox()).width, original + 80);
    await divider.press('ArrowLeft');
    assert.equal((await panel.boundingBox()).width, original + 70);
    await divider.press('End');
    assert.equal((await panel.boundingBox()).width, 480);
    await divider.press('Home');
    assert.equal((await panel.boundingBox()).width, 200);
    await button('收起管理组').press('Enter');
    assert.equal(await button('报表查询').count(), 0);
    const search = panel.getByRole('textbox', { name: '搜索权限组' });
    await search.fill('报表');
    await button('团队权限').waitFor();
    await collapse.click();
    assert.equal(await button('报表查询').count(), 0);
    await expand.click();
    assert.equal(await button('报表查询').locator('mark').innerText(), '报表');
    assert.equal(await panel.locator('li svg').count(), 0);
    await panel.screenshot({ path: output + 'permission-group-match.png' });
    assert.equal(await button('日常运维').count(), 0);
    await Promise.all([
      page.waitForResponse(
        (r) =>
          r.url().includes('groupId=reports') &&
          r.url().includes('includeDescendants=true')
      ),
      button('报表查询').press('Enter'),
    ]);
    assert.equal(await button('报表查询').getAttribute('aria-pressed'), 'true');
    await search.fill('');
    assert.equal(await button('报表查询').count(), 0);
    await button('展开管理组').click();
    await button('新建子组').click();
    await page
      .getByRole('dialog')
      .getByText('管理组 / 团队权限 / 报表查询', { exact: true })
      .waitFor();
    await page
      .getByRole('dialog')
      .getByRole('button', { name: '取消' })
      .click();
    await search.fill('不存在的分组');
    await panel.getByText('未找到匹配的权限组').waitFor();
    await search.fill('');
    await Promise.all([
      page.waitForResponse(
        (r) =>
          new URL(r.url()).pathname.endsWith('/permissions') &&
          !new URL(r.url()).searchParams.has('groupId')
      ),
      button('全部权限').click(),
    ]);
    assert.equal(
      calls.filter((x) => x.path.endsWith('/permission-groups')).length,
      1
    );
    assert.deepEqual(errors, []);
    await page.screenshot({ path: output + 'permission-group-tree.png' });
    await page.setViewportSize({ width: 390, height: 844 });
    assert.equal(await divider.isVisible(), false);
    assert.ok((await panel.boundingBox()).width > 200);
    await page.screenshot({
      path: output + 'permission-group-tree-narrow.png',
    });
    assert.ok(
      await page.evaluate(
        () => document.documentElement.scrollWidth <= innerWidth
      )
    );
  } finally {
    await page.close();
  }
});

test('permission group actions follow the selection above the permission tabs', async () => {
  const { page, errors } = await open('platform/permissions', '', true);
  try {
    const tree = page.getByRole('complementary', { name: '权限组' });
    const select = (name) =>
      tree.getByRole('button', { name, exact: true }).click();
    const edit = page.getByRole('button', { name: '编辑组' });
    const remove = page.getByRole('button', { name: '删除组' });
    const tab = page.getByRole('tab', { name: '权限', exact: true });
    const dialog = page.getByRole('dialog');
    await select('报表查询');
    await edit.waitFor();
    assert.equal(
      await tree.getByRole('button', { name: /编辑组|删除组/ }).count(),
      0
    );
    const title = page.getByRole('heading', { name: '报表查询' });
    const panel = await tree.boundingBox();
    const tabs = await tab.boundingBox();
    for (const item of [title, edit, remove]) {
      const box = await item.boundingBox();
      assert.ok(box.x >= panel.x + panel.width && box.y + box.height <= tabs.y);
    }
    await edit.click();
    assert.equal(
      await dialog.getByRole('textbox').first().inputValue(),
      '报表查询'
    );
    await dialog.getByRole('button', { name: '取消' }).click();
    await dialog.waitFor({ state: 'hidden' });
    await select('日常运维');
    await page.getByRole('heading', { name: '日常运维' }).waitFor();
    await remove.click();
    await dialog.getByText('日常运维', { exact: true }).waitFor();
    await dialog.getByRole('button', { name: '取消' }).click();
    await dialog.waitFor({ state: 'hidden' });
    await page.setViewportSize({ width: 390, height: 844 });
    const narrowTree = await tree.boundingBox();
    const action = await remove.boundingBox();
    assert.ok(action.y >= narrowTree.y + narrowTree.height);
    assert.ok(action.y + action.height <= (await tab.boundingBox()).y);
    assert.ok(action.x + action.width <= 390);
    await select('全部权限');
    assert.equal(await edit.count(), 0);
    assert.equal(await remove.count(), 0);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('permission tabs share filters and preserve independent pagination', async () => {
  const { page, calls, errors } = await open('platform/permissions', '', true);
  try {
    const table = (name) => page.getByRole('tabpanel', { name });
    const selectTab = (name) => page.getByRole('tab', { name, exact: true }).click();
    const business = table('权限');
    const data = table('数据范围');
    await business.getByText('业务条目1', { exact: true }).waitFor();
    assert.equal(await page.getByRole('tab', { selected: true }).innerText(), '权限');
    await selectTab('数据范围');
    await data.getByText('数据条目1', { exact: true }).waitFor();
    const lists = () => calls.filter((c) => c.path.endsWith('/permissions'));
    const before = lists().length;
    await data
      .locator('.arco-pagination-item')
      .filter({ hasText: /^2$/ })
      .click();
    await data.getByText('数据条目21').waitFor();
    assert.deepEqual(
      lists()
        .slice(before)
        .map((c) => [c.query.type, c.query.page]),
      [['DATA', '2']]
    );
    await selectTab('权限');
    await business.getByText('业务条目1', { exact: true }).waitFor();
    await selectTab('数据范围');
    await data.getByText('数据条目21').waitFor();
    await page.getByRole('button', { name: '报表查询', exact: true }).click();
    await data.getByText('数据条目1', { exact: true }).waitFor();
    assert.deepEqual(
      lists()
        .filter(
          (c) =>
            c.query.groupId === 'reports' &&
            c.query.includeDescendants === 'true' &&
            c.query.page === '1'
        )
        .map((c) => c.query.type)
        .sort(),
      ['BUSINESS', 'DATA']
    );
    await page.getByRole('textbox', { name: '权限名称筛选' }).fill('数据条目');
    await selectTab('权限');
    await business.locator('.arco-empty').waitFor();
    await selectTab('数据范围');
    await data.getByText('数据条目1', { exact: true }).waitFor();
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('platform role grants follow the group tree across groups and pages', async () => {
  const { page, errors } = await open('platform/roles', '', true);
  try {
    const reports = Array.from({ length: 11 }, (_, i) => ({
      permissionId: 'report-' + i,
      name: '报表权限' + i,
      groupId: 'reports',
      code: 'report.' + i,
      type: 'DATA',
      status: 'ACTIVE',
    }));
    const ops = {
      ...reports[0],
      permissionId: 'ops',
      groupId: 'operations',
      name: '运维查询',
      type: 'INTERFACE',
      code: 'ops.read',
    };
    let role = {
      roleId: 'r1',
      name: '已有角色',
      code: 'existing',
      status: 'ACTIVE',
      version: 1,
      permissionIds: ['report-0', 'legacy'],
      legacyPermissions: [{ permissionId: 'legacy', name: '历史菜单授权' }],
    };
    await page.route('**/api/v1/platform/permissions?*', (route) =>
      route.fulfill({
        json: {
          code: 10000, data: { items: [...reports, ops], total: 12, page: 1, size: 200 },
        },
      })
    );
    await page.route('**/api/v1/platform/roles/r1', (route) =>
      route.fulfill({ json: { code: 10000, data: role } })
    );
    let writes = 0;
    await page.route(
      '**/api/v1/platform/roles/r1/permissions',
      async (route) => {
        const req = route.request();
        assert.equal(req.method(), 'PUT');
        assert.equal(req.headers()['if-match'], '"1"');
        assert.ok(req.headers()['idempotency-key']);
        const ids = req.postDataJSON().permissionIds;
        assert.deepEqual(
          [...ids].sort(),
          [
            'legacy',
            'ops',
            ...reports.slice(0, 10).map((p) => p.permissionId),
          ].sort()
        );
        writes++;
        role = { ...role, version: 2, permissionIds: ids };
        await route.fulfill({ json: { code: 10000, data: role } });
      }
    );
    const openEditor = () =>
      page.getByRole('button', { name: '配置权限', exact: true }).click();
    await openEditor();
    const dialog = page.getByRole('dialog');
    const tree = dialog.getByRole('complementary', { name: '权限组' });
    const pick = (name) =>
      tree.getByRole('button', { name, exact: true }).click();
    const grant = (name) =>
      dialog.getByRole('checkbox', { name: '授予 ' + name, exact: true });
    const groupCheck = (name) =>
      tree.getByRole('checkbox', {
        name: '全选' + name + '及子组权限',
        exact: true,
      });
    const parent = groupCheck('管理组');
    assert.equal(await parent.evaluate((el) => el.indeterminate), true);
    await tree.getByRole('button', { name: '全部收起' }).click();
    await parent.press('Space');
    assert.equal(await parent.isChecked(), true);
    assert.equal(await groupCheck('日常运维').isChecked(), false);
    await parent.uncheck();
    assert.equal(await grant('报表权限0').isChecked(), false);
    await tree.getByRole('button', { name: '全部展开' }).click();
    assert.equal(await groupCheck('报表查询').isChecked(), false);
    await pick('管理组');
    const bulk = dialog.getByRole('checkbox', { name: /全选「管理组」/ });
    assert.equal(await grant('报表权限0').isChecked(), false);
    assert.equal(await grant('运维查询').count(), 0);
    await bulk.press('Space');
    await dialog
      .locator('.arco-pagination-item')
      .filter({ hasText: /^2$/ })
      .click();
    assert.equal(await grant('报表权限10').isChecked(), true);
    await grant('报表权限10').press('Space');
    assert.equal(await parent.evaluate((el) => el.indeterminate), true);
    await tree.getByRole('textbox', { name: '搜索权限组' }).fill('日常');
    await pick('日常运维');
    await groupCheck('日常运维').check();
    assert.equal(await grant('运维查询').isChecked(), true);
    await tree.getByRole('textbox', { name: '搜索权限组' }).fill('');
    await pick('报表查询');
    await dialog.getByText('报表权限0', { exact: true }).waitFor();
    await page.screenshot({
      path: output + 'platform-role-permission-tree.png',
    });
    await page.setViewportSize({ width: 390, height: 844 });
    assert.ok(
      await page.evaluate(
        () => document.documentElement.scrollWidth <= innerWidth
      )
    );
    await page.screenshot({
      path: output + 'platform-role-permission-tree-narrow.png',
    });
    await dialog.getByRole('button', { name: '保存', exact: true }).click();
    await dialog.waitFor({ state: 'hidden' });
    assert.equal(writes, 1);
    await openEditor();
    assert.equal(
      await dialog
        .getByRole('checkbox', { name: '历史菜单授权', exact: true })
        .isChecked(),
      true
    );
    await pick('日常运维');
    assert.equal(await grant('运维查询').isChecked(), true);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('role details browse only granted groups and pages, including historical and unavailable catalog entries', async () => {
  const { page, calls, errors } = await open('platform/roles', '', true);
  try {
    const reports = Array.from({ length: 11 }, (_, i) => ({
      permissionId: 'p' + i,
      name: '报表查看' + i,
      code: 'report.read.' + i,
      groupId: 'reports',
      type: 'DATA',
      status: 'ACTIVE',
    }));
    const excluded = {
      ...reports[0],
      permissionId: 'other',
      name: '未授权操作',
      groupId: 'operations',
    };
    let ids = [...reports.map((p) => p.permissionId), 'legacy', 'missing'];
    let denied = false;
    await page.route('**/api/v1/platform/roles/r1', (r) =>
      r.fulfill({
        json: {
          code: 10000, data: {
            roleId: 'r1',
            name: '已有角色',
            code: 'existing',
            status: 'ACTIVE',
            permissionIds: ids,
            legacyPermissions: [{ permissionId: 'legacy', name: '历史查看' }],
            version: 1,
          },
        },
      })
    );
    await page.route('**/api/v1/platform/permissions?*', (r) =>
      denied
        ? r.fulfill({
            status: 403,
            json: failureEnvelope({ code: 20001, message: 'Forbidden' }),
          })
        : r.fulfill({
            json: {
              code: 10000, data: {
                items: [...reports, excluded],
                total: 12,
                page: 1,
                size: 200,
              },
            },
          })
    );
    await page.route('**/api/v1/platform/permission-groups?*', (r) =>
      denied
        ? r.fulfill({
            status: 403,
            json: failureEnvelope({ code: 20001, message: 'Forbidden' }),
          })
        : r.fallback()
    );
    const view = page.getByRole('button', { name: '查看', exact: true });
    const dialog = page.getByRole('dialog');
    const close = async () => {
      await dialog
        .getByRole('button', { name: '关闭', exact: true })
        .last()
        .click();
      await dialog.waitFor({ state: 'hidden' });
    };
    await view.click();
    const tree = dialog.getByRole('complementary', { name: '权限组' });
    const result = dialog.getByRole('region', { name: '已授权限' });
    const filter = result.getByRole('textbox', { name: '搜索已授权限' });
    await result.getByText('全部权限（13）').waitFor();
    assert.equal(
      await tree.getByRole('button', { name: '日常运维', exact: true }).count(),
      0
    );
    assert.equal(await dialog.getByRole('checkbox').count(), 0);
    await tree.getByRole('button', { name: '管理组', exact: true }).click();
    await result.getByText('管理组（11）').waitFor();
    await result
      .locator('.arco-pagination-item')
      .filter({ hasText: /^2$/ })
      .click();
    await result.getByText('报表查看10', { exact: true }).waitFor();
    await filter.fill('REPORT.READ.0');
    await result.getByText('报表查看0', { exact: true }).waitFor();
    await filter.fill('');
    await page.screenshot({ path: output + 'role-detail-groups.png' });
    await tree.getByRole('button', { name: '全部权限', exact: true }).click();
    await filter.fill('历史查看');
    await result.getByText('历史授权', { exact: true }).waitFor();
    await filter.fill('missing');
    await result.getByText('目录信息不可用', { exact: true }).waitFor();
    await filter.fill('未授权操作');
    await result.getByText('没有匹配的权限').waitFor();
    await page.setViewportSize({ width: 390, height: 844 });
    assert.ok(
      await page.evaluate(
        () => document.documentElement.scrollWidth <= innerWidth
      )
    );
    await close();
    denied = true;
    ids = ['p0', 'legacy'];
    await view.click();
    await result.getByText('p0', { exact: true }).waitFor();
    await result.getByText('历史查看', { exact: true }).waitFor();
    await close();
    ids = [];
    await view.click();
    await result.getByText('该角色暂无已授权限').waitFor();
    await close();
    assert.ok(calls.every((c) => c.method === 'GET'));
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('data permission replaces its legacy scope using the interface permission group tree', async () => {
  const { page, calls, errors } = await open('platform/permissions', '', true);
  try {
    await page.getByRole('tab', { name: '数据范围' }).click();
    await page
      .getByRole('tabpanel', { name: '数据范围' })
      .getByRole('button', { name: '编辑' }).first()
      .click();
    const dialog = page.getByRole('dialog');
    assert.equal(await dialog.getByText(/业务资源|applications/).count(), 0);
    await dialog.getByRole('button', { name: /确定|确认/ }).click();
    await dialog.getByText('请选择至少一个权限').waitFor();
    const parent = dialog.getByRole('checkbox', {
      name: '全选管理组及子组权限',
    });
    await parent.check();
    await dialog.getByText('已选 12 项权限').waitFor();
    await dialog
      .locator('.arco-pagination-item')
      .filter({ hasText: /^2$/ })
      .click();
    await dialog
      .getByRole('row')
      .filter({ hasText: '业务条目12' })
      .locator('label')
      .click();
    assert.equal(await parent.evaluate((input) => input.indeterminate), true);
    await dialog.getByText('已选 11 项权限').waitFor();
    await dialog.screenshot({
      path: output + 'data-permission-interface-selection.png',
    });
    const saved = page.waitForRequest(
      (r) => r.method() === 'PATCH' && r.url().endsWith('/permissions/DATA-1')
    );
    await dialog.getByRole('button', { name: /确定|确认/ }).click();
    const body = (await saved).postDataJSON();
    assert.deepEqual(body.dataScope, {
      scopePreset: 'SELF',
      interfacePermissionIds: Array.from(
        { length: 11 },
        (_, i) => `BUSINESS-${i + 1}`
      ),
    });
    assert.equal(
      calls.some((c) => c.path.endsWith('/data-resources')),
      false
    );
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('permission editor creates basic information before loading resource tabs', async () => {
  const { page, calls, errors } = await open('platform/permissions', '', true);
  try {
    let created = 0;
    await page.route('**/api/v1/platform/permissions', route => {
      assert.equal(route.request().method(), 'POST');
      const body = route.request().postDataJSON();
      assert.equal(body.groupId, 'reports');
      assert.equal(body.type, 'BUSINESS');
      created++;
      return route.fulfill({ status: 201, json: { code: 10000, data: {
        ...body, permissionId: 'new-permission', version: 1,
      } } });
    });
    await page.getByRole('button', { name: '报表查询', exact: true }).click();
    await page.getByRole('button', { name: '新建权限', exact: true }).click();
    const dialog = page.getByRole('dialog');
    assert.deepEqual(await dialog.getByRole('tab').allTextContents(), ['基本信息', '菜单资源', '接口资源']);
    await dialog.getByRole('tab', { name: '基本信息', selected: true }).waitFor();
    assert.equal(calls.some(c => c.path.endsWith('/menu-directory') || c.path.endsWith('/interface-directory')), false);
    await dialog.getByLabel('名称', { exact: true }).fill('查看报表');
    await dialog.getByLabel('稳定标识', { exact: true }).fill('reports.read');
    await dialog.getByRole('button', { name: '保存并配置资源' }).click();
    await dialog.getByRole('tabpanel', { name: '菜单资源' }).getByText('报表 (reports)').waitFor();
    assert.equal(calls.some(c => c.path.endsWith('/new-permission/menus')), true);
    assert.equal(calls.some(c => c.path.endsWith('/interface-directory')), false);
    await dialog.getByRole('tab', { name: '基本信息' }).click();
    assert.equal(await dialog.getByLabel('名称', { exact: true }).inputValue(), '查看报表');
    await dialog.getByRole('button', { name: /确定|确认/ }).click();
    await dialog.waitFor({ state: 'hidden' });
    assert.equal(created, 1);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('permission menu tree cascades across ancestors and descendants across collapse, save and cancel', async () => {
  const { page, errors } = await open('platform/permissions', '', true);
  try {
    const respond = (route, data) => route.fulfill({ json: { code: 10000, data } });
    await page.route('**/authorization/menu-directory', route => respond(route, {
      items: [
        { menuId: 'reports', titleKey: '报表', parentMenuId: 'manage' },
        { menuId: 'manage', titleKey: '管理', parentMenuId: 'root' },
        { menuId: 'root', titleKey: '控制台' },
        { menuId: 'other', titleKey: '其他' },
        { menuId: 'export', titleKey: '导出', parentMenuId: 'manage' },
        { menuId: 'audit', titleKey: '审核', parentMenuId: 'manage' },
      ],
    }));
    let binding = { resourceIds: ['audit', 'retired'], version: 2 };
    await page.route('**/permissions/BUSINESS-1/menus', route => {
      if (route.request().method() === 'PUT') {
        assert.equal(route.request().headers()['if-match'], '"2"');
        binding = { resourceIds: route.request().postDataJSON().menuIds, version: 3 };
      }
      return respond(route, binding);
    });
    const edit = page.getByRole('tabpanel', { name: '权限', exact: true }).getByRole('button', { name: '编辑' });
    const dialog = page.getByRole('dialog');
    const menus = dialog.getByRole('tabpanel', { name: '菜单资源' });
    const parent = menus.getByRole('treeitem').filter({ hasText: '管理 (manage)' });
    const checkbox = name => menus.getByRole('checkbox', { name, exact: true });
    await edit.click();
    await dialog.getByRole('tab', { name: '基本信息', selected: true }).waitFor();
    await dialog.getByRole('tab', { name: '菜单资源' }).click();
    await menus.getByText('审核 (audit)').waitFor();
    assert.equal(await checkbox('管理 (manage)').isChecked(), false);
    assert.equal(await checkbox('审核 (audit)').isChecked(), true);
    await menus.getByText('报表 (reports)').click();
    assert.equal(await checkbox('管理 (manage)').isChecked(), true);
    assert.equal(await checkbox('控制台 (root)').isChecked(), true);
    assert.equal(await checkbox('管理 (manage)').evaluate(el => el.indeterminate), true);
    assert.equal(await checkbox('导出 (export)').isChecked(), false);
    await dialog.getByRole('tab', { name: '接口资源' }).click();
    await dialog.getByRole('tab', { name: '菜单资源' }).click();
    assert.equal(await checkbox('报表 (reports)').isChecked(), true);
    await parent.getByRole('button', { name: 'fold button' }).click();
    await menus.getByText('报表 (reports)').waitFor({ state: 'hidden' });
    await menus.getByText('控制台 (root)').click();
    await parent.getByRole('button', { name: 'expand button' }).click();
    assert.equal(await checkbox('导出 (export)').isChecked(), true);
    assert.equal(await checkbox('控制台 (root)').evaluate(el => el.indeterminate), false);
    await menus.getByText('管理 (manage)').click();
    for (const name of ['控制台 (root)', '管理 (manage)', '报表 (reports)', '导出 (export)', '审核 (audit)']) {
      assert.equal(await checkbox(name).isChecked(), false);
    }
    assert.equal(await checkbox('不在当前清单（可取消关联） (retired)').isChecked(), true);
    await menus.getByText('报表 (reports)').click();
    await menus.getByText('报表 (reports)').click();
    assert.equal(await checkbox('控制台 (root)').isChecked(), false);
    await menus.getByText('管理 (manage)').click();
    await menus.getByText('导出 (export)').click();
    assert.equal(await checkbox('管理 (manage)').isChecked(), true);
    assert.equal(await checkbox('其他 (other)').isChecked(), false);
    await menus.getByText('不在当前清单（可取消关联） (retired)').click();
    await Promise.all([
      page.waitForResponse(r => r.request().method() === 'PUT' && r.url().endsWith('/menus')),
      menus.getByRole('button', { name: '保存菜单关联' }).click(),
    ]);
    await dialog.getByRole('button', { name: /确定|确认/ }).click();
    await dialog.waitFor({ state: 'hidden' });
    assert.deepEqual(binding.resourceIds.sort(), ['audit', 'manage', 'reports', 'root']);
    await edit.click();
    await dialog.getByRole('tab', { name: '基本信息', selected: true }).waitFor();
    await dialog.getByRole('tab', { name: '菜单资源' }).click();
    await menus.getByText('报表 (reports)').waitFor();
    assert.equal(await checkbox('报表 (reports)').isChecked(), true);
    await menus.getByText('管理 (manage)').click();
    page.once('dialog', prompt => prompt.accept());
    await dialog.getByRole('button', { name: '取消' }).click();
    await edit.click();
    await dialog.getByRole('tab', { name: '基本信息', selected: true }).waitFor();
    await dialog.getByRole('tab', { name: '菜单资源' }).click();
    await menus.getByText('报表 (reports)').waitFor();
    assert.equal(await checkbox('管理 (manage)').isChecked(), true);
    assert.equal(await checkbox('导出 (export)').isChecked(), false);
    assert.equal(await checkbox('审核 (audit)').isChecked(), true);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('interface transfer searches across directory pages and saves explicit moves', async () => {
  const { page, calls, errors } = await open('platform/permissions', '', true);
  try {
    const items = Array.from({ length: 201 }, (_, i) => ({
      resourceId: 'id-' + i,
      httpMethod: 'GET',
      normalizedPath: i === 0 ? '/api/v1/platform/authorization/interface-directory' : '/reports/' + i,
      source: 'MVC',
      conditions: {},
    }));
    const respond = (route, data) => route.fulfill({
      json: { code: 10000, data, requestId: 'transfer-fixture' },
    });
    await page.route('**/authorization/interface-directory?**', (route) => {
      const params = new URL(route.request().url()).searchParams;
      const size = Number(params.get('size'));
      const offset = Number(params.get('page')) * size;
      return respond(route, { items: items.slice(offset, offset + size), total: items.length });
    });
    let binding = { resourceIds: ['id-5', 'retired'], version: 3 };
    await page.route('**/permissions/BUSINESS-1/interfaces', (route) => {
      if (route.request().method() === 'PUT') {
        binding = { ...route.request().postDataJSON(), version: 4 };
      }
      return respond(route, binding);
    });
    const edit = page.getByRole('tabpanel', { name: '权限' }).getByRole('button', { name: '编辑' });
    await edit.click();
    const dialog = page.getByRole('dialog');
    await dialog.getByRole('tab', { name: '接口资源' }).click();
    const target = dialog.locator('.arco-transfer-view-target');
    const source = dialog.locator('.arco-transfer-view-source');
    await target.getByText('GET /reports/5 · MVC', { exact: true }).waitFor();
    const incoming = source.getByRole('checkbox', { name: 'GET /reports/200 · MVC' });
    await source.getByPlaceholder('搜索可选接口').fill('get /REPORTS/200');
    await source.getByText('GET /reports/200 · MVC').click();
    assert.equal(await incoming.isChecked(), true);
    assert.equal(await target.getByText('GET /reports/200 · MVC').count(), 0);
    await target.getByText('目录中已失效 · retired').click();
    await dialog.getByRole('button', { name: 'move selected left' }).click();
    assert.equal(await incoming.isChecked(), true);
    await dialog.getByRole('button', { name: 'move selected right' }).click();
    await target.getByText('GET /reports/200 · MVC').waitFor();
    assert.equal(await dialog.getByRole('button', { name: '保存接口关联' }).count(), 0);
    const saved = page.waitForResponse(r => r.request().method() === 'PUT' && r.url().endsWith('/interfaces'));
    await dialog.getByRole('button', { name: /确定|确认/ }).click();
    const request = (await saved).request();
    assert.deepEqual(request.postDataJSON().resourceIds.sort(), ['id-200', 'id-5']);
    assert.equal(request.headers()['if-match'], '"3"');
    await dialog.waitFor({ state: 'hidden' });
    await edit.click();
    await dialog.getByRole('tab', { name: '接口资源' }).click();
    await target.getByText('GET /reports/200 · MVC').waitFor();
    await dialog.locator('.arco-transfer').screenshot({ path: output + 'interface-transfer.png' });
    assert.equal(await target.getByText(/retired/).count(), 0);
    assert.equal(calls.filter(c => c.method === 'PATCH').length, 0);
    await target.getByText('GET /reports/200 · MVC').click();
    await dialog.getByRole('button', { name: 'move selected left' }).click();
    page.once('dialog', prompt => prompt.accept());
    await dialog.getByRole('button', { name: '取消' }).click();
    await edit.click();
    await dialog.getByRole('tab', { name: '接口资源' }).click();
    await target.getByText('GET /reports/200 · MVC').waitFor();
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('interface transfer retries only the pending association after metadata succeeds', async () => {
  const { page, errors } = await open('platform/permissions', '', true);
  try {
    const row = {
      permissionId: 'BUSINESS-1', type: 'INTERFACE', code: 'interface.1',
      groupId: 'reports', accessMode: 'AUTHORIZED', status: 'ACTIVE', version: 2,
    };
    let patches = 0;
    const attempts = [];
    const ok = (route, data) => route.fulfill({ json: { code: 10000, data } });
    await page.route('**/authorization/interface-directory?**', route =>
      ok(route, { items: [], total: 0 }));
    await page.route('**/permissions/BUSINESS-1', route => {
      patches++;
      return ok(route, { ...row, name: route.request().postDataJSON().name });
    });
    await page.route('**/permissions/BUSINESS-1/interfaces', route => {
      const req = route.request();
      if (req.method() === 'GET') return ok(route, { resourceIds: ['old'], version: 3 });
      attempts.push({ key: req.headers()['idempotency-key'], body: req.postDataJSON() });
      if (attempts.length === 1) return route.fulfill({
        status: 503, json: failureEnvelope({ code: 40109, message: '临时失败' }),
      });
      return ok(route, { resourceIds: [], version: 4 });
    });
    await page.getByRole('tabpanel', { name: '权限' }).getByRole('button', { name: '编辑' }).click();
    const dialog = page.getByRole('dialog');
    await dialog.getByRole('tab', { name: '接口资源' }).click();
    await dialog.getByText('目录中已失效 · old').click();
    await dialog.getByRole('button', { name: 'move selected left' }).click();
    await dialog.getByRole('tab', { name: '基本信息' }).click();
    await dialog.getByLabel('名称', { exact: true }).fill('更新名称');
    const confirm = dialog.getByRole('button', { name: /确定|确认/ });
    await confirm.click();
    await dialog.getByText(/权限资料已保存，接口关联保存失败/).waitFor();
    await confirm.click();
    await dialog.waitFor({ state: 'hidden' });
    assert.equal(patches, 1);
    assert.equal(attempts.length, 2);
    assert.deepEqual(attempts[0], attempts[1]);
    assert.ok(attempts[1].key);
    assert.deepEqual(attempts[1].body, { resourceIds: [] });
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('administrative divisions expand by parent, edit with revision and retain update time', async () => {
  const respond = (route, data) => route.fulfill({ json: { code: 10000, data } });
  const root = { id: 'bj', name: '北京市', code: '110000', level: 1, hasChildren: true,
    revision: 1, updatedAt: '2026-01-10T01:00:00Z', sourceDate: '2025-12-31' };
  const child = { ...root, id: 'dc', parentId: 'bj', code: '110101', level: 3, name: '东城区', hasChildren: false };
  const reads = [];
  const { page, errors } = await open('dictionary/divisions', '', false, async page => {
    await page.route(/\/api\/v1\/platform\/administrative-divisions(?:[/?]|$)/, async route => {
      const request = route.request();
      if (request.method() === 'PUT') {
        assert.equal(new URL(request.url()).pathname.split('/').pop(), child.id);
        assert.deepEqual(request.postDataJSON(), { name: '东城区测试', revision: 1 });
        child.name = '东城区测试';
        child.updatedAt = '2026-11-24T02:00:00Z';
        child.revision++;
        return respond(route, null);
      }
      const parent = new URL(request.url()).searchParams.get('parentId');
      reads.push(parent);
      return respond(route, parent === root.id ? [child] : [root]);
    });
  });
  try {
    const parent = page.getByRole('row').filter({ hasText: '北京市' });
    await parent.waitFor();
    assert.deepEqual(reads, [null]);
    assert.equal(await parent.getByRole('button', {name:'删除'}).isDisabled(), true);
    await parent.getByRole('button').first().click();
    const row = page.getByRole('row').filter({ hasText: child.code });
    await row.getByRole('button', {name:'修改'}).click();
    const dialog = page.getByRole('dialog');
    await dialog.getByLabel('区划名称').fill('东城区测试');
    await dialog.locator('.arco-modal-footer .arco-btn-primary').click();
    await row.getByText('东城区测试').waitFor();
    await row.getByText(/2026\/11\/24/).waitFor();
    assert.deepEqual(reads, [null, 'bj', null, 'bj']);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('register and remove a platform file repository', async () => {
  let rows = [];
  const registrations = [];
  const { page, errors } = await open('platform/file-repositories', '', false, async page => {
    await page.route(/\/api\/v1\/platform\/file-repositories(?:\/repo(?:\/credentials)?)?$/, async route => {
      const request = route.request();
      if (request.method() === 'POST') {
        const form = request.postDataJSON();
        registrations.push(form);
        if (form.createBucket && form.path === 'archive') {
          return route.fulfill({ status: 409, json: failureEnvelope({ code: 30001, message: '存储桶已存在' }) });
        }
        assert.equal(form.accessKeyId, 'test-access');
        assert.equal(form.secretAccessKey, 'test-secret');
        rows = [{ name: form.name, type: form.type, id: 'repo', path: 's3://' + form.path, state: 'ONLINE', blobCount: 3, totalSize: 2048, availableSpace: null }];
      } else if (request.method() === 'DELETE') rows = [];
      await route.fulfill({ json: { code: 10000, data: rows } });
    });
  });
  try {
    await page.getByRole('button', { name: '添加存储库' }).click();
    const mode = page.getByRole('radio', { name: '使用已有存储桶' });
    assert.equal(await mode.count(), 0);
    await page.getByLabel('名字', { exact: true }).fill('归档');
    await page.locator('.arco-modal .arco-select-view').click();
    await page.locator('.arco-select-option').getByText('S3').click();
    assert.ok(await mode.isChecked());
    await page.getByLabel('存储位置').fill('archive');
    await page.getByLabel('Access Key ID', {exact:true}).fill('test-access');
    await page.getByLabel('Secret Access Key', {exact:true}).fill('test-secret');
    await page.getByText('创建新存储桶', { exact: true }).click();
    await page.setViewportSize({ width: 390, height: 844 });
    const create = page.getByRole('button', { name: '创建并添加' });
    const bounds = await create.boundingBox();
    assert.ok(bounds.x >= 0 && bounds.x + bounds.width <= 390);
    await create.click();
    await page.locator('.arco-modal').getByText('存储桶已存在').waitFor();
    assert.equal(registrations[0].createBucket, true);
    assert.equal(await page.getByLabel('存储位置').inputValue(), 'archive');
    await page.getByText('使用已有存储桶', { exact: true }).click();
    await page.locator('.arco-modal-footer .arco-btn-primary').click();
    const row = page.getByRole('row').filter({ hasText: 's3://archive' });
    await row.getByText('未提供').waitFor();
    assert.equal(registrations[1].createBucket, undefined);
    await page.setViewportSize({ width: 1280, height: 900 });
    assert.match(await row.innerText(), /2 KiB/);
    await row.getByRole('button', {name: '更换密钥'}).click();
    assert.equal(await mode.count(), 0);
    assert.equal(await page.getByLabel('Secret Access Key').inputValue(), '');
    await page.getByLabel('Access Key ID').fill('replacement-id');
    await page.getByLabel('Secret Access Key').fill('replacement-secret');
    const rotation = page.waitForRequest(req => req.method() === 'PUT' && req.url().endsWith('/repo/credentials'));
    await page.locator('.arco-modal-footer .arco-btn-primary').click();
    assert.deepEqual((await rotation).postDataJSON(), {accessKeyId:'replacement-id', secretAccessKey:'replacement-secret'});
    await page.locator('.arco-modal-wrapper:visible').waitFor({state:'hidden'});
    await row.getByRole('button', { name: '移除' }).click();
    await page.locator('.arco-modal-footer .arco-btn-primary').click();
    await row.waitFor({ state: 'hidden' });
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('configure project file grants on a shared repository', async () => {
  const projectId = 'd73f69b3-4105-4d83-b129-aa9dbf3ac6a1';
  const runtimeId = '86627741-18ba-4ed5-95f9-6e854e0574a1';
  const requests = [];
  let saved;
  const { page, errors } = await open('platform/file-repositories', '', false, async page => {
    await page.route('**/api/v1/platform/file-repositories', route => route.fulfill({
      json: { code: 10000, data: [{ id: 'shared', name: '团队仓库', type: 'S3', path: 's3://team', state: 'ONLINE' }] },
    }));
    await page.route(/\/file-repositories\/shared\/project-files(?:\/options)?(?:\?.*)?$/, async route => {
      const request = route.request();
      const url = new URL(request.url());
      if (request.method() === 'PUT') {
        const { expectedVersion, ...input } = request.postDataJSON();
        requests.push({ expectedVersion, ...input });
        if (requests.length === 1) {
          return route.fulfill({ status: 409, json: failureEnvelope({ code: 30001, message: '授权版本冲突' }) });
        }
        saved = { ...input, members: input.members || [], version: expectedVersion + 1 };
      }
      const data = url.pathname.endsWith('/options')
        ? url.searchParams.has('tenantId')
          ? { enterprises: [], runtimes: [{ id: runtimeId, name: '工作机' }], members: ['writer'] }
          : { enterprises: [
              { id: 'mine', name: '测试用户', customerType: 'PERSONAL' },
              { id: 'tenant-a', name: '测试企业', customerType: 'ENTERPRISE' },
            ], runtimes: [], members: [] }
        : saved ? [saved] : [];
      await route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    await page.getByRole('button', { name: '项目文件授权' }).click();
    const dialog = page.getByRole('dialog', { name: /项目文件授权/ });
    const create = dialog.getByRole('button', { name: '新增授权' });
    await create.click();
    await dialog.getByLabel('项目 ID', { exact: true }).fill(projectId);
    await dialog.getByRole('button', { name: '取消', exact: true }).click();
    await create.click();
    assert.equal(await dialog.getByLabel('项目 ID', { exact: true }).inputValue(), '');
    await dialog.getByLabel('客户', { exact: true }).click();
    await page.locator('.arco-select-option').filter({ hasText: '个人客户 · 测试用户' }).waitFor();
    await page.locator('.arco-select-option').filter({ hasText: '测试企业' }).click();
    await dialog.getByLabel('运行时', { exact: true }).click();
    await page.locator('.arco-select-option').filter({ hasText: '工作机' }).click();
    await dialog.getByLabel('项目 ID', { exact: true }).fill(projectId);
    await dialog.getByLabel('可读写成员', { exact: true }).click();
    await page.locator('.arco-select-option').getByText('writer', { exact: true }).click();
    await dialog.getByLabel('项目 ID', { exact: true }).click();
    await dialog.getByRole('button', { name: '保存授权' }).click();
    await dialog.getByText('授权版本冲突').waitFor();
    assert.equal(await dialog.getByLabel('项目 ID', { exact: true }).inputValue(), projectId);
    await dialog.getByRole('button', { name: '保存授权' }).click();
    await dialog.getByText('项目文件授权已保存').waitFor();
    await dialog.getByRole('button', { name: '编辑授权' }).click();
    await dialog.getByText('writer', { exact: true }).waitFor();
    const writers = dialog.locator('.arco-form-item').filter({ hasText: '可读写成员' });
    await writers.locator('.arco-tag-close-btn').click();
    await dialog.getByText('清空成员后，此项目将拒绝文件访问，原有云端文件保留。').click();
    await dialog.getByRole('button', { name: '保存授权' }).click();
    await dialog.getByText('项目文件授权已保存').waitFor();
    const input = { tenantId: 'tenant-a', runtimeId, projectId };
    assert.deepEqual(requests, [
      { ...input, expectedVersion: 0, members: [{ username: 'writer', access: 'WRITE' }] },
      { ...input, expectedVersion: 0, members: [{ username: 'writer', access: 'WRITE' }] },
      { ...input, expectedVersion: 1 },
    ]);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('show uploaded files on entry and restore their folder after refresh', async () => {
  const root = [{ name: '资料', folder: true, size: 0 }];
  const items = [];
  const { page, errors } = await open('platform/files', '', false, async page => {
    await page.route(/\/api\/v1\/platform\/files(?:\/|$)/, async route => {
      const url = new URL(route.request().url());
      let data;
      if (url.pathname.endsWith('/upload')) {
        const uploaded = url.searchParams.has('offset');
        if (uploaded) items.push({ name: '附件.txt', folder: false, size: 3 });
        return route.fulfill({ headers: { 'Upload-Offset': uploaded ? '3' : '0' }, json: { code: 10000, data: { uploaded } } });
      } else if (url.pathname.endsWith('/entries')) {
        data = url.searchParams.get('folder') === '资料' ? items : root;
      } else {
        data = [{ id: 'repo', name: '文档库' }];
      }
      await route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    await page.getByRole('button', { name: '资料', exact: true }).click();
    await page.getByRole('navigation', { name: '文件目录' }).getByText('资料', { exact: true }).waitFor();
    const chooser = page.waitForEvent('filechooser');
    await page.getByRole('button', { name: '上传文件' }).click();
    const dialog = await chooser;
    const permissions = page.waitForResponse(r => r.url().includes('/authorization/operations'));
    await page.evaluate(() => window.dispatchEvent(new Event('focus')));
    await permissions;
    assert.ok(await dialog.element().evaluate(el => el.isConnected));
    await dialog.setFiles({
      name: '附件.txt', mimeType: 'text/plain', buffer: Buffer.from('abc'),
    });
    const status = page.getByRole('button', {name:'上传状态', exact:true});
    const panel = page.getByRole('region', {name:'上传状态'});
    await page.getByRole('row').filter({hasText:'附件.txt'}).waitFor();
    assert.equal(await panel.count(), 0);
    await status.click();
    await panel.getByText('已上传', {exact:true}).waitFor();
    await page.keyboard.press('Escape');
    await panel.waitFor({state:'hidden'});
    assert.ok(await status.evaluate(el => el === document.activeElement));
    const row = page.getByRole('row').filter({ hasText: '附件.txt' });
    await row.waitFor();
    await page.reload();
    await row.waitFor();
    const input = page.getByLabel('选择上传文件');
    const upload = '**/files/repo/upload?*';
    const sample = { name: '失败.txt', mimeType: 'text/plain', buffer: Buffer.from('abc') };
    await page.route(upload, route => route.fulfill({ status: 413, body: '' }));
    await input.setInputFiles(sample);
    await status.click();
    const alert = panel.getByRole('alert').first();
    await alert.getByText(/超过服务器允许的上传大小/).waitFor();
    await page.locator('.arco-message-error').getByText(/失败.txt 上传失败/).waitFor();
    await page.unroute(upload);
    await page.route(upload, route => route.abort('failed'));
    await input.setInputFiles(sample);
    await alert.getByText(/未收到服务器响应/).waitFor();
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('resume a file after interruption and reload from the confirmed byte', async () => {
  const size = 2 * 1024 * 1024;
  const sample = {name:'断点.bin', mimeType:'application/octet-stream', buffer:Buffer.concat([Buffer.alloc(size, 65), Buffer.alloc(113, 66)])};
  const offsets = [];
  let stored = Buffer.alloc(0), failed = false, session;
  let holdNext = false, release, arrived;
  const inFlight = new Promise(resolve => { arrived = resolve; });
  const {page, errors} = await open('platform/files', '', false, async page => {
    await page.route(/\/api\/v1\/platform\/files(?:\/|$)/, async route => {
      const request = route.request(), url = new URL(request.url());
      const ok = (data, headers) => route.fulfill({json:{code: 10000, data}, headers});
      if (url.pathname.endsWith('/entries')) return ok(stored.length === sample.buffer.length ? [{name:sample.name, folder:false, size:stored.length}] : []);
      if (!url.pathname.endsWith('/upload')) return ok([{id:'repo', name:'文档库'}, {id:'other', name:'其他库'}]);
      assert.match(url.pathname, /\/repo\/upload$/);
      const id = url.searchParams.get('uploadId');
      if (session) assert.equal(id, session);
      session = id;
      if (url.searchParams.has('offset')) {
        const offset = Number(url.searchParams.get('offset'));
        offsets.push(offset);
        if (offset === size && !failed) {
          failed = true;
          return route.abort('failed');
        }
        if (holdNext) {
          holdNext = false;
          arrived();
          await new Promise(resolve => { release = resolve; });
          return route.abort();
        }
        assert.equal(offset, stored.length);
        const multipart = new Response(request.postDataBuffer(), {headers:{'content-type':request.headers()['content-type']}});
        const file = (await multipart.formData()).get('file');
        stored = Buffer.concat([stored, Buffer.from(await file.arrayBuffer())]);
      }
      return ok({uploaded:stored.length === sample.buffer.length}, {'Upload-Offset':String(stored.length)});
    });
  });
  try {
    const status = page.getByRole('button', {name:/^上传状态/});
    const panel = page.getByRole('region', {name:'上传状态'});
    const uploadButton = page.getByRole('button', {name:'上传文件',exact:true});
    const group = page.getByRole('region', {name:'文件列表'}).locator('.arco-space').filter({has:uploadButton}).last();
    assert.deepEqual(await group.getByRole('button').allTextContents(), ['上传文件', '上传状态']);
    const count = group.locator('.arco-badge-number');
    assert.equal(await count.isVisible(), false);
    assert.equal(await status.getAttribute('aria-expanded'), 'false');
    await status.click();
    await panel.getByText('暂无上传任务').waitFor();
    await status.click();
    await panel.waitFor({state:'hidden'});
    await page.getByLabel('选择上传文件').setInputFiles(sample);
    await status.click();
    const progress = panel.getByRole('progressbar', {name:'断点.bin 上传进度'});
    await panel.getByText('上传失败', {exact:true}).waitFor();
    assert.ok(Number(await progress.getAttribute('value')) > 0);
    assert.equal(stored.length, size);
    await page.locator('.arco-select-view').first().click();
    await page.locator('.arco-select-option').getByText('其他库').click();
    await panel.waitFor({state:'hidden'});
    await status.click();
    await panel.getByText('文档库 / 根目录').waitFor();
    await page.reload();
    await status.click();
    await panel.getByText('已暂停', {exact:true}).waitFor();
    await panel.getByRole('button', {name:'选择原文件继续'}).waitFor();
    const choose = async (payload) => {
      const chooser = page.waitForEvent('filechooser');
      await panel.getByRole('button', {name:'选择原文件继续'}).click();
      await (await chooser).setFiles(payload);
    };
    await choose({...sample, buffer:Buffer.alloc(sample.buffer.length)});
    await panel.getByRole('alert').getByText(/内容与原文件不一致/).waitFor();
    assert.deepEqual(offsets, [0, size]);
    holdNext = true;
    await choose(sample);
    await inFlight;
    await page.getByLabel('选择上传文件').setInputFiles({name:'排队.txt', mimeType:'text/plain', buffer:Buffer.from('queued')});
    const queued = panel.getByRole('listitem').filter({hasText:'排队.txt'});
    await queued.getByText('等待上传').waitFor();
    await count.getByText('1', {exact:true}).waitFor();
    assert.equal(await status.getAttribute('aria-label'), '上传状态，1 个文件正在上传');
    await queued.getByRole('button', {name:'暂停'}).click();
    await queued.getByRole('button', {name:'移除'}).click();
    await panel.getByRole('button', {name:'暂停'}).click();
    await count.waitFor({state:'hidden'});
    await panel.getByText('已暂停', {exact:true}).waitFor();
    release();
    await panel.getByRole('button', {name:'继续上传',exact:true}).click();
    await status.click();
    await panel.waitFor({state:'hidden'});
    await status.click();
    await panel.getByText('已上传', {exact:true}).waitFor();
    assert.equal(await progress.getAttribute('value'), '100');
    assert.equal(await count.isVisible(), false);
    assert.equal(await status.getAttribute('aria-label'), '上传状态');
    assert.deepEqual(offsets, [0, size, size, size]);
    assert.ok(stored.equals(sample.buffer));
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('confirm file deletion and retain the row on failure', async () => {
  const entries = [{ name: '文件夹', folder: true, size: 0 }, { name: '样例 #1.txt', folder: false, size: 2 }];
  let deletes = 0;
  const { page, errors } = await open('platform/files', '', false, async page => {
    await page.route(/\/api\/v1\/platform\/files(?:\/|$)/, async route => {
      const url = new URL(route.request().url());
      if (route.request().method() === 'DELETE') {
        if (url.searchParams.get('key') === '文件夹/') {
          entries.splice(0, 1);
          return route.fulfill({ json: { code: 10000, data: { deleted: true } } });
        }
        assert.equal(url.searchParams.get('key'), '样例 #1.txt');
        if (++deletes === 1) return route.fulfill({
          status: 503, json: failureEnvelope({ code: 40109, message: '存储库暂不可用' }),
        });
        entries.pop();
        return route.fulfill({ json: { code: 10000, data: { deleted: true } } });
      }
      const data = url.pathname.endsWith('/entries') ? entries : [{ id: 'repo', name: '测试库' }];
      return route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    const row = page.getByRole('row').filter({ hasText: '样例 #1.txt' });
    const remove = row.getByRole('button', { name: '删除', exact: true });
    const modal = page.locator('.arco-modal:visible');
    await remove.click();
    await modal.getByText('确认删除文件「样例 #1.txt」？').waitFor();
    await modal.locator('.arco-modal-footer button').first().click();
    await modal.waitFor({ state: 'hidden' });
    assert.equal(deletes, 0);
    await remove.click();
    const confirm = modal.getByRole('button', { name: '确认删除' });
    await confirm.click();
    await modal.getByText('删除失败：存储库暂不可用').waitFor();
    assert.equal(await row.count(), 1);
    await confirm.click();
    await row.waitFor({ state: 'detached' });
    const folderRow = page.getByRole('row').filter({ hasText: '文件夹' });
    await folderRow.getByRole('button', { name: '删除', exact: true }).click();
    await modal.getByText('确认删除文件夹「文件夹」？只能删除空文件夹。').waitFor();
    await confirm.click();
    await folderRow.waitFor({ state: 'detached' });
    assert.equal(await page.getByRole('button', { name: '删除', exact: true }).count(), 0);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('navigate file breadcrumbs to any ancestor in the selected repository', async () => {
  const names = ['研发 #1', '归档', '归档'];
  const { page, errors } = await open('platform/files', '', false, async page => {
    await page.route(/\/api\/v1\/platform\/files(?:\/|$)/, async route => {
      const url = new URL(route.request().url());
      const folder = url.searchParams.get('folder') || '';
      const depth = folder ? folder.split('/').length : 0;
      assert.equal(folder, names.slice(0, depth).join('/'));
      const data = !url.pathname.endsWith('/entries') ? [{ id: 'repo', name: '文档库' }]
        : depth < names.length ? [{ name: names[depth], folder: true, size: 0 }] : [];
      await route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    const trail = page.getByRole('navigation', { name: '文件目录' });
    const table = page.getByRole('table');
    for (const name of names) await table.getByRole('button', { name, exact: true }).click();
    assert.deepEqual(await trail.getByRole('listitem').allTextContents(), ['根目录', ...names]);
    await trail.getByRole('button', { name: names[0] }).press('Enter');
    await table.getByRole('button', { name: names[1], exact: true }).waitFor();
    assert.equal(await trail.locator('[aria-current]').textContent(), names[0]);
    await page.reload();
    await trail.getByRole('button', { name: '根目录' }).click();
    await table.getByRole('button', { name: names[0], exact: true }).waitFor();
    assert.equal(await trail.locator('[aria-current]').textContent(), '根目录');
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('browse only folders in the sidebar and list files in the selected directory', async () => {
  const listing = (name, folder = false) => ({ name, folder, size: 0 });
  const files = Array.from({ length: 12 }, (_, i) => listing('资料-' + i + '.txt'));
  const reads = [];
  const { page, errors } = await open('platform/files', '', false, async page => {
    await page.route(/\/api\/v1\/platform\/files(?:\/|$)/, async route => {
      const url = new URL(route.request().url());
      const path = url.searchParams.get('folder') || '';
      let data = [{ id: 'one', name: '文档库' }, { id: 'two', name: '其他库' }];
      if (url.pathname.endsWith('/entries')) {
        reads.push(path);
        data = url.pathname.includes('/two/') ? [listing('其他文件')]
          : path === '' ? [listing('归档 #1', true), listing('空目录', true), listing('根文件.txt')]
          : path === '归档 #1' ? [listing('子目录', true), ...files] : [];
      }
      await route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    const tree = page.getByRole('complementary', { name: '目录树' });
    const table = page.getByRole('table');
    const trail = page.getByRole('navigation', { name: '文件目录' });
    const dir = tree.getByRole('treeitem').filter({ hasText: '归档 #1' });
    await dir.waitFor();
    assert.deepEqual([...new Set(reads)], ['']);
    await table.getByText('根文件.txt').waitFor();
    assert.equal(await tree.getByText('根文件.txt').count(), 0);
    await dir.getByRole('button', { name: 'expand button' }).click();
    await tree.getByText('子目录', { exact: true }).waitFor();
    assert.equal(await tree.getByText(/资料-.*\.txt/).count(), 0);
    assert.equal(await trail.locator('[aria-current]').textContent(), '根目录');
    await tree.getByText('归档 #1', { exact: true }).click();
    await table.getByText('资料-0.txt', { exact: true }).waitFor();
    await page.locator('.arco-pagination-item').filter({ hasText: /^2$/ }).click();
    await table.getByText('资料-11.txt', { exact: true }).waitFor();
    assert.equal(await trail.locator('[aria-current]').textContent(), '归档 #1');
    await page.reload();
    await tree.locator('.arco-tree-node-selected').getByText('归档 #1').waitFor();
    await tree.getByText('根目录', { exact: true }).click();
    await table.getByRole('button', { name: '空目录' }).waitFor();
    const left = await tree.boundingBox();
    const right = await table.boundingBox();
    assert.ok(left.x + left.width <= right.x);
    await page.locator('.arco-card .arco-select-view').click();
    await page.locator('.arco-select-option').getByText('其他库').click();
    await table.getByText('其他文件', { exact: true }).waitFor();
    assert.equal(await tree.getByText('其他文件').count(), 0);
    assert.equal(await tree.getByText('归档 #1').count(), 0);
    assert.ok(!reads.includes('空目录'));
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

function runtimePickerFor(page) {
  const trigger = page.getByRole('button', { name: /^切换运行时，/ });
  const narrow = () => page.viewportSize().width <= 768;
  return {
    trigger,
    async check(name) {
      await page.getByRole('button', { name: '切换运行时，' + name, exact: true }).waitFor();
    },
    async choose(name) {
      await trigger.click();
      if (narrow()) {
        await page.getByRole('menuitemradio').filter({ hasText: name }).click();
      } else {
        await page.getByRole('option', { name, exact: true }).click();
      }
    },
  };
}

async function openRecentChat(page, title) {
  const mobile = page.viewportSize().width <= 768;
  if (mobile) await page.getByRole('button', { name: '会话', exact: true }).click();
  const recent = page.getByRole('navigation', { name: '最近会话' });
  await recent.getByRole('button', { name: title, exact: true }).click();
  await recent.waitFor({ state: mobile ? 'hidden' : 'visible' });
}

const runtimeList = route => route.fulfill({ json: { code: 10000, data: [
  { id: 'r', name: '测试运行时', provider: 'CODEX_APP_SERVER', enabled: true, status: 'ONLINE' },
] } });

test('runtime buttons appear together and stay visible during a focus refresh', { timeout: 30000 }, async () => {
  const requests = [];
  let release, arrived;
  const nextRequest = () => new Promise(resolve => { arrived = resolve; });
  const initial = nextRequest();
  const { page, errors } = await open('agent-management', '', false, async page => {
    await page.route('**/enterprises/tenant-a/runtime-connections', runtimeList);
    await page.route('**/enterprises/tenant-a/authorization/operations?**', async route => {
      const actions = new URL(route.request().url()).searchParams.get('actions').split(',');
      requests.push(actions);
      const grants = await new Promise(resolve => { release = resolve; arrived(); });
      if (!grants) return route.fulfill({ status: 403, json: failureEnvelope({ code: 20001 }) });
      return route.fulfill({ json: { code: 10000, data: { actions: grants } } });
    });
  });
  try {
    const buttons = page.locator('.arco-card button');
    const labels = async () => (await buttons.allTextContents()).map(text => text.replace(/\s/g, ''));
    const focus = async () => {
      const request = nextRequest();
      await page.evaluate(() => window.dispatchEvent(new Event('focus')));
      await request;
    };
    await page.locator('.arco-card').waitFor();
    await initial;
    assert.equal(requests.length, 1);
    assert.deepEqual(requests[0].sort(), ['access', 'authorize', 'create', 'delete', 'rotate', 'status']
      .map(name => 'runtimeConnections.' + name));
    assert.deepEqual(await labels(), []);
    release(Object.fromEntries(requests[0].map(action => [action, true])));
    await page.getByRole('button', { name: '使用授权' }).waitFor();
    const all = ['刷新', '添加运行时', '管理连接', '使用授权', '删除'];
    assert.deepEqual(await labels(), all);
    await focus();
    assert.deepEqual(await labels(), all);
    release({ 'runtimeConnections.create': true, 'runtimeConnections.access': true });
    await page.getByRole('button', { name: '使用授权' }).waitFor({ state: 'hidden' });
    assert.deepEqual(await labels(), ['刷新', '添加运行时', '管理连接']);
    await focus();
    release(null);
    await page.getByRole('button', { name: '添加运行时' }).waitFor({ state: 'hidden' });
    assert.deepEqual(await labels(), ['刷新', '管理连接']);
    assert.equal(requests.length, 3);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('runtime buttons wait for supported groups on an older server', { timeout: 30000 }, async () => {
  let release, arrived;
  const pending = new Promise(resolve => { arrived = resolve; });
  const { page, errors } = await open('agent-management', '', false, async page => {
    await page.route('**/enterprises/tenant-a/runtime-connections', runtimeList);
    await page.route('**/enterprises/tenant-a/authorization/operations?**', async route => {
      const actions = new URL(route.request().url()).searchParams.get('actions').split(',');
      if (actions.includes('runtimeConnections.delete'))
        return route.fulfill({ status: 400, json: failureEnvelope({ code: 10401 }) });
      if (actions.includes('runtimeConnections.access'))
        await new Promise(resolve => { release = resolve; arrived(); });
      return route.fulfill({ json: { code: 10000, data: {
        actions: Object.fromEntries(actions.map(action => [action, true])),
      } } });
    });
  });
  try {
    await pending;
    await page.locator('.arco-card').waitFor();
    assert.equal(await page.locator('.arco-card button').count(), 0);
    release();
    await page.getByRole('button', { name: '使用授权' }).waitFor();
    assert.equal(await page.getByRole('button', { name: '添加运行时' }).count(), 1);
    assert.equal(await page.getByRole('button', { name: '删除' }).count(), 0);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('runtime settings show the bound repository and patch only edited fields', async () => {
  const patches = [], reads = [];
  let browse = false;
  let runtime = {
    id: 'r', name: '测试运行时', provider: 'CODEX_APP_SERVER', enabled: true, status: 'ONLINE',
    repositoryId: 'a', repositoryName: '项目库', repositoryDirectory: '原目录',
    localDirectory: '/srv/work', appServerAddress: 'tcp://127.0.0.1:12345',
  };
  const { page, errors } = await open('agent-management', '', false, async page => {
    const ok = (route, data) => route.fulfill({ json: { code: 10000, data } });
    await page.route('**/platform/authorization/operations?**', route =>
      ok(route, { actions: { 'files.repositories': browse, 'fileStoragePolicies.folders': browse } }));
    await page.route('**/platform/files', route => {
      reads.push('repositories');
      return ok(route, [{ id: 'a', name: '项目库' }, { id: 'b', name: '归档库' }]);
    });
    await page.route('**/repositories/*/folders?**', route => {
      const folder = new URL(route.request().url()).searchParams.get('folder');
      reads.push(folder);
      return ok(route, folder ? [] : ['新目录']);
    });
    await page.route('**/enterprises/tenant-a/runtime-connections', route => ok(route, [runtime]));
    await page.route('**/enterprises/tenant-a/runtime-connections/r', route => {
      const patch = route.request().postDataJSON();
      patches.push(patch);
      if (patches.length === 2)
        return route.fulfill({ status: 409, json: { code: 30001, data: { error: { message: '保存冲突' } } } });
      runtime = { ...runtime, ...patch };
      if (patch.repositoryId === 'b') runtime.repositoryName = '归档库';
      if (patch.clearDirectoryMapping) runtime.repositoryId = null;
      if (patch.clearAppServer) runtime.appServerAddress = null;
      if (patch.clearLocalDirectory) runtime.localDirectory = null;
      return ok(route, runtime);
    });
  });
  try {
    const dialog = page.locator('.runtime-settings');
    const drawer = page.locator('.arco-drawer');
    const edit = () => drawer.getByRole('button', { name: '编辑配置' }).click();
    const save = () => dialog.getByRole('button', { name: '保存' }).click();
    const local = dialog.locator('input[aria-label="运行时本机目录"]');
    const choose = async (index, text) => {
      await dialog.locator('.arco-select').nth(index).click();
      await page.locator('.arco-select-option:visible').getByText(text, { exact: true }).click();
    };
    await page.getByRole('button', { name: '管理连接' }).click();
    await drawer.getByText('项目库 /原目录', { exact: true }).waitFor();
    await edit();
    assert.equal(await local.inputValue(), '/srv/work');
    await local.fill('/srv/cancel');
    await dialog.getByRole('button', { name: '取消' }).click();
    await edit();
    assert.equal(await local.inputValue(), '/srv/work');
    await dialog.locator('input[aria-label="名称"]').fill('改名');
    await save();
    await drawer.getByText('改名').waitFor();
    assert.deepEqual(patches, [{ name: '改名' }]);
    assert.deepEqual(reads, []);
    browse = true;
    await page.setViewportSize({ width: 390, height: 740 });
    await edit();
    await dialog.getByText('上一级').waitFor();
    assert.ok(await dialog.evaluate(el => el.scrollWidth <= el.clientWidth + 1 && el.clientWidth < 390));
    await local.fill('relative');
    await save();
    await dialog.getByText('请输入运行时本机的绝对路径').waitFor();
    assert.equal(patches.length, 1);
    await local.fill('/srv/new');
    await choose(0, '归档库');
    await dialog.getByText('/', { exact: true }).waitFor();
    await choose(1, '新目录');
    await save();
    await dialog.getByText('保存冲突').waitFor();
    assert.equal(await local.inputValue(), '/srv/new');
    await dialog.getByText('/新目录').waitFor();
    await save();
    await drawer.getByText('归档库 /新目录', { exact: true }).waitFor();
    assert.deepEqual(patches[1], { localDirectory: '/srv/new', repositoryId: 'b', repositoryDirectory: '新目录' });
    assert.deepEqual(patches[2], patches[1]);
    await edit();
    await dialog.getByRole('button', { name: '上一级' }).click();
    await save();
    await drawer.getByText('归档库 /', { exact: true }).waitFor();
    assert.deepEqual(patches[3], { repositoryId: 'b', repositoryDirectory: '' });
    await edit();
    await local.fill('');
    await save();
    await dialog.getByText('已配置存储库或 App Server，请填写运行时本机目录').waitFor();
    await choose(0, '不绑定存储库');
    await dialog.getByText('不配置', { exact: true }).click();
    await save();
    await dialog.waitFor({ state: 'hidden' });
    assert.deepEqual(patches[4], { clearAppServer: true, clearLocalDirectory: true, clearDirectoryMapping: true });
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('runtime access selects tenant members and groups, retains failed edits and supports clearing', async () => {
  const saved = [];
  let canManage = true;
  let selection = {
    version: 1,
    members: [{ id: 'm', name: '研发用户 (alice)', active: true, selected: false }],
    groups: [{ id: 'g', name: '开发组', active: true, selected: true }],
  };
  const { page, errors } = await open('agent-management', '', false, async page => {
    await page.route('**/authorization/operations?**', route => {
      const actions = new URL(route.request().url()).searchParams.get('actions').split(',');
      return route.fulfill({ json: { code: 10000, data: { actions: Object.fromEntries(
        actions.map(action => [action, canManage])
      ) } } });
    });
    await page.route('**/enterprises/tenant-a/runtime-connections**', route =>
      route.fulfill({ json: { code: 10000, data: [
        { id: 'r', name: '测试运行时', provider: 'CODEX_APP_SERVER', enabled: true, status: 'ONLINE' },
      ] } }));
    await page.route('**/enterprises/tenant-a/runtime-connections/r/access', route => {
      if (route.request().method() === 'PUT') {
        const input = route.request().postDataJSON();
        saved.push(input);
        if (saved.length === 1)
          return route.fulfill({ status: 409, json: { code: 30001, data: { error: { message: '授权已变更' } } } });
        selection = { ...selection, version: input.version + 1 };
        for (const key of ['members', 'groups'])
          selection[key][0].selected = input[key].length > 0;
      }
      return route.fulfill({ json: { code: 10000, data: selection } });
    });
  });
  try {
    const button = page.getByRole('button', { name: '使用授权' });
    const dialog = page.locator('.arco-modal');
    await button.click();
    await dialog.locator('.arco-select-view').getByText('开发组').waitFor();
    await dialog.getByRole('button', { name: '取消' }).click();
    await dialog.waitFor({ state: 'hidden' });
    assert.equal(saved.length, 0);
    await page.setViewportSize({ width: 390, height: 844 });
    await button.click();
    await dialog.locator('.arco-select-view').getByText('开发组').waitFor();
    const members = dialog.locator('.arco-select').first();
    await members.click();
    await page.keyboard.type('alice');
    await page.locator('.arco-select-option:visible').filter({ hasText: '研发用户 (alice)' }).click();
    await dialog.locator('.arco-modal-title').click();
    const save = dialog.getByRole('button', { name: '保存' });
    await save.click();
    await dialog.getByText('授权已变更').waitFor();
    await dialog.locator('.arco-select-view').getByText('研发用户 (alice)').waitFor();
    assert.deepEqual(saved[0], { version: 1, members: [{ id: 'm' }], groups: [{ id: 'g' }] });
    await save.click();
    await dialog.waitFor({ state: 'hidden' });
    await button.click();
    await dialog.locator('.arco-select-view').getByText('研发用户 (alice)').waitFor();
    await dialog.locator('.arco-select-view').getByText('开发组').waitFor();
    assert.ok(await dialog.evaluate(node => node.scrollWidth <= node.clientWidth + 1));
    for (const field of await dialog.locator('.arco-select').all()) {
      await field.hover();
      await field.locator('.arco-select-clear-icon').click();
    }
    await save.click();
    await dialog.waitFor({ state: 'hidden' });
    assert.deepEqual(saved[2], { version: 2, members: [], groups: [] });
    canManage = false;
    await page.reload();
    await page.getByText('测试运行时').waitFor();
    assert.equal(await button.count(), 0);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('agent execution resolves notification IDs in the current tenant without opening a different chat', async () => {
  const sessions = [
    { id: 'recent', title: '同名会话' },
    { id: 'web', title: '同名会话' },
    { id: 'recorded', title: '同名会话', readOnly: true, projectId: 'p' },
  ];
  const paths = [];
  let initialIndex = true;
  const link = '?tenantId=tenant-a&sessionId=web&threadId=recorded';
  const { page, errors } = await open('agent-execution', link, false, async page => {
    await page.addInitScript(() => sessionStorage.setItem('summer.agent-execution/fixture/tenant-a/active-chat', 'recent'));
    await page.route(/\/agent-executions(?:\/|$)/, async route => {
      const path = new URL(route.request().url()).pathname.split('/agent-executions')[1];
      let data;
      if (!path) {
        data = { available: true, sessions: initialIndex ? sessions.slice(0, 1) : sessions };
        initialIndex = false;
      }
      else if (path === '/concurrency') data = [];
      else {
        paths.push(path);
        const session = sessions.find(row => path.endsWith('/' + row.id));
        data = { session, turns: [{ id: 't', prompt: '检查', text: '回复 ' + session?.id,
          status: 'SUCCEEDED', seconds: 1, approvals: [] }] };
      }
      await route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    const url = origin + '/__separate/agent-execution';
    await page.getByText('回复 web', { exact: true }).waitFor();
    await page.waitForURL(url);
    assert.deepEqual(paths, ['/web']);
    sessions.splice(1, 1);
    await page.goto(url + link);
    await page.getByText('回复 recorded', { exact: true }).waitFor();
    assert.deepEqual(paths, ['/web', '/projects/p/sessions/recorded']);
    await page.goto(url + '?enterpriseId=tenant-a&sessionId=missing');
    await page.getByText(/找不到这条消息对应的会话/).waitFor();
    await page.goto(url + '?enterpriseId=tenant-b&sessionId=recent');
    await page.getByText(/这条消息属于其他租户/).waitFor();
    assert.deepEqual(paths, ['/web', '/projects/p/sessions/recorded']);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('agent execution shows only starred shortcuts and uses a single compact mobile menu', async () => {
  const runtimes = [
    { id: 'a', name: '本机 Codex App Server' },
    { id: 'b', name: '本机 · Claude Code' },
    { id: 'c', name: '本机 · DeepSeek Harness' },
  ];
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions(?:\/|$)/, route => route.fulfill({ json: {
      code: 10000,
      data: route.request().url().endsWith('/concurrency') ? [] : {
        available: true, writable: true, sessions: [], projects: [], runtimes, codexImportAvailable: true,
      },
    } }));
  });
  const picker = runtimePickerFor(page);
  const shortcuts = page.getByRole('group', { name: '常显运行时' });
  const quick = shortcuts.getByRole('button', { name: runtimes[1].name });
  try {
    await picker.check(runtimes[0].name);
    assert.equal(await shortcuts.getByRole('button').count(), 0);
    await picker.trigger.click();
    await page.getByPlaceholder('搜索运行时').fill('claude');
    await page.getByRole('button', { name: '设为常显：' + runtimes[1].name }).click();
    await page.getByPlaceholder('搜索运行时').press('Escape');
    await quick.waitFor();
    assert.equal(await quick.getAttribute('aria-pressed'), 'false');
    await quick.click();
    await picker.check(runtimes[1].name);
    await page.reload();
    await quick.waitFor();
    assert.equal(await quick.getAttribute('aria-pressed'), 'true');
    await picker.choose(runtimes[2].name);
    assert.equal(await shortcuts.getByRole('button').count(), 1);
    await page.setViewportSize({ width: 320, height: 740 });
    await picker.trigger.click();
    const menu = page.getByRole('menu', { name: '切换运行时' });
    const options = menu.getByRole('menuitemradio');
    assert.match(await options.first().innerText(), /Claude Code/);
    const box = await menu.boundingBox();
    assert.ok(box.x >= 0 && box.x + box.width <= 320);
    await page.keyboard.press('Escape');
    await picker.trigger.and(page.locator(':focus')).waitFor();
    await picker.trigger.press('ArrowDown');
    await page.keyboard.press('Home');
    await page.keyboard.press('Enter');
    await picker.check(runtimes[1].name);
    await page.setViewportSize({ width: 1280, height: 900 });
    await picker.trigger.click();
    await page.getByRole('button', { name: '取消常显：' + runtimes[1].name }).click();
    await page.reload();
    await picker.check(runtimes[1].name);
    assert.equal(await shortcuts.getByRole('button').count(), 0);
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test('agent execution keeps mobile activity on the left when switching runtimes', async () => {
  const runtimes = [
    { id: 'a', name: 'Work' },
    { id: 'b', name: '本机 · Claude Code' },
    { id: 'c', name: '本机 · DeepSeek Harness' },
  ];
  const session = { id: 'one', title: '后台会话', runtimeId: 'a', serverRunning: true };
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions(?:\/|$)/, route => {
      const path = new URL(route.request().url()).pathname;
      const data = path === turnRoot
        ? { available: true, writable: true, runtimes, sessions: [session], suggestedPromptsAvailable: true }
        : path.endsWith('/concurrency')
        ? runtimes.map(r => ({ runtimeId: r.id, currentConcurrency: 0, maxConcurrency: 6 }))
        : { session, turns: [] };
      return route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    const picker = runtimePickerFor(page);
    const toolbar = page.locator('.execution-toolbar');
    const menu = toolbar.getByRole('button', { name: '会话', exact: true });
    const status = toolbar.locator('#execution-menu-activity');
    await page.getByRole('button', { name: '最大化', exact: true }).click();
    await page.setViewportSize({ width: 320, height: 740 });
    assert.equal(await menu.getAttribute('aria-describedby'), 'execution-menu-activity');
    await status.getByText('运行中 1/6', { exact: true }).waitFor();
    assert.ok(await menu.evaluate(button => {
      const { left, right, top, height } = button.getBoundingClientRect();
      return [left + 5, (left + right) / 2, right - 5].every(x =>
        button.contains(document.elementFromPoint(x, top + height / 2))
      );
    }));
    await menu.focus();
    await page.keyboard.press('Tab');
    assert.ok(await picker.trigger.evaluate(el => document.activeElement === el));
    for (const [i, runtime] of runtimes.entries()) {
      if (i) await picker.choose(runtime.name);
      await picker.check(runtime.name);
      await status.getByText(i ? '运行中 0/6' : '运行中 1/6', { exact: true }).waitFor();
      const label = picker.trigger.locator('span');
      assert.ok(await label.evaluate(el => el.clientWidth > 0 && el.scrollWidth <= el.clientWidth + 1));
      const count = await status.boundingBox();
      const trigger = await picker.trigger.boundingBox();
      assert.ok(count.x + count.width <= trigger.x);
      assert.ok(await toolbar.evaluate(el => el.scrollWidth === el.clientWidth));
      if (process.env.MANAGEMENT_SCREENSHOTS) await toolbar.screenshot({ path: output + 'mobile-runtime-' + i + '.png' });
    }
    await picker.choose(runtimes[0].name);
    await status.click();
    const drawer = page.getByRole('dialog', { name: '会话', exact: true });
    await drawer.getByText('运行中 1/6', { exact: true }).waitFor();
    await drawer.getByRole('button', { name: '刷新会话' }).press('Escape');
    await drawer.waitFor({ state: 'hidden' });
    await menu.and(page.locator(':focus')).waitFor();
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test('agent execution starts a new chat in the chosen project and retains independent drafts', async () => {
  const runtimes = [{ id: 'default', name: '默认环境' }, { id: 'remote', name: '项目环境' }];
  const projects = [
    { id: 'a', name: '甲项目', runtimeId: 'remote', localDirectory: '/work/a' },
    { id: 'b', name: '乙项目', runtimeId: 'default', localDirectory: '/work/b' },
  ];
  const sessions = [
    { id: 'one', title: '甲的历史会话', projectId: 'a', runtimeId: 'remote', readOnly: true },
    { id: 'two', title: '无项目会话', runtimeId: 'default' },
  ];
  let submission;
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions(?:\/|$)/, async route => {
      const request = route.request();
      const path = new URL(request.url()).pathname;
      if (request.method() === 'POST') {
        submission = request.postDataJSON();
        sessions.unshift({ id: path.split('/').pop(), title: submission.prompt,
          projectId: submission.projectId, runtimeId: submission.runtimeId });
      }
      const data = path.endsWith('/agent-executions')
        ? { available: true, writable: true, sessions, projects, runtimes }
        : path.endsWith('/concurrency') ? []
        : { session: sessions.find(s => path.split('/').includes(s.id)), turns: [] };
      await route.fulfill({ json: { code: 10000, data } });
    });
  }, route => {
    const id = new URL(route.request().url()).searchParams.get('runtimeId');
    const windows = id === 'remote' ? [{ windowDurationMins: 300, remainingPercent: 31 }] : [];
    return route.fulfill({ json: { code: 10000, data: { windows } } });
  });
  const create = page.locator('#execution-session-list').getByRole('button', { name: '新建会话', exact: true });
  const input = page.getByRole('textbox', { name: '执行指令' });
  const runtime = runtimePickerFor(page);
  const inProject = async project => {
    await page.getByText('在「' + project.name + '」中开始新会话').waitFor();
    await runtime.check(runtimes.find(r => r.id === project.runtimeId).name);
    assert.ok(await runtime.trigger.isEnabled());
  };
  try {
    await page.getByRole('heading', { name: sessions[0].title }).waitFor();
    await runtime.check(runtimes[1].name);
    const limits = page.locator('.execution-toolbar').getByRole('button', { name: /运行时限额.*5 小时限额，剩余 31%/ });
    await limits.locator('circle[stroke-dasharray="31 100"]').waitFor();
    assert.equal(await page.locator('.execution-history-note .runtime-limits-trigger').count(), 0);
    await limits.click();
    await page.getByText('剩余 31%').waitFor();
    await page.keyboard.press('Escape');
    await runtime.choose('默认环境');
    await page.getByText('输入第一条指令，开始新的执行会话').waitFor();
    assert.equal(await page.locator('summary[aria-current=true]').count(), 0);
    await runtime.choose('项目环境');
    await openRecentChat(page, sessions[0].title);
    await create.click();
    await inProject(projects[0]);
    await input.fill('甲的草稿');
    await runtime.choose('默认环境');
    await page.getByText('输入第一条指令，开始新的执行会话').waitFor();
    assert.equal(await input.inputValue(), '');
    assert.equal(submission, undefined);
    await runtime.choose('项目环境');
    await openRecentChat(page, sessions[0].title);
    await create.click();
    await inProject(projects[0]);
    assert.equal(await input.inputValue(), '甲的草稿');
    const tree = page.getByRole('navigation', { name: '项目', exact: true });
    await runtime.choose('默认环境');
    await tree.locator('summary').filter({ hasText: '乙项目' }).click();
    await create.click();
    await inProject(projects[1]);
    assert.equal(await input.inputValue(), '');
    await input.fill('乙的草稿');
    await runtime.choose('项目环境');
    await tree.locator('summary').filter({ hasText: '甲项目' }).click();
    await create.click();
    await inProject(projects[0]);
    assert.equal(await input.inputValue(), '甲的草稿');
    await tree.locator('summary').filter({ hasText: '甲项目' }).click();
    await create.click();
    await page.getByText('输入第一条指令，开始新的执行会话').waitFor();
    await runtime.choose('默认环境');
    await openRecentChat(page, sessions[1].title);
    await create.click();
    await page.getByText('输入第一条指令，开始新的执行会话').waitFor();
    assert.ok(await runtime.trigger.isEnabled());
    await tree.locator('summary').filter({ hasText: '乙项目' }).click();
    await create.click();
    await inProject(projects[1]);
    assert.equal(await input.inputValue(), '乙的草稿');
    await page.setViewportSize({ width: 390, height: 844 });
    await runtime.choose('项目环境');
    await openRecentChat(page, sessions[0].title);
    await page.getByRole('button', { name: '会话', exact: true }).click();
    await create.click();
    await input.and(page.locator(':focus')).waitFor();
    await inProject(projects[0]);
    assert.equal(await input.inputValue(), '甲的草稿');
    await input.press('Enter');
    await page.getByRole('heading', { name: '甲的草稿' }).waitFor();
    assert.equal(submission.projectId, 'a');
    assert.equal(submission.runtimeId, 'remote');
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('agent execution follows each Codex endpoint when the model catalog and service tiers change', async () => {
  const runtimes = [{ id: 'rt-a', name: 'Codex A', workspace: '/a' }, { id: 'rt-b', name: 'Codex B', workspace: '/b' }];
  const catalog = (model, efforts) => ({ defaultModel: model, options: [
    { model, displayName: model, efforts, defaultEffort: efforts[0],
      serviceTiers: [{ id: 'elastic-v2', name: '弹性' }, { id: 'priority', name: '加速' }],
      defaultServiceTier: 'elastic-v2' },
  ] });
  const runtimeModels = { 'rt-a': catalog('model-a', ['max']), 'rt-b': catalog('model-b', ['vNext','low','future.V2']) };
  let sent;
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions(?:\/|$)/, async route => {
      const request = route.request();
      const path = new URL(request.url()).pathname;
      if (request.method() === 'POST') sent = request.postDataJSON();
      const data = path.endsWith('/agent-executions')
        ? { available: true, writable: true, sessions: [], runtimes, models: runtimeModels['rt-a'], runtimeModels }
        : path.endsWith('/concurrency') ? []
        : { session: { id: path.split('/').pop(), title: '动态选项', runtimeId: 'rt-b' }, turns: [] };
      await route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    const runtime = runtimePickerFor(page);
    const picker = page.getByRole('button', { name: /^模型与推理强度/ });
    const slider = page.getByRole('slider', { name: '推理强度' });
    const tier = page.getByRole('combobox', { name: '服务等级' });
    await runtime.check('Codex A');
    assert.match(await picker.getAttribute('aria-label'), /model-a，max/);
    const popup = page.getByRole('dialog', { name: '模型与推理强度' });
    await picker.click();
    assert.equal(await popup.getByText('max', { exact: true }).count(), 1);
    await page.keyboard.press('Escape');
    await runtime.choose('Codex B');
    await picker.click();
    assert.equal(await slider.getAttribute('aria-valuetext'), 'vNext');
    assert.equal(await popup.getByText('vNext', { exact: true }).count(), 1);
    assert.equal(await tier.inputValue(), 'elastic-v2');
    await tier.selectOption('priority');
    await slider.press('End');
    assert.equal(await slider.getAttribute('aria-valuetext'), 'future.V2');
    await slider.press('Escape');
    runtimeModels['rt-b'] = catalog('model-b', ['future.V3', 'high']);
    runtimeModels['rt-b'].options[0].serviceTiers = [{ id: 'burst.v1', name: '临时' }];
    runtimeModels['rt-b'].options[0].defaultServiceTier = 'default';
    await page.getByRole('button', { name: '刷新会话' }).click();
    await page.getByRole('button', { name: /model-b，future.V3/ }).click();
    assert.equal(await tier.inputValue(), 'default');
    assert.equal(await slider.getAttribute('max'), '1');
    await tier.selectOption('burst.v1');
    await slider.press('Escape');
    await page.getByRole('textbox', { name: '执行指令' }).fill('动态选项');
    await page.getByRole('button', { name: '发送', exact: true }).click();
    await page.getByRole('heading', { name: '动态选项' }).waitFor();
    assert.deepEqual(sent, { runtimeId: 'rt-b', prompt: '动态选项', model: 'model-b', effort: 'future.V3', serviceTier: 'burst.v1' });
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test('runtime limits show unlabeled rings in the toolbar before interaction and follow the selected runtime', async () => {
  const runtimes = [
    { id: 'desktop', name: 'Codex', workspace: '/one' },
    { id: 'other', name: 'Second runtime', workspace: '/two' },
  ];
  const reads = [];
  let delayed;
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions(?:\/|$)/, async route => {
      const url = new URL(route.request().url());
      const data = url.pathname.endsWith('/concurrency') ? [] : {
        available: true, writable: true, runtimes, sessions: [], suggestedPromptsAvailable: true,
        permissionPolicies: ['ASK', 'AUTO_REVIEW'], models: { defaultModel: 'demo', options: [
          { model:'demo', displayName:'Long model name', efforts:['high'] },
        ] },
      };
      await route.fulfill({ json: { code: 10000, data } });
    });
  }, async route => {
    const id = new URL(route.request().url()).searchParams.get('runtimeId');
    reads.push(id);
    if (reads.length === 2) await new Promise(resolve => { delayed = resolve; });
    const reset = Math.floor(Date.now() / 1000) + 7200;
    const data = id === 'desktop' ? { planType: 'prolite', balance: '0', windows: [
      { windowDurationMins: 300, remainingPercent: 0, resetsAt: reset },
      { windowDurationMins: 10080, remainingPercent: 89, resetsAt: reset + 86400 },
      { name: 'Fast', windowDurationMins: 90, remainingPercent: 97.5 },
    ] } : { windows: [{ windowDurationMins: 10080, remainingPercent: 61 }] };
    await route.fulfill({ json: { code: 10000, data } });
  });
  try {
    const toolbar = page.locator('.execution-toolbar');
    const button = toolbar.getByRole('button', { name: /^运行时限额/ });
    const panel = page.getByRole('group', { name: '运行时限额详情' });
    const rings = button.locator('.runtime-limit-ring');
    await button.locator('circle[stroke-dasharray="89 100"]').waitFor();
    assert.deepEqual(reads, ['desktop']);
    assert.equal(await panel.count(), 0);
    assert.equal(await page.locator('.execution-main .runtime-limits-trigger').count(), 0);
    assert.equal(await button.innerText(), '');
    assert.equal(await rings.locator('rect').count(), 3);
    assert.deepEqual(await rings.evaluateAll(nodes => nodes.map(n =>
      n.querySelector('circle[pathLength]')?.getAttribute('stroke-dasharray'))), [undefined, '89 100', '97.5 100']);
    assert.match(await button.getAttribute('aria-label'), /5 小时限额，剩余 0%，每周限额，剩余 89%，Fast · 90 分钟限额，剩余 97.5%/);
    if (process.env.MANAGEMENT_SCREENSHOTS) await toolbar.screenshot({path:output+'limits-toolbar.png'});
    await button.press('Enter');
    await panel.getByText('剩余 89%', { exact:true }).waitFor();
    assert.deepEqual(reads, ['desktop']);
    assert.match(await panel.innerText(), /Pro 套餐/);
    assert.equal(await panel.locator('time').count(), 2);
    assert.deepEqual(await panel.locator('strong').allTextContents(), ['5 小时限额','每周限额','Fast · 90 分钟限额','额度余额']);
    assert.deepEqual(await panel.locator('li span').allTextContents(), ['剩余 0%','剩余 89%','剩余 97.5%','0']);
    assert.deepEqual(await panel.locator('i').evaluateAll(nodes => nodes.map(n=>n.style.width)), ['0%','89%','97.5%']);
    if (process.env.MANAGEMENT_SCREENSHOTS) {
      await page.waitForTimeout(300);
      const rect = await panel.boundingBox();
      const row = await toolbar.boundingBox();
      await page.screenshot({ path: output + 'limits-dual.png', clip: {
        ...row, height: rect.y + rect.height - row.y + 12,
      } });
    }
    await page.keyboard.press('Tab');
    assert.ok(await panel.getByRole('button', {name:'刷新限额'}).evaluate(node => node === document.activeElement));
    await page.keyboard.press('Escape');
    await panel.waitFor({state:'hidden'});
    assert.ok(await button.evaluate(node => node === document.activeElement));
    const footer = page.locator('.execution-composer footer');
    const checkRow = async () => {
      const layout = await footer.evaluate(node => {
        const icons = Array.from(node.children, el => el.getBoundingClientRect()).filter(r => r.width);
        const centers = icons.map(r => r.top + r.height / 2);
        return { overflow: node.scrollWidth-node.clientWidth, rowDrift: Math.max(...centers)-Math.min(...centers) };
      });
      assert.ok(layout.overflow <= 1 && layout.rowDrift <= 2,JSON.stringify(layout));
    };
    for (const width of [320, 390, 769]) {
      await page.setViewportSize({width,height:720});
      await page.waitForTimeout(300);
      if (process.env.MANAGEMENT_SCREENSHOTS) await toolbar.screenshot({path:output+'limits-row-'+width+'.png'});
      await checkRow();
      const row = await toolbar.boundingBox();
      const anchor = await button.boundingBox();
      const week = await rings.nth(1).boundingBox();
      assert.ok(row.height <= 52 && row.x + row.width <= width);
      assert.ok(week.x + week.width <= anchor.x + anchor.width + 1, JSON.stringify({width,week,anchor}));
      if (width <= 390) {
        const runtimeName = toolbar.locator('.runtime-trigger span');
        assert.ok(await runtimeName.evaluate(el => el.clientWidth > 0 && el.scrollWidth <= el.clientWidth + 1));
      }
    }
    await button.click();
    const reloading = page.waitForRequest(req => req.url().endsWith('/rate-limits?runtimeId=desktop'));
    await panel.getByRole('button', {name:'刷新限额'}).click();
    await reloading;
    await button.locator('circle[stroke-dasharray="89 100"]').waitFor();
    await runtimePickerFor(page).choose('Second runtime');
    await panel.waitFor({state:'hidden'});
    await page.setViewportSize({width:320,height:650});
    await page.locator('.runtime-trigger').waitFor();
    await button.locator('circle[stroke-dasharray="61 100"]').waitFor();
    assert.equal(await rings.count(), 1);
    assert.equal(await button.innerText(), '');
    await button.click();
    await page.mouse.move(0,0);
    await panel.getByText('剩余 61%').waitFor();
    delayed();
    await page.waitForTimeout(400);
    assert.deepEqual(reads, ['desktop','desktop','other']);
    assert.doesNotMatch(await panel.innerText(), /89%|5 小时|额度余额|Pro 套餐/);
    assert.deepEqual(await panel.locator('strong').allTextContents(), ['每周限额']);
    const box = await panel.boundingBox();
    const anchor = await button.boundingBox();
    assert.ok(box.x >= 0 && box.x + box.width <= 320 && box.y >= 0 && box.y >= anchor.y + anchor.height);
    await checkRow();
    assert.ok((await footer.locator('.execution-policy-icon').boundingBox()).width >= 15);
    if (process.env.MANAGEMENT_SCREENSHOTS) await page.screenshot({path:output+'limits-narrow.png'});
    await page.getByText('输入第一条指令，开始新的执行会话').click();
    await panel.waitFor({state:'hidden'});
    assert.deepEqual(errors, []);
  } finally { delayed?.(); await page.close(); }
});

test('runtime limits handle an unbound profile, failure, retry, absent windows and reset refresh', async () => {
  let reads = 0;
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.clock.install();
    await page.route(/\/agent-executions(?:\/|$)/, async route => {
      const url = new URL(route.request().url());
      const data = url.pathname.endsWith('/concurrency') ? []
        : { available: true, writable: true, workspace: '/demo', sessions: [] };
      await route.fulfill({ json: { code: 10000, data } });
    });
  }, async route => {
    assert.equal(new URL(route.request().url()).search, '');
    reads++;
    if (reads === 1) return route.fulfill({ status: 503, json: failureEnvelope({ code: 40112, message: 'unavailable' }) });
    const data = reads === 2 ? { windows: [] } : { unlimited: true, availableResets: 2, windows: [
      { windowDurationMins: 300, remainingPercent: reads === 3 ? 6 : reads === 4 ? 95 : 100,
        resetsAt: Math.floor(Date.now()/1000) + (reads === 3 ? 4 : 3600) },
    ] };
    await route.fulfill({ json: { code: 10000, data } });
  });
  try {
    const panel = page.getByRole('group', { name:'运行时限额详情' });
    const refresh = panel.getByRole('button', { name:'刷新限额' });
    const button = page.locator('.execution-toolbar .runtime-limits-trigger');
    await page.getByRole('button',{name:'运行时限额，读取失败'}).waitFor();
    await button.click();
    await panel.getByText(/暂时无法读取限额/).waitFor();
    await refresh.click();
    await panel.getByText('当前运行时暂未提供限额信息').waitFor();
    assert.doesNotMatch(await panel.innerText(), /0%|余额/);
    assert.equal(await button.locator('circle[pathLength]').count(), 0);
    await refresh.click();
    await panel.getByText('剩余 6%').waitFor();
    await panel.getByText('不限').waitFor();
    await panel.getByText('可用重置次数').waitFor();
    await button.locator('circle[stroke-dasharray="6 100"]').waitFor();
    await refresh.press('Escape');
    await panel.waitFor({state:'hidden'});
    await page.clock.fastForward(6500);
    await button.locator('circle[stroke-dasharray="95 100"]').waitFor();
    assert.equal(reads, 4);
    const setHidden = hidden => page.evaluate(value => {
      Object.defineProperty(document, 'hidden', { configurable: true, value });
      document.dispatchEvent(new Event('visibilitychange'));
    }, hidden);
    await setHidden(true);
    await page.clock.fastForward(70000);
    assert.equal(reads, 4);
    await setHidden(false);
    await button.locator('circle[stroke-dasharray="100 100"]').waitFor();
    assert.equal(reads, 5);
    assert.deepEqual(errors,[]);
  } finally { await page.close(); }
});

test('agent execution uses only the selected native catalog and submits supported model levels', async () => {
  const native = { modelSelection: true, desktopHistory: false, imageInput: false, permissionPolicies: ['ASK'] };
  const runtimes = [
    { id: 'deep', name: 'DeepSeek Harness', workspace: '/deep', capabilities: native },
    { id: 'claude', name: 'Claude Code', workspace: '/claude', capabilities: native },
  ];
  const key = '["account","pro"]';
  const catalogs = {
    deep: { defaultModel: 'custom', options: [
      { model: 'custom', displayName: 'deepseek-v4.1-flash-1214', efforts: [] },
      { model: key, displayName: 'DeepSeek Pro', efforts: ['off','low','high','max'], defaultEffort: 'high' },
    ] },
    claude: { defaultModel: 'sonnet', options: [
      { model: 'sonnet', displayName: 'Sonnet', efforts: ['low','medium','high','xhigh','max'] },
      { model: 'haiku', displayName: 'Haiku', efforts: [] },
    ] },
  };
  const sessions = [];
  const submissions = [];
  let reads = 0;
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.clock.install();
    await page.route(/\/agent-executions(?:\/|$)/, async route => {
      const request = route.request();
      const path = new URL(request.url()).pathname;
      const runtimeId = path.split('/').at(-2);
      let data;
      if (path.endsWith('/agent-executions')) {
        data = { available: true, writable: true, sessions, runtimes, permissionPolicies: ['ASK'],
          models: { defaultModel: 'codex', options: [{ model: 'codex', displayName: 'Codex only', efforts: ['high'] }] } };
      } else if (path.endsWith('/models')) {
        reads++;
        data = reads === 1 ? { options: [] }
          : reads === 2 ? { defaultModel: 'custom', options: [catalogs.deep.options[0]] }
          : catalogs[runtimeId];
      } else if (path.endsWith('/concurrency')) data = [];
      else {
        if (request.method() === 'POST') {
          const body = request.postDataJSON();
          submissions.push(body);
          sessions.unshift({ id: path.split('/').pop(), title: body.prompt, runtimeId: body.runtimeId });
        }
        data = { session: sessions[0], contextUsage: sessions[0]?.runtimeId === 'deep'
          ? {usedTokens: 369000, windowTokens: 950000} : {usedTokens: 9000, windowTokens: 200000},
          turns: [{ ...submissions.at(-1), id: sessions[0]?.id, approvals: [], steps: [], seconds: 1, status: 'SUCCEEDED', text: 'ok' }] };
      }
      await route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    const picker = page.getByRole('button', { name: /^模型与推理强度/ });
    const slider = page.getByRole('slider', { name:'推理强度' });
    const runtime = runtimePickerFor(page);
    const selectModel = async name => {
      await page.getByRole('button', { name: /^选择模型，/ }).click();
      assert.equal(await page.getByText('Codex only').count(),0);
      await page.getByRole('menuitemradio', {name,exact:true}).click();
    };
    await page.getByRole('button', {name:/重试加载模型/}).click();
    await picker.waitFor();
    assert.equal(reads, 2);
    await page.clock.fastForward(4000);
    await picker.click();
    await page.getByText('当前模型未提供推理档位').waitFor();
    assert.equal(reads, 3);
    assert.equal(await slider.count(),0);
    assert.equal(await page.getByRole('button', {name:'加速',exact:true}).count(),0);
    await selectModel('DeepSeek Pro');
    assert.equal(await slider.getAttribute('aria-valuetext'),'high');
    await page.getByRole('group', {name:'推理档位'}).getByRole('button',{name:'off',exact:true}).click();
    assert.equal(await slider.getAttribute('aria-valuetext'),'off');
    await page.keyboard.press('Escape');
    await page.getByRole('textbox', {name:'执行指令'}).fill('test');
    await page.getByRole('button', {name:'发送',exact:true}).click();
    await page.getByRole('heading', {name:'test',exact:true}).waitFor();
    assert.deepEqual(submissions[0],{runtimeId:'deep',model:key,effort:'off',prompt:'test',permissionPolicy:'ASK'});
    await page.setViewportSize({width:320,height:780});
    const usage = page.locator('.execution-context-usage');
    await usage.click();
    // A tap can synthesize mouseout immediately after click.
    await page.mouse.move(0, 0);
    await page.clock.fastForward(650);
    await page.getByText('39% 已用（剩余 61%）', {exact:true}).waitFor();
    await page.getByText('已用 369k 标记，共 950k', {exact:true}).waitFor();
    await usage.click();
    await page.clock.fastForward(650);
    await page.locator('.execution-context-tooltip').waitFor({state:'hidden'});
    await runtime.choose('Claude Code');
    await page.getByRole('button', {name:'上下文窗口，暂无用量数据'}).waitFor();
    await page.getByRole('button',{name:/^模型与推理强度，Sonnet/}).click();
    assert.equal(await slider.getAttribute('aria-valuetext'),'默认');
    await slider.press('End');
    assert.equal(await slider.getAttribute('aria-valuetext'),'max');
    await selectModel('Haiku');
    assert.equal(await slider.count(),0);
    await page.keyboard.press('Escape');
    await page.getByRole('textbox',{name:'执行指令'}).fill('next');
    await page.getByRole('button', {name:'发送',exact:true}).click();
    await page.getByRole('heading', {name:'next',exact:true}).waitFor();
    assert.match(await usage.getAttribute('aria-label'), /5% 已用（剩余 95%）/);
    assert.deepEqual(submissions[1],{runtimeId:'claude',model:'haiku',prompt:'next',permissionPolicy:'ASK'});
    assert.deepEqual(errors,[]);
  } finally { await page.close(); }
});

test('agent execution switches away from a bound chat and submits only to the selected runtime', async () => {
  const codex = { id: 'codex', name: 'Codex', workspace: '/codex' };
  const claude = {
    id: 'claude', name: 'Claude Code', workspace: '/claude',
    capabilities: { imageInput: false, modelSelection: false, desktopHistory: false, permissionPolicies: ['ASK'] },
  };
  const original = { id: 'original', title: '原会话', runtimeId: codex.id, workspace: '/codex/chat' };
  const sessions = [original];
  let runtimes = [claude, codex];
  const submissions = [];
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions(?:\/|$)/, async route => {
      const request = route.request();
      const path = new URL(request.url()).pathname;
      if (request.method() === 'POST') {
        const body = request.postDataJSON();
        submissions.push({ path, body });
        sessions.unshift({ id: path.split('/').pop(), title: body.prompt, runtimeId: body.runtimeId });
      }
      const data = path.endsWith('/agent-executions')
        ? { available: true, writable: true, sessions, runtimes,
            permissionPolicies: ['ASK', 'FULL_ACCESS'],
            models: { defaultModel: 'model', options: [{ model: 'model', displayName: '模型', efforts: ['high'] }] } }
        : path.endsWith('/concurrency') ? []
        : { session: sessions.find(s => path.split('/').includes(s.id)), turns: [] };
      await route.fulfill({ json: { code: 10000, data } });
    });
  });
  const runtime = runtimePickerFor(page);
  const input = page.getByRole('textbox', { name: '执行指令' });
  const attach = page.getByRole('button', { name: '添加图片或附件' });
  const models = page.getByRole('button', { name: /^模型与推理强度/ });
  const send = page.getByRole('button', { name: '发送', exact: true });
  const file = { name: 'draft.txt', mimeType: 'text/plain', buffer: Buffer.from('draft') };
  try {
    await input.fill('原会话的草稿');
    await page.getByLabel('选择图片或附件').setInputFiles(file);
    await runtime.check(codex.name);
    await models.waitFor();
    await page.setViewportSize({ width: 390, height: 844 });
    await runtime.choose(claude.name);
    await page.getByRole('heading', { name: '新会话', exact: true }).waitFor();
    assert.equal(await input.inputValue(), '');
    assert.equal(await page.getByText(file.name).count(), 0);
    assert.ok(await attach.isDisabled());
    assert.equal(await models.count(), 0);
    await input.fill('切换后执行');
    await runtime.choose(codex.name);
    await page.getByLabel('选择图片或附件').setInputFiles(file);
    await runtime.choose(claude.name);
    assert.equal(await input.inputValue(), '切换后执行');
    await page.getByText(/不支持附件/).waitFor();
    assert.ok(await send.isDisabled());
    await page.getByRole('button', { name: '移除 ' + file.name }).click();
    assert.equal(submissions.length, 0);
    await send.click();
    await page.getByRole('heading', { name: '切换后执行' }).waitFor();
    assert.equal(submissions.length, 1);
    assert.equal(submissions[0].path, turnRoot + '/' + sessions[0].id + '/turns/' + sessions[0].id);
    assert.deepEqual(submissions[0].body, { runtimeId: claude.id, prompt: '切换后执行', permissionPolicy: 'ASK' });
    await runtime.choose(codex.name);
    await openRecentChat(page, original.title);
    await models.waitFor();
    await runtime.check(codex.name);
    assert.equal(await input.inputValue(), '原会话的草稿');
    await page.getByText(file.name).waitFor();
    await runtime.choose(claude.name);
    await page.reload();
    await page.getByRole('heading', { name: '新会话', exact: true }).waitFor();
    await runtime.check(claude.name);
    await page.setViewportSize({ width: 1280, height: 900 });
    await input.fill('等待重连');
    runtimes = [codex];
    await page.getByRole('button', { name: '刷新会话' }).click();
    await page.getByText(/当前运行时不可用/).waitFor();
    await runtime.check('运行时不可用');
    assert.ok(await send.isDisabled());
    await input.press('Enter');
    await runtime.choose(codex.name);
    await models.waitFor();
    assert.ok(await send.isEnabled());
    assert.equal(await input.inputValue(), '等待重连');
    assert.equal(submissions.length, 1);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('agent execution scopes pins, projects, recent chats and live counts to the displayed runtime', async () => {
  const runtimes = [
    { id: 'a', name: '开发机', workspace: '/work' },
    { id: 'b', name: '测试机', workspace: '/work' },
    { id: 'c', name: '空闲机', workspace: '/work' },
  ];
  const index = {
    available: true, writable: true, runtimes,
    projects: [
      { id: 'p1', runtimeId: 'a', name: '开发项目' },
      { id: 'p2', runtimeId: 'b', name: '测试项目' },
      { id: 'p3', runtimeId: 'b', name: '测试归档' },
    ],
    pinnedProjectIds: ['p2', 'p1'],
    sessions: [
      { id: 'one', runtimeId: 'a', projectId: 'p1', title: '开发会话' },
      { id: 'two', runtimeId: 'b', projectId: 'p2', title: '测试会话', readState: { unread: true, revision: '1' } },
      { id: 'three', runtimeId: 'a', title: '开发中', serverRunning: true },
    ],
  };
  let publish;
  const reads = [];
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions(?:\/|$)/, route => {
      const path = new URL(route.request().url()).pathname;
      if (path.endsWith('/read-state')) reads.push(path);
      const session = index.sessions.find(chat => path.endsWith('/' + chat.id));
      const data = path === turnRoot ? index : { session, turns: [] };
      return route.fulfill({ json: { code: 10000, data } });
    });
    await page.routeWebSocket(/\/ws\/v1\/agent-executions/, socket => {
      const send = data => socket.send(JSON.stringify(data));
      publish = () => send({ method: 'summer/session/index', params: index });
      socket.onMessage(raw => {
        const { id, method } = JSON.parse(raw);
        if (method === 'thread/list') {
          send({ method: 'summer/runtime/concurrencyChanged', params: runtimes.map((r, i) => ({
            runtimeId: r.id, currentConcurrency: i ? 0 : 1, maxConcurrency: i + 2,
          })) });
          publish();
        }
        send({ id, result: true });
      });
    });
  });
  try {
    const bar = runtimePickerFor(page);
    const choose = i => bar.choose(runtimes[i].name);
    const list = page.locator('#execution-session-list');
    const pins = list.getByRole('navigation', { name: '置顶' });
    const recent = list.getByRole('navigation', { name: '最近会话' });
    await list.getByText('运行中 1/2').waitFor();
    await pins.getByText('开发项目').waitFor();
    assert.equal(await list.getByText(/测试/).count(), 0);
    await choose(1);
    await list.getByText('运行中 0/3').waitFor();
    await pins.getByText('测试项目').waitFor();
    await list.getByText('测试归档').waitFor();
    assert.equal(await list.getByText(/开发/).count(), 0);
    assert.equal(await list.locator('.execution-unread-dot').count(), 2);
    index.sessions.unshift(
      { id: 'other', runtimeId: 'a', title: '开发更新', serverRunning: true },
      { id: 'live', runtimeId: 'b', title: '测试更新', serverRunning: true }
    );
    publish();
    await list.getByText('运行中 1/3').waitFor();
    await recent.getByText('测试更新').waitFor();
    assert.equal(await list.getByText(/开发/).count(), 0);
    await choose(2);
    await recent.getByText('暂无会话').waitFor();
    assert.equal(await pins.count(), 0);
    assert.equal(await list.locator('summary').count(), 0);
    await page.setViewportSize({ width: 320, height: 780 });
    await choose(0);
    await page.getByRole('button', { name: '会话', exact: true }).click();
    await recent.getByText('开发更新').waitFor();
    await list.getByText('运行中 2/2').waitFor();
    assert.equal(await list.getByText(/测试/).count(), 0);
    assert.deepEqual(reads, []);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('agent execution resizes the desktop session sidebar independently of scrolling and the mobile drawer', async () => {
  const projects = Array.from({ length: 36 }, (_, i) => ({ id: String(i), name: '项目 ' + i }));
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions(?:\/|$)/, route => {
      const data = route.request().url().endsWith('/agent-executions')
        ? { available: true, writable: true, projects, sessions: [] } : [];
      return route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    const panel = page.locator('.agent-execution');
    const sidebar = panel.locator('aside#execution-session-list');
    const divider = panel.getByRole('separator', { name: '调整会话栏宽度' });
    const input = page.getByRole('textbox', { name: '执行指令' });
    const checkFixedButton = async list => {
      const create = list.getByRole('button', { name: '新建会话', exact: true });
      const sections = list.locator('.execution-session-sections');
      await create.click({ trial: true });
      const top = (await create.boundingBox()).y;
      await sections.evaluate(el => { el.scrollTop = el.scrollHeight; });
      assert.ok(await sections.evaluate(el => el.scrollTop > 0));
      assert.equal((await create.boundingBox()).y, top);
      await create.click({ trial: true });
    };
    const checkWidth = async width => {
      await panel.locator('.execution-session-resizer[aria-valuenow="' + width + '"]').waitFor();
      const side = await sidebar.boundingBox();
      const handle = await divider.boundingBox();
      const main = await panel.locator('.execution-main').boundingBox();
      assert.equal(side.width, width);
      assert.equal(side.x + width, main.x);
      assert.equal(handle.x + handle.width / 2, main.x);
      assert.equal(handle.y, side.y);
      assert.equal(handle.height, side.height);
      assert.equal(await sidebar.evaluate(el => el.scrollWidth - el.clientWidth), 0);
    };
    await sidebar.getByText('项目 35', { exact: true }).waitFor();
    const initial = (await sidebar.boundingBox()).width;
    assert.ok(initial >= 240 && initial <= 288);
    await input.fill('调整宽度时保留草稿');
    await checkFixedButton(sidebar);
    await checkWidth(initial);
    const handle = await divider.boundingBox();
    const x = handle.x + handle.width / 2, y = handle.y + 60;
    await page.mouse.move(x, y);
    await page.mouse.down();
    await page.mouse.move(x + 80, y, { steps: 4 });
    await page.mouse.up();
    await checkWidth(initial + 80);
    await divider.press('ArrowLeft');
    await checkWidth(initial + 70);
    await divider.press('Home');
    await checkWidth(200);
    await divider.press('End');
    await checkWidth(480);
    // Simulate a wider main navigation without changing the viewport.
    await panel.evaluate(el => {
      el.parentElement.style.width = '702px';
      el.parentElement.style.boxSizing = 'content-box';
    });
    await checkWidth(350);
    await page.getByRole('button', { name: '最大化', exact: true }).click();
    await checkWidth(480);
    await page.getByRole('button', { name: '还原', exact: true }).click();
    await checkWidth(350);
    await panel.evaluate(el => { el.parentElement.style.width = ''; });
    await checkWidth(480);
    await page.setViewportSize({ width: 390, height: 844 });
    await page.getByRole('button', { name: '会话', exact: true }).click();
    const drawer = page.getByRole('dialog', { name: '会话', exact: true });
    await drawer.waitFor();
    await checkFixedButton(drawer);
    assert.equal(await divider.count(), 0);
    await page.setViewportSize({ width: 1280, height: 900 });
    await checkWidth(480);
    assert.equal(await input.inputValue(), '调整宽度时保留草稿');
    await input.fill('');
    await page.reload();
    await checkWidth(480);
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test('agent execution keeps project editing in the more menu and chats compact in the sidebar and drawer', async () => {
  const projects = [
    { id: 'a', name: 'Summer 移动端会话界面优化项目', runtimeId: 'runtime-a', repositoryId: 'repo', repositoryDirectory: 'sync', localDirectory: '/work/demo' },
    { id: 'b', name: 'AICT' },
  ];
  const sessions = [
    { id: 'one', projectId: 'a', title: '优化移动端布局并检查长标题显示', serverRunning: true },
    { id: 'two', projectId: 'a', title: '修改权限管理' },
    { id: 'three', projectId: 'a', title: '修复文件上传问题', desktopRunning: true },
  ];
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route('**/api/v1/platform/file-repositories', route => route.fulfill({ json: { code: 10000, data: [] } }));
    await page.route('**/file-storage-policies/repositories/repo/folders?*', route => route.fulfill({ json: { code: 10000, data: [] } }));
    await page.route(/\/agent-executions(?:\/|$)/, async route => {
      const path = new URL(route.request().url()).pathname;
      const data = path.endsWith('/agent-executions')
        // Also exercise a cached response from a server that still includes project numbers.
        ? { available: true, writable: true, projects: [{ ...projects[0], businessCode: 'XM-000001' }, projects[1]], sessions }
        : path.endsWith('/files') ? [{name:'notes.txt',size:3,directory:false,modifiedAtMillis:123}]
        : path.endsWith('/preview') ? {entry:{name:'notes.txt'},text:'abc',truncated:false}
        : path.endsWith('/concurrency') ? [] : { session: sessions[0], turns: [] };
      await route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    const sidebar = page.locator('aside#execution-session-list');
    const drawer = page.getByRole('dialog', { name: '会话', exact: true });
    const toggle = page.getByRole('button', { name: '会话', exact: true });
    const edit = page.getByRole('menuitem', { name: '编辑项目', exact: true });
    const form = page.locator('form.execution-project-form');
    const checkEditor = async project => {
      await edit.waitFor({ state: 'hidden' });
      assert.equal(await form.locator('input').first().inputValue(), project.name);
      assert.equal(await form.getByRole('button', { name: /复制编号|复制原始 ID/ }).count(), 0);
      assert.doesNotMatch(await form.innerText(), /XM-000001|历史记录/);
      await form.getByRole('button', { name: '取消', exact: true }).click();
      await form.waitFor({ state: 'hidden' });
    };
    const checkFolder = async (project, open) => {
      assert.equal(await project.locator('.execution-folder-open').isVisible(), open);
      assert.equal(await project.locator('.execution-folder-closed').isVisible(), !open);
    };
    for (const width of [1280, 769, 320]) {
      const mobile = width === 320;
      await page.setViewportSize({ width, height: width === 769 ? 480 : 844 });
      if (mobile) await toggle.click();
      const list = mobile ? drawer : sidebar;
      const row = list.locator('.execution-project-row').first();
      const more = row.getByRole('button', { name: '更多操作 ' + projects[0].name });
      const plain = list.locator('.execution-project-row').last();
      const plainMore = plain.getByRole('button', { name: '更多操作 AICT' });
      const active = row.locator('button[aria-current="page"]');
      await active.waitFor();
      if (mobile) {
        await page.waitForFunction(() => !document.querySelector('.arco-drawer').getAnimations().length);
      }
      assert.equal(await active.locator('svg').count(), 0);
      assert.ok(await list.locator('.execution-recent-chats button svg').first().isVisible());
      const actions = list.locator('.execution-project-tools');
      assert.equal(await row.locator('summary').innerText(), projects[0].name);
      assert.equal(await list.getByRole('button', { name: /复制编号|复制原始 ID/ }).count(), 0);
      assert.equal(await list.getByPlaceholder(/编号/).count(), 0);
      assert.equal(await actions.getByRole('button', { name: /新建会话|编辑项目/ }).count(), 0);
      for (const button of [more, plainMore]) {
        assert.ok(await button.isEnabled());
        assert.equal(await button.getAttribute('aria-expanded'), 'false');
      }
      assert.equal(await plain.locator('.execution-project-tools button').count(), 1);
      const layout = await row.evaluate(el => {
        const rect = node => node.getBoundingClientRect().toJSON();
        const chat = el.querySelector('[aria-current="page"]');
        const title = chat.querySelector('span');
        const ring = chat.querySelector('.execution-activity-ring');
        const next = rect(el.nextElementSibling);
        return {
          overflow: el.scrollWidth - el.clientWidth,
          summary: rect(el.querySelector('summary')),
          name: rect(el.querySelector('summary span')),
          tools: [...el.querySelectorAll('.execution-project-tools button')].map(rect),
          gap: next.top - rect(el).bottom,
          plainHeight: next.height,
          chatHeight: chat.offsetHeight,
          // Measure the layout box independently of the spinning ring's transform.
          ringWidth: ring.offsetWidth,
          ringGap: ring.offsetLeft - title.offsetLeft - title.offsetWidth,
        };
      });
      const { summary, name, tools } = layout;
      assert.equal(layout.overflow, 0);
      assert.equal(tools.length, 1);
      assert.ok(name.width >= 60 && name.right <= tools[0].left);
      for (const tool of tools) {
        assert.ok(tool.width >= 28 && tool.height >= 28);
        assert.ok(tool.top >= summary.top && tool.bottom <= summary.bottom);
        assert.ok(tool.right <= summary.right);
      }
      assert.equal(summary.height, layout.plainHeight);
      assert.ok(summary.height <= 36);
      assert.ok(layout.gap > 0 && layout.gap <= 4);
      assert.ok(layout.chatHeight <= 36);
      assert.equal(layout.ringWidth, 14);
      assert.ok(layout.ringGap >= 12);
      assert.ok((await list.locator('.execution-recent-chats button').first().boundingBox()).height <= 36);
      const client = list.locator('.execution-recent-chats').getByRole('button', { name: sessions[2].title + ' 客户端执行中' });
      await client.focus();
      await active.hover();
      await page.waitForTimeout(350); // Allow for Arco's 200 ms hover delay.
      assert.deepEqual(await page.getByRole('tooltip').filter({ hasText: /^(客户端|服务端)执行中$/ }).allTextContents(), []);
      if (process.env.MANAGEMENT_SCREENSHOTS && width !== 769) {
        await page.mouse.move(0, 0);
        const target = mobile ? page.locator('.arco-drawer') : sidebar;
        await target.screenshot({ path: output + '/agent-' + (mobile ? 'mobile' : 'desktop') + '-projects.png' });
      }
      await more.focus();
      assert.ok(await more.evaluate(el => el === document.activeElement));
      await page.keyboard.press('ArrowDown');
      await page.waitForSelector('.execution-project-menu [role="menuitem"]:focus');
      assert.equal(await more.getAttribute('aria-expanded'), 'true');
      assert.deepEqual(await page.locator('.execution-project-menu [role="menuitem"]').allTextContents(),
        ['编辑项目', '新建会话', '项目文件', '归档项目', '移除项目']);
      assert.equal(await page.getByRole('menuitem', { name: '置顶项目' }).count(), 0);
      await page.keyboard.press('Escape');
      await edit.waitFor({ state: 'hidden' });
      assert.ok(await more.evaluate(el => el === document.activeElement));
      await page.keyboard.press('Enter');
      await page.waitForSelector('.execution-project-menu [role="menuitem"]:focus');
      await page.keyboard.press('Enter');
      await checkEditor(projects[0]);
      await more.click();
      await page.getByRole('menuitem', { name: '项目文件' }).click();
      const files = page.locator('.execution-project-files');
      await files.getByText('notes.txt', {exact:true}).click();
      await files.locator('pre').getByText('abc').waitFor();
      await files.getByRole('button', {name:'返回'}).click();
      const [download] = await Promise.all([page.waitForEvent('download'),files.getByText('同步配置').click()]);
      const config = JSON.parse(await (await import('node:fs/promises')).readFile(await download.path(), 'utf8'));
      assert.equal(config.projectId,projects[0].id);
      assert.equal(config.mode,'upload');
      assert.equal(Object.hasOwn(config, 'tokenFile'), false);
      assert.ok(await files.evaluate(node => node.scrollWidth <= node.clientWidth + 1));
      await page.keyboard.press('Escape');
      await files.waitFor({state:'hidden'});
      assert.ok(await active.isVisible());
      const folder = plain.locator('summary');
      await plainMore.click();
      await edit.click();
      await checkEditor(projects[1]);
      await checkFolder(plain, false);
      await folder.click();
      await plain.getByText('暂无会话').waitFor();
      assert.equal(await folder.getAttribute('aria-current'), 'true');
      await checkFolder(plain, true);
      // The previous project stays expanded when the selection moves.
      await checkFolder(row, true);
      if (mobile) {
        await drawer.getByRole('button', { name: '新建会话', exact: true }).click();
        await drawer.waitFor({ state: 'hidden' });
        await page.getByText('在「AICT」中开始新会话').waitFor();
        await toggle.click();
        await plain.getByRole('button', { name: '新会话', exact: true }).waitFor();
        await checkFolder(plain, true);
      } else {
        await folder.click();
        await plain.getByText('暂无会话').waitFor({ state: 'hidden' });
        await checkFolder(plain, false);
        await row.locator('summary').click();
        assert.ok(await active.isVisible());
      }
    }
    await page.setViewportSize({ width: 1280, height: 900 });
    await sidebar.getByRole('button', { name: /更多操作 Summer/ }).waitFor();
    assert.equal(await sidebar.getByRole('textbox').count(), 0);
    assert.equal(await sidebar.locator('.execution-project-row').count(), 2);
    assert.equal(await sidebar.getByRole('button', { name: '置顶', exact: true }).count(), 0);
    assert.equal(await edit.count(), 0);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('agent execution archives and restores a project across the sidebar, manager and draft', async () => {
  const runtimes = [
    { id: 'native', name: 'DeepSeek Harness', workspace: '/work' },
    { id: 'codex', name: 'Codex', workspace: '/desktop' },
  ];
  let project = {
    id: 'sample', name: '工作项目', runtimeId: 'native', localDirectory: '/work/project',
    repositoryId: 'repo', repositoryDirectory: 'sync', version: 1, archived: false,
  };
  const updates = [];
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route('**/api/v1/platform/file-repositories', route => route.fulfill({ json: { code: 10000, data: [] } }));
    await page.route(/\/agent-executions(?:\/|$)/, async route => {
      const path = new URL(route.request().url()).pathname;
      let data = [];
      if (path.endsWith('/agent-executions')) {
        data = { available: true, runtimes, sessions: [], projects: [project], pinnedProjectIds: [project.id] };
      } else if (path.endsWith('/projects/sample') && route.request().method() === 'PUT') {
        const update = route.request().postDataJSON();
        updates.push(update);
        data = project = { ...project, archived: update.archived, version: project.version + 1 };
      }
      await route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    const button = name => page.getByRole('button', { name, exact: true });
    const more = button('更多操作 工作项目');
    const manager = page.locator('.execution-project-manager:visible');
    const manage = async action => {
      await more.click();
      await page.getByRole('menuitem', { name: action, exact: true }).click();
    };
    const draft = page.locator('textarea[aria-label=执行指令]');
    await manage('新建会话');
    await draft.fill('未发送的草稿');
    await manage('归档项目');
    await button('取消').click();
    assert.equal(updates.length, 0);
    await manage('归档项目');
    await button('确认归档').click();
    await more.waitFor({ state: 'hidden' });
    await button('恢复项目').waitFor();
    assert.equal(await draft.count(), 0);
    await button('项目管理').click();
    await manager.getByText('已归档 1', { exact: true }).click();
    const search = manager.getByPlaceholder('搜索项目名称或目录');
    await search.fill('other');
    await manager.getByText('未找到匹配的项目').waitFor();
    await search.fill('/work/project');
    await manager.getByRole('button', { name: '恢复', exact: true }).click();
    await button('确认恢复').click();
    await manager.getByText('使用中 1', { exact: true }).click();
    await manager.getByRole('combobox', { name: '筛选运行时' }).selectOption('codex');
    await manager.getByRole('button', { name: '创建项目', exact: true }).click();
    const editor = page.locator('form.execution-project-form');
    assert.equal(await editor.getByRole('combobox', { name: '运行时', exact: true }).inputValue(), 'codex');
    await editor.getByRole('button', { name: '取消' }).click();
    await manager.waitFor();
    await page.keyboard.press('Escape');
    await manager.waitFor({ state: 'hidden' });
    await page.locator('#execution-pinned-projects').getByText('工作项目', { exact: true }).waitFor();
    assert.equal(await draft.inputValue(), '未发送的草稿');
    assert.deepEqual(updates.map(p => [p.archived, p.version, p.localDirectory]), [
      [true, 1, '/work/project'], [false, 2, '/work/project'],
    ]);
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test('agent execution folds sidebar sections independently without losing drafts or expanded lists', async () => {
  const projects = [{ id: 'a', name: 'summer' }, { id: 'b', name: 'aict' }];
  const sessions = Array.from({ length: 6 }, (_, i) => ({
    id: 's' + i, title: '历史会话 ' + i, projectId: 'b', serverRunning: i === 1,
  }));
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route('**/api/v1/platform/file-repositories', route =>
      route.fulfill({ json: { code: 10000, data: [] } }));
    await page.route(/\/agent-executions(?:\/|$)/, route => {
      const path = new URL(route.request().url()).pathname;
      const data = path.endsWith('/agent-executions')
        ? { available: true, writable: true, projects, sessions, pinnedProjectIds: ['a'] }
        : path.endsWith('/concurrency') ? [] : { session: sessions[0], turns: [] };
      return route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    const list = page.locator('#execution-session-list');
    const toggle = name => list.getByRole('button', { name, exact: true });
    const group = name => list.getByRole('navigation', { name, exact: true });
    const labels = ['置顶', '项目', '最近会话'];
    const check = async (...visible) => {
      const create = await toggle('新建会话').boundingBox();
      const pinned = await toggle('置顶').boundingBox();
      assert.ok(create && pinned && create.y + create.height <= pinned.y);
      assert.equal(await page.getByRole('button', { name: '新建会话', exact: true }).count(), 1);
      for (const name of labels) {
        assert.equal(await toggle(name).getAttribute('aria-expanded'), String(visible.includes(name)));
        assert.equal(await group(name).isVisible(), visible.includes(name));
      }
    };
    await group('项目').locator('[aria-current="page"]').waitFor();
    await check(...labels);
    const input = page.getByRole('textbox', { name: '执行指令' });
    await input.fill('保留草稿');
    for (const name of ['项目', '最近会话'])
      await group(name).getByRole('button', { name: '展开显示' }).click();
    await toggle('项目').press('Enter');
    await check('置顶', '最近会话');
    await toggle('置顶').click();
    await check('最近会话');
    await toggle('最近会话').press('Space');
    await check();
    assert.ok(await list.getByText('运行中 1', { exact: true }).isVisible());
    await toggle('创建项目').click();
    await page.locator('.execution-project-form').getByRole('button', { name: '取消' }).click();
    await page.locator('.execution-project-form').waitFor({ state: 'hidden' });
    await Promise.all([page.waitForResponse(r => r.url().endsWith('/agent-executions')), toggle('刷新会话').click()]);
    await check();
    for (const name of ['项目', '最近会话']) {
      await toggle(name).click();
      await group(name).getByText('历史会话 5', { exact: true }).waitFor();
    }
    assert.equal(await input.inputValue(), '保留草稿');
    await page.setViewportSize({ width: 320, height: 740 });
    await page.getByRole('button', { name: '会话', exact: true }).click();
    await toggle('最近会话').waitFor();
    await check('项目', '最近会话');
    for (const name of labels) await toggle(name).click();
    await check('置顶');
    assert.ok(await list.evaluate(el => el.scrollWidth <= el.clientWidth));
    await page.keyboard.press('Escape');
    await page.setViewportSize({ width: 1280, height: 900 });
    await page.locator('aside#execution-session-list').waitFor();
    await check('置顶');
    assert.equal(await input.inputValue(), '保留草稿');
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test('agent execution writes pins to Codex and follows desktop changes after import and reload', async () => {
  const projects = [
    { id: 'a', name: 'summer', runtimeId: 'mac', codexProjectId: 'one', version: 1 },
    { id: 'b', name: 'aict', runtimeId: 'mac', codexProjectId: 'b', version: 0 },
    { id: 'c', name: 'web', runtimeId: 'mac', codexProjectId: 'three', version: 1 },
  ];
  const sessions = Array.from({ length: 6 }, (_, i) => ({
    id: 's' + i, projectId: 'a', title: '历史会话 ' + i,
  }));
  let pins = ['one'];
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.addInitScript(() => localStorage.setItem('summer.agent-execution/fixture/tenant-a/project-pins', '{"mac/one":0}'));
    await page.route(/\/agent-executions(?:\/|$)/, async route => {
      const path = new URL(route.request().url()).pathname;
      if (path.endsWith('/pin')) {
        assert.equal(route.request().method(), 'PUT');
        const { pinned } = route.request().postDataJSON();
        const source = projects.find(p => p.id === path.split('/').at(-2)).codexProjectId;
        pins = pinned ? [source, ...pins] : pins.filter(id => id !== source);
        return route.fulfill({ json: { code: 10000, data: pinned } });
      }
      const data = path.endsWith('/agent-executions')
        ? { available: true, writable: true, projects, sessions, codexImportAvailable: true,
            pinnedProjectIds: pins.map(id => projects.find(p => p.codexProjectId === id).id) }
        : path.endsWith('/concurrency') ? [] : { session: sessions[0], turns: [] };
      await route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    const group = page.getByRole('navigation', { name: '置顶', exact: true });
    const toggle = page.getByRole('button', { name: '置顶', exact: true });
    const regular = page.getByRole('navigation', { name: '项目', exact: true });
    const change = async (name, action) => {
      const more = page.getByRole('button', { name: '更多操作 ' + name, exact: true });
      await more.click();
      const item = page.getByRole('menuitem', { name: action, exact: true });
      await item.click();
      await item.waitFor({ state: 'hidden' });
      const destination = action === '置顶项目' ? group : regular;
      await destination.getByRole('button', { name: '更多操作 ' + name, exact: true }).waitFor();
      await page.waitForFunction(label => document.activeElement?.getAttribute('aria-label') === label, '更多操作 ' + name);
    };
    await group.locator('[aria-current="page"]').waitFor();
    assert.deepEqual(await group.locator('summary').allInnerTexts(), ['summer']);
    assert.deepEqual(await regular.locator('summary').allInnerTexts(), ['aict', 'web']);
    assert.equal(await group.getByRole('button', { name: /历史会话/ }).count(), 5);
    await group.getByRole('button', { name: '展开显示' }).click();
    await toggle.click();
    await group.waitFor({ state: 'hidden' });
    await toggle.click();
    assert.equal(await group.getByRole('button', { name: /历史会话/ }).count(), 6);
    const input = page.getByRole('textbox', { name: '执行指令' });
    await input.fill('保留草稿');
    await toggle.click();
    await change('aict', '置顶项目');
    assert.deepEqual(await group.locator('summary').allInnerTexts(), ['aict', 'summer']);
    await page.getByRole('button', { name: '项目', exact: true }).click();
    await regular.waitFor({ state: 'hidden' });
    await change('summer', '取消置顶');
    assert.deepEqual(pins, ['b']);
    assert.equal(await page.evaluate(() => localStorage.getItem('summer.agent-execution/fixture/tenant-a/project-pins')), '{"mac/one":0}');
    assert.deepEqual(await regular.locator('summary').allInnerTexts(), ['summer', 'web']);
    assert.equal(await input.inputValue(), '保留草稿');
    assert.ok(await regular.locator('[aria-current="page"]').isVisible());
    projects[1] = { ...projects[1], id: 'imported', version: 1 };
    await page.reload();
    await group.locator('summary').waitFor();
    assert.deepEqual(await group.locator('summary').allInnerTexts(), ['aict']);
    pins = ['three', 'b'];
    await page.getByRole('button', { name: '刷新会话' }).click();
    await group.getByText('web', {exact:true}).waitFor();
    await change('web', '取消置顶');
    await page.setViewportSize({ width: 320, height: 740 });
    await page.getByRole('button', { name: '会话', exact: true }).click();
    await change('web', '置顶项目');
    assert.deepEqual(await group.locator('summary').allInnerTexts(), ['web', 'aict']);
    assert.equal(await group.evaluate(el => el.scrollWidth - el.clientWidth), 0);
    await change('web', '取消置顶');
    await change('aict', '取消置顶');
    await toggle.waitFor({ state: 'detached' });
    assert.deepEqual(await regular.locator('summary').allInnerTexts(), ['summer', 'aict', 'web']);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('agent execution shows unread dots in both lists and acknowledges only the revision on screen', async () => {
  const sessions = [
    { id: 'first', title: '已读会话', projectId: 'a' },
    { id: 'done', title: '完成任务', projectId: 'a', readOnly: true, readState: {unread:true,revision:'v1'} },
    { id: 'busy', title: '还在运行', projectId: 'a', desktopRunning: true, readState: {unread:true,revision:'v2'} },
  ];
  const writes = [];
  let revision = 'stale';
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions(?:\/|$)/, async route => {
      const path = new URL(route.request().url()).pathname;
      if (path.endsWith('/read-state')) {
        writes.push([route.request().method(), path.split('/').at(-2), route.request().postDataJSON()]);
        sessions[1].readState = {unread:false,revision:'v3'};
        return route.fulfill({ json: { code:10000, data:true } });
      }
      const session = path.endsWith('/done') ? {...sessions[1], readState:{unread:true,revision}} : sessions[0];
      const data = path.endsWith('/agent-executions')
        ? {available:true, projects:[{id:'a',name:'summer'}], pinnedProjectIds:['a'], sessions}
        : path.endsWith('/concurrency') ? [] : {session,turns:[
          {id:'one',prompt:'检查', text:session.id + revision, status:'SUCCEEDED', seconds:1, approvals:[],steps:[]}
        ]};
      await route.fulfill({json:{code:10000,data}});
    });
  });
  try {
    const dots = page.locator('.execution-unread-dot');
    const group = page.getByRole('navigation', { name:'置顶' });
    await group.getByRole('button', { name:'完成任务 未读' }).waitFor();
    assert.equal(await dots.count(),2);
    assert.equal(await group.locator('.execution-activity-ring').count(),1);
    assert.equal(await dots.first().evaluate(el => el.offsetWidth),8);
    if (process.env.MANAGEMENT_SCREENSHOTS)
      await page.locator('aside#execution-session-list').screenshot({path: output + '/agent-unread.png'});
    await group.getByRole('button', { name:'完成任务 未读' }).click();
    await page.getByText('donestale', {exact:true}).waitFor();
    assert.deepEqual(writes,[]);
    await group.getByRole('button', {name:'已读会话'}).click();
    await page.getByText('firststale', {exact:true}).waitFor();
    revision = 'v1';
    await page.getByRole('navigation', {name:'最近会话'}).getByRole('button', {name:'完成任务 未读'}).click();
    await page.getByText('donev1', {exact:true}).waitFor();
    await dots.first().waitFor({state:'detached'});
    assert.deepEqual(writes, [['PUT','done',{projectId:'a',expectedRevision:'v1'}]]);
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test('agent execution keeps Dot messages, questions, feedback and tools in the actual turn order', async () => {
  const session = { id: 'conversation', title: 'Dot 任务', readOnly: true };
  const steps = [
    ['commentary','正在检查'], ['command','运行命令'], ['command','运行命令'], ['question','下一步？'],
    ['feedback','检查接口'], ['dot','补充任务'], ['dotTask','分派复核'], ['dotReply','已检查接口'], ['command','运行命令'],
    ['notice','进度已更新'], ['commentary','准备收尾'],
  ].map(([kind,label],i) => ({stepId:'s'+i,kind,label,state:'SUCCEEDED'}));
  const {page, errors} = await open('agent-execution','',false,async page => {
    await page.route(/\/agent-executions(?:\/|$)/, route => {
      const url = new URL(route.request().url());
      const expanded = url.searchParams.get('stepsTurnId') === 'with-dot';
      const data = url.pathname.endsWith('/agent-executions') ? {available:true, sessions:[session]}
        : url.pathname.endsWith('/concurrency') ? [] : {session,turns:[{
          id:'with-dot',prompt:'核对台账',promptSource:'dot',hasInlineMessages:true,seconds:1,
          status:'SUCCEEDED',approvals:[],text:'最终结果',stepsDeferred:!expanded,steps:expanded?steps:null,
        }]};
      return route.fulfill({json:{code:10000,data}});
    });
  });
  try {
    const article = page.locator('.execution-log article');
    await article.getByText('来自 Dot',{exact:true}).first().waitFor();
    await article.getByText('检查接口',{exact:false}).first().waitFor();
    assert.equal(await article.locator('.step-feedback').count(),1);
    const toggle = article.locator('summary').filter({hasText:'最近步骤'});
    await toggle.click();
    await article.locator('.step-commentary').first().waitFor();
    const lines = await article.locator('.execution-steps > li').allTextContents();
    assert.deepEqual(lines,['正在检查','已运行 2 条命令','需要确认下一步？','你的反馈检查接口',
      '来自 Dot补充任务','发给子会话分派复核','回复 Dot已检查接口','已运行命令','助手消息进度已更新','准备收尾']);
    await page.setViewportSize({width:375,height:768});
    assert.equal(await article.evaluate(el=>el.scrollWidth<=el.clientWidth+1),true);
    await toggle.click();
    assert.equal(await article.locator('.step-feedback').count(),1);
    assert.deepEqual(errors,[]);
  } finally {await page.close();}
});

test('agent execution expands grouped and single commands on demand in recent steps', async () => {
  const session = {id:'command-test', title:'执行记录', readOnly:true};
  const steps = [
    ['command','运行命令'], ['command','运行命令','FAILED'], ['search','搜索文件'],
    ['command','运行命令'], ['commentary','检查完成'], ['command','运行命令'],
  ].map(([kind,label,state='SUCCEEDED'],i) => ({stepId:'s'+i,kind,label,state}));
  const turn = {id:'turn',prompt:'查看命令',seconds:1,status:'SUCCEEDED',text:'完成',steps,approvals:[]};
  const reads = [];
  const {page,errors} = await open('agent-execution','',false,async page => {
    await page.route(/\/agent-executions(?:\/|$)/, route => {
      const {pathname,searchParams} = new URL(route.request().url());
      const data = pathname.endsWith('/agent-executions') ? {available:true,sessions:[session]}
        : pathname.endsWith('/concurrency') ? [] : {session,turns:[turn]};
      if (searchParams.get('stepsTurnId') === turn.id) {
        const id = searchParams.get('commandStepId');
        reads.push(id || searchParams.get('commandPreviews'));
        data.commands = id ? {[id]: {command:id==='s1'?'cat missing':'pwd',
          output:id==='s1'?'missing: No such file':'/project',exitCode:id==='s1'?1:0}}
          : {s0:{command:'ls -l summer-ui/src/pages/agent-execution/{RecentSteps.tsx,StepOperations.tsx,style.less} summer-ui/scripts/verify-separate-management-browser.mjs'},s1:{command:'cat missing'},s2:{command:'rg test'},s3:{command:'pwd'}};
      }
      return route.fulfill({json:{code:10000,data}});
    });
  });
  try {
    const article = page.locator('.execution-log article');
    await article.getByText('最近步骤',{exact:true}).click();
    const group = article.getByRole('button',{name:'已搜索文件，已运行 3 条命令'});
    await group.waitFor();
    assert.equal(await group.getAttribute('aria-expanded'),'false');
    assert.deepEqual(reads,[]);
    await group.press('Enter');
    const rows = article.locator('.step-operations button');
    await rows.nth(1).filter({hasText:'命令执行失败 cat missing'}).waitFor();
    assert.equal(await rows.count(),4);
    assert.deepEqual(reads,['true']);
    await rows.nth(1).click();
    const panel = article.locator('.step-shell');
    await panel.getByText('失败 · 退出码 1',{exact:true}).waitFor();
    assert.equal(await panel.locator('pre').innerText(),'$ cat missing\nmissing: No such file');
    if (process.env.MANAGEMENT_SCREENSHOTS)
      await article.screenshot({path:output+'command-steps.png'});
    await page.setViewportSize({width:375,height:768});
    await page.locator('body').evaluate(el=>el.setAttribute('arco-theme','dark'));
    if (process.env.MANAGEMENT_SCREENSHOTS)
      await article.screenshot({path:output+'command-steps-narrow.png'});
    assert.ok(await article.evaluate(el=>el.scrollWidth<=el.clientWidth+1));
    await group.click();
    assert.equal(await panel.count(),0);
    await group.click();
    await rows.nth(1).filter({hasText:'cat missing'}).waitFor();
    await group.click();
    await article.getByRole('button',{name:'已运行命令',exact:true}).click();
    await panel.locator('pre').waitFor();
    assert.equal(await panel.locator('pre').innerText(),'$ pwd\n/project');
    assert.deepEqual(reads,['true','s1','s5']);
    assert.deepEqual(errors,[]);
  } finally {await page.close();}
});

test('agent execution recovers feedback omitted from a completed Codex summary on reopening', async () => {
  const session = { id: 'deferred', title: '已完成的任务', readOnly: true };
  const steps = ['question','feedback','dot','dotReply'].map((kind, i) => ({
    stepId:'msg-' + i, kind, label:['如何继续？','请核对','补充说明','收到'][i], state:'SUCCEEDED',
  }));
  let requests = 0;
  const {page, errors} = await open('agent-execution','',false,async page => {
    await page.route(/\/agent-executions(?:\/|$)/, route => {
      const url = new URL(route.request().url());
      const details = url.searchParams.get('stepsTurnId') === 'completed';
      if (details) requests++;
      const data = url.pathname.endsWith('/agent-executions') ? {available:true, sessions:[session]}
        : url.pathname.endsWith('/concurrency') ? [] : {session,turns:[{
          id:'completed', prompt:'开始任务', seconds:1, status:'SUCCEEDED', approvals:[],
          text:'任务已完成', hasInlineMessages:false, stepsDeferred:!details, steps:details ? steps : null,
        }]};
      return route.fulfill({json:{code:10000,data}});
    });
  });
  try {
    const article = page.locator('.execution-log article');
    await article.getByText('任务已完成').first().waitFor();
    await article.locator('.step-feedback').waitFor({timeout:5000});
    assert.deepEqual(await article.locator('.step-message').allTextContents(),
      ['需要确认如何继续？','你的反馈请核对','来自 Dot补充说明','回复 Dot收到']);
    await article.getByText('最近步骤').click();
    await article.locator('details .step-feedback').waitFor();
    await article.getByText('最近步骤').click();
    await article.locator('.step-feedback').waitFor();
    assert.equal(requests, 1);
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test('agent execution cancels queued turn reads on chat switch and ignores late feedback', async () => {
  const sessions = [
    { id: 'old', title: '原会话', readOnly: true },
    { id: 'new', title: '新会话', readOnly: true },
  ];
  const held = [];
  let release, started;
  const gate = new Promise(resolve => { release = resolve; });
  const twoReads = new Promise(resolve => { started = resolve; });
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.setViewportSize({ width: 1440, height: 2300 });
    await page.route(/\/agent-executions(?:\/|$)/, async route => {
      const url = new URL(route.request().url());
      const send = data => route.fulfill({ json: { code: 10000, data } });
      if (url.pathname.endsWith('/agent-executions')) return send({available:true, sessions});
      if (url.pathname.endsWith('/concurrency')) return send([]);
      const old = url.pathname.endsWith('/old');
      const session = sessions[old ? 0 : 1];
      const requested = url.searchParams.get('stepsTurnId');
      const turns = Array.from({length:old ? 5 : 1}, (_, i) => ({
        id: 'turn-' + i, prompt:session.title + '任务' + i, status:'SUCCEEDED', seconds:1,
        text:'完成', approvals:[], stepsDeferred:requested !== 'turn-' + i, hasInlineMessages:false,
        steps: requested === 'turn-' + i
          ? [{stepId:'reply',kind:'feedback',label:session.title + '反馈',state:'SUCCEEDED'}]
          : null,
      }));
      if (old && requested) {
        held.push(requested);
        if (held.length === 2) started();
        await gate;
        return send({ session, turns }).catch(() => {});
      }
      return send({ session, turns });
    });
  });
  let guard;
  try {
    await page.getByText('原会话任务4', {exact:true}).waitFor();
    await Promise.race([twoReads, new Promise((_, reject) => {
      guard = setTimeout(() => reject(Error('Expected two simultaneous turn reads')), 8000);
    })]);
    await openRecentChat(page, '新会话');
    await page.getByText('新会话任务0', {exact:true}).waitFor();
    release();
    await page.locator('.step-feedback').filter({hasText:'新会话反馈'}).waitFor();
    assert.equal(held.length, 2);
    assert.equal(await page.getByText('原会话反馈', {exact:false}).count(), 0);
    assert.deepEqual(errors, []);
  } finally {
    clearTimeout(guard);
    release();
    await page.close();
  }
});

test('agent execution displays desktop attachments above the request without clipping names or adding an empty bubble', async () => {
  const session = { id: 'history', title: '附件会话', readOnly: true };
  const filename = '示例项目应用管理平台介绍PPT(1026).pptx';
  const longName = '附件说明'.repeat(12) + '.xlsx';
  const thumbnail = 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAFgwJ/l4uk4gAAAABJRU5ErkJggg==';
  const turn = { seconds: 1, approvals: [], status: 'SUCCEEDED', text: '', steps: [] };
  const turns = [
    { ...turn, id: 'one', prompt: '整理业务架构\n说明多主体如何通过标识解析协同', attachments: [{ name: filename }] },
    { ...turn, id: 'two', prompt: '', attachments: [{ name: longName }, { name: '流程图.png', thumbnail }] },
    { ...turn, id: 'three', prompt: '继续整理' },
  ];
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions(?:\/|$)/, route => {
      const path = new URL(route.request().url()).pathname;
      const data = path.endsWith('/agent-executions') ? { available: true, sessions: [session] }
        : path.endsWith('/concurrency') ? [] : { session, turns };
      return route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    const articles = page.locator('.execution-log article');
    const files = articles.getByRole('list', { name: '已发送附件' });
    await files.first().waitFor();
    assert.deepEqual(await files.locator('li').allTextContents(), [filename, longName, '流程图.png']);
    assert.equal(await files.getByRole('img', { name: '流程图.png' }).count(), 1);
    assert.equal(await files.locator('a,button').count(), 0);
    assert.equal(await articles.first().locator('.execution-prompt').textContent(), turns[0].prompt);
    assert.equal(await articles.nth(1).locator('.execution-prompt').count(), 0);
    assert.equal(await articles.last().locator('.execution-attachments').count(), 0);
    for (const width of [1280, 320]) {
      await page.setViewportSize({ width, height: 800 });
      await page.waitForFunction(w => !!document.querySelector('.agent-execution > aside') === (w > 768), width);
      const labels = files.locator('span[title]');
      assert.equal(await labels.count(), 3);
      assert.ok(await labels.evaluateAll(nodes => nodes.every(el =>
        el.scrollWidth <= el.clientWidth + 1 && el.scrollHeight <= el.clientHeight + 1)));
      assert.ok(await files.evaluateAll(lists => lists.every(el => el.scrollWidth <= el.clientWidth)));
    }
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test('agent execution embeds only published Codex visualizations in isolated resizable frames', async () => {
  const { createHash } = await import('node:crypto');
  const session = { id: 'record', title: '交互预览', workspace: '/project', readOnly: true, projectId: 'aict' };
  const path = '/home/test/.codex/visualizations/2026/12/31/record/preview.html';
  const tag = '\ue200visualize\ue202' + JSON.stringify({ path, mode: 'wide', title: '示例图表' }) + '\ue201';
  const url = turnRoot + '/projects/aict/sessions/record/turns/one/files/file-' +
    createHash('sha256').update('visualize:' + path).digest('hex');
  const text = ['前文', tag, '后文', '', '~~~', tag, '~~~', '', '\x60' + tag + '\x60',
    '', '[普通 HTML](/project/output.html)'].join('\n');
  const turn = { id: 'one', prompt: '预览图表', seconds: 1, status: 'SUCCEEDED', approvals: [], steps: [], text };
  let loads = 0;
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions(?:\/|$)/, async route => {
      const pathname = new URL(route.request().url()).pathname;
      if (pathname.includes('/files/')) {
        assert.equal(pathname, url);
        if (++loads === 1) return route.fulfill({status:404, body:'missing'});
        return route.fulfill({contentType:'application/octet-stream',body:
          '<button class="btn">展开内容</button><div hidden style="height:300px"></div>' +
          '<script>document.querySelector("button").onclick = () => document.querySelector("div").hidden = false;</script>'});
      }
      const data = pathname.endsWith('/agent-executions') ? {available:true,sessions:[session]}
        : pathname.endsWith('/concurrency') ? [] : {session,turns:[turn]};
      return route.fulfill({ json: {code:10000,data} });
    });
  });
  try {
    const preview = page.locator('.execution-visualization');
    await preview.getByRole('button', {name:/重\s*试/}).click();
    const frame = preview.locator('iframe[title="示例图表"]');
    const content = frame.contentFrame();
    const button = content.getByRole('button', {name:'展开内容'});
    await button.waitFor();
    assert.equal(await frame.getAttribute('sandbox'), 'allow-scripts');
    assert.equal(await button.evaluate(() => {
      try { return !!parent.document; } catch { return false; }
    }), false);
    await button.click();
    await page.waitForFunction(() => document.querySelector('.execution-visualization iframe').clientHeight >= 300);
    await page.evaluate(() => document.body.setAttribute('arco-theme','dark'));
    await content.locator('html[data-theme="dark"]').waitFor();
    assert.equal(await page.locator('.execution-answer code').count(), 2);
    assert.equal(await page.locator('.execution-answer a[download]').count(), 1);
    const answer = await page.locator('.execution-answer').innerText();
    assert.ok(answer.includes('前文') && answer.includes('后文'));
    await page.setViewportSize({width:375,height:780});
    assert.ok((await frame.boundingBox()).width <= 375);
    assert.equal(loads, 2);
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test('agent execution opens input images and downloads desktop documents and output citations by turn', async () => {
  const { createHash } = await import('node:crypto');
  const { readFileSync } = await import('node:fs');
  const session = { id: 'record', title: '桌面附件', workspace: '/project', readOnly: true, projectId: 'aict' };
  const image = 'input-' + 'a'.repeat(64);
  const input = 'input-' + 'b'.repeat(64);
  const name = 'P14 中文 (V2) #1 100%.pptx';
  const path = '/project/output/' + name;
  const output = 'file-' + createHash('sha256').update(path).digest('hex');
  const text = [
    '已完成。', '',
    ':codex-file-citation{path="' + path + '" purpose="output"}',
    ':codex-file-citation{path="/project/source.pptx" purpose="source"}',
    ':codex-file-citation{path="/other/外部.pptx" purpose="output"}',
    '', '```', ':codex-file-citation{path="/project/example.pptx" purpose="output"}', '```'
  ].join('\n');
  const turn = { id: 'one', prompt: '改成单页', seconds: 1, status: 'SUCCEEDED', approvals: [], steps: [],
    attachments: [{ name: '截图.png', fileId: image, image: true }, { name: '原始 介绍.pptx', fileId: input }], text };
  const base = '/projects/aict/sessions/record/turns/one/files/';
  turnDownloads.set(base + input, { name: '原始 介绍.pptx', body: 'source' });
  turnDownloads.set(base + output, { name, body: 'result' });
  const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAFgwJ/l4uk4gAAAABJRU5ErkJggg==','base64');
  let release;
  const delayed = new Promise(resolve => { release = resolve; });
  const calls = [];
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions(?:\/|$)/, route => {
      const path = new URL(route.request().url()).pathname;
      if (path.includes('/files/')) {
        calls.push(path);
        return delayed.then(() => route.fulfill({contentType: 'application/octet-stream', body: png}));
      }
      const data = path.endsWith('/agent-executions') ? {available: true, sessions: [session]}
        : path.endsWith('/concurrency') ? [] : { session, turns: [turn] };
      return route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    const buttons = name => page.getByRole('button', { name, exact: true });
    const answer = page.locator('.execution-answer');
    await buttons('打开 截图.png').waitFor();
    assert.equal(await answer.locator('a[download]').count(), 1);
    assert.ok(!(await answer.innerText()).includes('/project/output/'));
    const slot = buttons('打开 截图.png').locator('.execution-image-slot');
    await slot.locator('.execution-image-placeholder').waitFor();
    const reserved = await slot.boundingBox();
    await page.getByText('改成单页', {exact:true}).waitFor();
    release();
    await slot.locator('img').waitFor();
    assert.ok(await slot.locator('img').evaluate(img => img.complete && img.naturalWidth > 0));
    assert.equal((await slot.boundingBox()).height, reserved.height);
    assert.equal(await slot.locator('.execution-image-placeholder').count(), 0);
    assert.deepEqual(calls, [turnRoot + base + image]);
    await buttons('打开 截图.png').click();
    await page.locator('.arco-image-preview img').first().waitFor();
    await page.keyboard.press('Escape');
    await page.locator('.arco-image-preview').waitFor({state: 'hidden'});
    await page.setViewportSize({width: 320, height: 800});
    for (const [label, id, filename, body] of [
      ['打开 原始 介绍.pptx', input, '原始 介绍.pptx', 'source'],
      ['下载 原始 介绍.pptx', input, '原始 介绍.pptx', 'source'],
      ['下载 ' + name, output, name, 'result'],
    ]) {
      const download = await downloadTurn(page, page.getByRole('link', {name: label, exact: true}), base + id);
      assert.equal(download.suggestedFilename(), filename);
      assert.equal(readFileSync(await download.path()).toString(), body);
      if (id === input) await page.getByText('请在 Mac 上确认本次下载').first().waitFor();
    }
    assert.deepEqual(calls, [turnRoot + base + image]);
    assert.ok(await page.locator('.sent-attachments, .execution-answer').evaluateAll(nodes =>
      nodes.every(el => el.scrollWidth <= el.clientWidth + 1)));
    assert.deepEqual(errors, []);
  } finally { release(); await page.close(); }
});

test('agent execution downloads only completed turn images, including deferred project history', async () => {
  const session = { id: 'history', title: '图片会话', readOnly: true, projectId: 'art' };
  const { createHash } = await import('node:crypto');
  const step = { kind: 'image', label: '生成图片', state: 'SUCCEEDED', stepId: 'exec-1' };
  const turn = { id: 'one', prompt: '画图', seconds: 1, approvals: [], status: 'SUCCEEDED',
    text: '[下载高清原图](</Users/demo/中文 图片.png>) · [文档](/tmp/secret.txt) · [参考](https://example.com/)' };
  const base = '/projects/art/sessions/history/turns/';
  const shot = 'shot-' + createHash('sha256').update('/tmp/output.png').digest('hex');
  const previews = [];
  const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAFgwJ/l4uk4gAAAABJRU5ErkJggg==', 'base64');
  turnDownloads.set(base + 'one/images/exec-1', { image: true, body: png, error: 404 });
  turnDownloads.set(base + 'two/images/exec-2', { image: true, body: png });
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions(?:\/|$)/, route => {
      const url = new URL(route.request().url());
      if (url.pathname.includes('/images/')) {
        previews.push(url.pathname + url.search);
        return route.fulfill({contentType:'image/png', body:png});
      }
      const expanded = url.searchParams.get('stepsTurnId') === 'one';
      const data = url.pathname.endsWith('/agent-executions') ? { available: true, sessions: [session] }
        : url.pathname.endsWith('/concurrency') ? [] : { session, turns: [
          { ...turn, stepsDeferred: !expanded, steps: expanded ? [step] : null },
          { ...turn, id: 'two', text: '', steps: [step, { ...step, stepId: 'exec-2' }, { ...step, stepId: 'bad', state: 'FAILED' }] },
          { ...turn, id: 'three', text: '![其他文件](/tmp/output.png)', steps: [] },
          { ...turn, id: 'four', text: '[下载插图](sandbox:/mnt/data/art.png)', steps: [step] },
          { ...turn, id: 'five', text: '`[示例](/tmp/example.png)`', steps: [step] },
        ] };
      return route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    const answers = page.locator('.execution-answer');
    await answers.first().scrollIntoViewIfNeeded();
    const original = answers.first().getByRole('link', { name: '下载高清原图' });
    await original.waitFor();
    assert.equal(await answers.locator('a:not([download])').count(), 1);
    assert.equal(await answers.locator('a:not([download])').getAttribute('href'), 'https://example.com/');
    assert.equal(await answers.nth(1).getByRole('link', { name: /^下载原图/ }).count(), 2);
    await answers.nth(2).scrollIntoViewIfNeeded();
    await answers.nth(2).locator('.execution-thumbnail img').waitFor();
    assert.deepEqual(previews, [turnRoot + base + 'three/images/' + shot]);
    assert.equal(await answers.nth(3).getByRole('link', { name: '下载插图' }).count(), 1);
    assert.equal(await answers.nth(4).getByRole('link', { name: '下载原图' }).count(), 1);
    const failed = await downloadTurn(page, original, base + 'one/images/exec-1');
    assert.ok(await failed.failure());
    const file = await downloadTurn(page, original, base + 'one/images/exec-1');
    assert.equal(file.suggestedFilename(), '中文 图片.png');
    assert.deepEqual((await import('node:fs')).readFileSync(await file.path()), png);
    await page.setViewportSize({ width: 320, height: 740 });
    const second = await downloadTurn(page, answers.getByRole('link', { name: '下载原图 2' }), base + 'two/images/exec-2');
    assert.equal(second.suggestedFilename(), '生成图片-exec-2.png');
    assert.equal(await second.failure(), null);
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test('agent execution previews and downloads workspace screenshots by turn without sending paths', async () => {
  const { createHash } = await import('node:crypto');
  const { readFileSync } = await import('node:fs');
  const session = { id: 'web', title: '本地截图', workspace: '/project' };
  const turn = { id: 'one', prompt: '查看界面', seconds: 1, status: 'SUCCEEDED', approvals: [], steps: [],
    text: '[下载桌面效果](build/desktop.png)\n\n| 移动端 | 第二张 |\n| --- | --- |\n' +
      '| ![移动端](</project/中文 图片.png>) | ![第二张](/Users/demo/Project/codex-workspace/second.png) |\n\n- [下载原图](</project/中文 图片.png>)\n\n' +
      '[越界](../secret.png) ![其他](/tmp/../private.png) [外链](https://example.org/photo.png) ' +
      '\x60[示例](inline.png)\x60\n\n~~~md\n[代码](code.png)\n~~~' };
  const imageId = (link) => 'shot-' + createHash('sha256').update(link).digest('hex');
  const desktop = imageId('build/desktop.png');
  const mobile = imageId('/project/中文 图片.png');
  const secondId = imageId('/Users/demo/Project/codex-workspace/second.png');
  let release;
  const delayed = new Promise(resolve => { release = resolve; });
  const calls = [];
  const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=', 'base64');
  const base = '/web/turns/one/images/';
  for (const id of [mobile, secondId])
    turnDownloads.set(base + id, { image: true, body: png });
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions(?:\/|$)/, route => {
      const url = new URL(route.request().url());
      if (url.pathname.includes('/images/')) {
        calls.push(url.pathname + url.search);
        if (url.pathname.endsWith(mobile) && calls.filter(x => x.endsWith(mobile)).length === 1)
          return route.fulfill({ status: 404, json: { code: 30000, data: { error: { message: '原图暂不可用' } } } });
        if (url.pathname.endsWith(secondId))
          return delayed.then(() => route.fulfill({contentType: 'image/png', body: png}));
        return route.fulfill({ contentType: 'image/png', body: png });
      }
      const data = url.pathname.endsWith('/agent-executions') ? { available: true, sessions: [session] }
        : url.pathname.endsWith('/concurrency') ? [] : { session, turns: [
          turn, { ...turn, id: 'failed', status: 'FAILED', text: '![不可见](error.png)' },
        ] };
      return route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    const answer = page.locator('.execution-answer').first();
    await answer.getByText('原图暂不可用').waitFor();
    await answer.getByRole('button', { name: '重试' }).click();
    await answer.getByRole('button', { name: '预览 中文 图片.png' }).locator('img').waitFor();
    const cell = answer.locator('td').nth(1);
    const thumbnail = cell.getByRole('button', { name: '预览 second.png' });
    await thumbnail.locator('.execution-image-placeholder').waitFor();
    const reserved = await thumbnail.boundingBox();
    assert.equal(await answer.locator('img').count(), 1);
    assert.equal(await answer.locator('.execution-output').count(), 3);
    assert.equal(await answer.locator('li').count(), 0);
    assert.deepEqual(calls.slice().sort(), [mobile, mobile, secondId].map(id => turnRoot + base + id).sort());
    release();
    await thumbnail.locator('img').waitFor();
    assert.equal((await thumbnail.boundingBox()).height, reserved.height);
    assert.equal(await answer.locator('.execution-thumbnail img').count(), 2);
    assert.equal(await page.locator('.arco-image-preview').count(), 0);
    const preview = async button => {
      await button.click();
      const image = page.locator('.arco-image-preview img').first();
      await image.waitFor();
      const src = await image.getAttribute('src');
      await page.keyboard.press('Escape');
      await page.locator('.arco-image-preview').waitFor({ state: 'hidden' });
      return src;
    };
    await preview(answer.getByRole('button', { name: '查看 desktop.png' }));
    assert.equal(await answer.locator('img').count(), 2);
    const src = await preview(cell.getByRole('button', { name: '查看 second.png' }));
    assert.equal(await thumbnail.locator('img').getAttribute('src'), src);
    assert.equal(await preview(thumbnail), src);
    await page.setViewportSize({ width: 390, height: 844 });
    const download = await downloadTurn(page, answer.getByRole('link', { name: '下载 中文 图片.png' }), base + mobile);
    assert.equal(download.suggestedFilename(), '中文 图片.png');
    assert.deepEqual(readFileSync(await download.path()), png);
    const second = await downloadTurn(page, answer.getByRole('link', { name: '下载 second.png' }), base + secondId);
    assert.equal(second.suggestedFilename(), 'second.png');
    assert.deepEqual(readFileSync(await second.path()), png);
    assert.equal(await page.locator('.arco-image-preview:visible').count(), 0);
    assert.equal(await answer.locator('img').count(), 2);
    assert.equal(await answer.getByRole('link', { name: '外链' }).getAttribute('href'), 'https://example.org/photo.png');
    assert.ok(await answer.evaluate(el => el.scrollWidth <= el.clientWidth + 1));
    for (const width of [390, 320]) {
      await page.setViewportSize({width, height:844});
      assert.ok(await answer.locator('table').evaluate(el => el.scrollWidth <= el.clientWidth + 1));
    }
    assert.deepEqual(calls.sort(), [mobile, mobile, desktop, secondId].map(id => turnRoot + base + id).sort());
    assert.deepEqual(errors, []);
  } finally { release(); await page.close(); }
});

test('agent execution retries broken inline images and stops queued previews when leaving the chat', async () => {
  const session = { id: 'gallery', title: '图集', workspace: '/project' };
  const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=', 'base64');
  const cached = 'data:image/png;base64,' + png.toString('base64');
  const attachments = Array.from({length: 6}, (_, i) =>
    ({ name: '图' + i + '.png', image: true, fileId: 'upload-' + i, thumbnail: i === 5 ? cached : null }));
  const turn = { id: 'one', prompt: '查看图片', text: '其他内容先显示', attachments,
    seconds: 1, approvals: [], status: 'SUCCEEDED', steps: [] };
  const calls = [];
  let release;
  const delayed = new Promise(resolve => { release = resolve; });
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions(?:\/|$)/, route => {
      const path = new URL(route.request().url()).pathname;
      if (path.includes('/files/')) {
        const id = path.split('/').pop();
        calls.push(id);
        // IntersectionObserver may schedule visible attachments in any order.
        if (id === calls[0]) {
          const body = calls.filter(x => x === id).length === 1 ? png.subarray(0, 12) : png;
          return route.fulfill({contentType: 'application/octet-stream', body});
        }
        return delayed.then(() => route.fulfill({contentType:'application/octet-stream', body:png}));
      }
      const data = path.endsWith('/agent-executions') ? {available:true, sessions:[session]}
        : path.endsWith('/concurrency') ? [] : {session, turns:[turn]};
      return route.fulfill({json:{code:10000, data}});
    });
  });
  try {
    await page.getByText('其他内容先显示').waitFor();
    const files = page.locator('.sent-attachments');
    await files.getByText('图片解码失败').waitFor();
    await files.getByRole('img', { name:'图5.png' }).waitFor();
    assert.equal(await files.locator('.execution-preview-progress').count(), 3);
    assert.equal(await files.locator('.execution-image-placeholder').count(), 5);
    await files.getByRole('button', {name:'重试'}).click();
    const retriedName = attachments.find(a => a.fileId === calls[0]).name;
    await files.getByRole('img', {name:retriedName}).waitFor();
    assert.equal(await files.locator('.execution-image-placeholder').count(), 4);
    assert.equal(calls.filter(id => id === calls[0]).length, 2);
    assert.ok(!calls.includes('upload-5'));
    assert.equal(new Set(calls).size, 4);
    const before = [...calls];
    await page.getByRole('button', {name:'新建会话', exact:true}).click();
    await files.waitFor({state:'hidden'});
    release();
    await page.getByText('输入第一条指令，开始新的执行会话').waitFor();
    assert.deepEqual(calls, before);
    assert.deepEqual(errors, []);
  } finally { release(); await page.close(); }
});

test('agent execution downloads linked documents by turn and can cancel or retry a transfer', async () => {
  const { createHash } = await import('node:crypto');
  const { readFileSync } = await import('node:fs');
  const session = { id: 'chat', title: '会话文件', workspace: '/project', readOnly: true, projectId: 'demo' };
  const files = ['两页 讲稿(2).zip', '提示词.txt', '结构图.svg', '可编辑.drawio', '说明.PDF', '配套.docx',
    '表格.xlsx', '课件.pptx', '介绍.md', '页面.html', '演示.PPT'];
  const id = name => 'file-' + createHash('sha256').update('/project/' + name).digest('hex');
  const pathFor = name => '/projects/demo/sessions/chat/turns/turn/files/' + id(name);
  for (const name of files)
    turnDownloads.set(pathFor(name), { name, body: '原始字节', large: name === '课件.pptx', error: name === files[0] ? 413 : 0 });
  const turns = [{ id: 'turn', prompt: '生成文件', seconds: 1, status: 'SUCCEEDED', approvals: [], steps: [],
    text: files.map((name, i) => '- [' + (i === 1 ? '架构插图生成提示词（ImageGen）' : '下载 ' + name) +
      '](</project/' + name + '>)').join('\n') +
      '\n\n[其他](/tmp/private.txt) [用户配置](.config/data.zip) [目录穿越](../x.pdf) [不支持](run.sh) ' +
      '[外链](https://example.org/report.pdf) \x60[示例](sample.doc)\x60' }];
  const calls = [];
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions(?:\/|$)/, async route => {
      const path = new URL(route.request().url()).pathname;
      if (path.includes('/files/')) {
        calls.push(path);
        return route.abort();
      }
      const data = path.endsWith('/agent-executions') ? { available: true, sessions: [session] }
        : path.endsWith('/concurrency') ? [] : { session, turns };
      return route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    const answer = page.locator('.execution-answer');
    const link = name => answer.getByRole('link', { name: '下载 ' + name, exact: true });
    const download = name => downloadTurn(page, link(name), pathFor(name));
    await link(files[0]).waitFor();
    assert.equal(await answer.locator('.execution-output').count(), files.length);
    assert.equal(await answer.locator('img').count(), 0);
    assert.equal(await answer.locator('a:not([download])').count(), 1);
    assert.equal(await answer.locator('a[download]').count(), files.length);
    assert.deepEqual(calls, []);
    const chat = page.url();
    const failed = await download(files[0]);
    assert.ok(await failed.failure());
    const partial = await download('课件.pptx');
    await partial.cancel();
    assert.ok(await partial.failure());
    await page.setViewportSize({width: 320, height: 844});
    for (const name of files) {
      const received = await download(name);
      assert.equal(received.suggestedFilename(), name);
      if (name === '课件.pptx') {
        const { statSync } = await import('node:fs');
        assert.equal(statSync(await received.path()).size, 100 * 1024 * 1024);
      } else assert.deepEqual(readFileSync(await received.path()), Buffer.from('原始字节'));
    }
    assert.deepEqual(calls, []);
    assert.equal(page.url(), chat);
    assert.ok(await answer.evaluate(el => el.scrollWidth <= el.clientWidth + 1));
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test('agent execution previews Mermaid blocks independently and preserves source on errors', async () => {
  const session = { id: 'charts', title: '流程说明' };
  const source = 'flowchart LR\n  A[提交] --> B{审核}\n  B -->|通过| C[完成]';
  const text = [
    '```mermaid', source, '```', '', '```Mermaid', 'sequenceDiagram', '  浏览器->>服务端: 获取数据', '```',
    '', '```mermaid', 'flowchart TD', '  A[未完成', '```', '', '```js', 'const ordinary = true;', '```',
    '', '行内 `mermaid` 代码', '', '<div data-untrusted>HTML</div>',
  ].join('\n');
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions(?:\/|$)/, route => {
      const path = new URL(route.request().url()).pathname;
      const data = path.endsWith('/agent-executions') ? { available: true, sessions: [session] }
        : path.endsWith('/concurrency') ? [] : { session, turns: [
          { id: 'response', status: 'SUCCEEDED', prompt: '说明流程', text, seconds: 1, approvals: [] },
        ] };
      return route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    const answer = page.locator('.execution-answer');
    await answer.locator('pre code.language-js').waitFor();
    const charts = answer.locator('figure');
    const first = charts.first();
    await first.getByRole('img').waitFor({ timeout: 20000 });
    await charts.nth(1).getByRole('img').waitFor();
    await charts.nth(2).getByText('A[未完成', { exact: false }).waitFor();
    assert.equal(await answer.locator('img').count(), 2);
    assert.equal(await page.locator('.execution-diagram-renderer').count(), 0);
    const svg = await first.getByRole('img').evaluate(image => decodeURIComponent(image.src));
    assert.match(svg, /提交/);
    assert.match(svg, /审核/);
    assert.match(svg, /完成/);
    assert.equal(await answer.locator('[data-untrusted]').count(), 0);
    assert.equal(await answer.locator('p code').textContent(), 'mermaid');
    assert.equal(await first.locator('pre').isVisible(), false);
    if (process.env.MANAGEMENT_SCREENSHOTS)
      await first.screenshot({ path: output + 'agent-diagrams-desktop.png' });
    const toggle = first.getByRole('button', { name: '查看源码' });
    await toggle.press('Enter');
    assert.equal((await first.locator('pre code').textContent()).trimEnd(), source);
    assert.equal(await charts.nth(1).getByRole('img').isVisible(), true);
    await first.getByRole('button', { name: '查看图表' }).press('Space');
    await page.getByRole('button', { name: '最大化', exact: true }).click();
    await page.setViewportSize({ width: 320, height: 740 });
    await page.getByRole('button', { name: '会话', exact: true }).waitFor();
    await first.getByRole('img').evaluate(image => image.decode());
    assert.ok(await first.getByRole('img').evaluate(image => image.width <= image.parentElement.clientWidth));
    await first.evaluate(el => el.scrollIntoView({ block: 'center' }));
    if (process.env.MANAGEMENT_SCREENSHOTS)
      await first.screenshot({ path: output + 'agent-diagram.png' });
    assert.equal(await page.locator('.execution-main').evaluate(el => el.scrollWidth <= el.clientWidth + 1), true);
    await first.getByRole('img').click();
    const preview = page.locator('.arco-image-preview-img');
    await preview.waitFor();
    await preview.evaluate(image => image.decode());
    await page.keyboard.press('Escape');
    await preview.waitFor({ state: 'hidden' });
    await page.getByRole('button', { name: '还原', exact: true }).waitFor();
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('agent execution sends instructions, shows progress, stops and reopens a conversation', async () => {
  let detail;
  let stopCount = 0;
  const models = { defaultModel: 'model-a', defaultEffort: 'ultra', options: [
    { model: 'model-a', displayName: '模型 A', efforts: ['low', 'medium', 'high', 'xhigh', 'max', 'ultra', 'persistent', 'future.V2'], defaultEffort: 'low' },
    { model: 'model-b', displayName: '模型 B', supportsFast: true, efforts: ['low', 'high'], defaultEffort: 'low' },
  ] };
  const runtimes = [
    { id: 'de65d49b-4364-4c55-896d-93dccb013639', name: '本机一', workspace: '/project/first' },
    { id: 'c56b3400-76c9-4ae9-b5e2-afcab6d88cb1', name: '本机二', workspace: '/project/second' },
  ];
  let availableRuntimes = runtimes;
  let limit = 4;
  let permissionPolicies = ['ASK', 'AUTO_REVIEW', 'FULL_ACCESS'];
  let submission;
  const { page, errors } = await open('agent-execution', '', false, async (page) => {
    await page.route(/\/agent-executions(?:\/|$)/, async (route) => {
      const path = new URL(route.request().url()).pathname;
      let data;
      if (path.endsWith('/agent-executions')) {
        data = { available: true, writable: true, suggestedPromptsAvailable: true, models, runtimes: availableRuntimes, permissionPolicies, workspace: '', sessions: detail ? [detail.session] : [] };
      } else if (path.endsWith('/concurrency')) {
        data = runtimes.map((item, i) => ({ runtimeId: item.id, maxConcurrency: i ? limit : 1,
          currentConcurrency: i && detail?.turns[0].status === 'RUNNING' ? 1 : 0 }));
      } else if (path.endsWith(':stop')) {
        stopCount++;
        detail.turns[0].status = 'INTERRUPTED';
        detail.session.serverRunning = false;
        detail.turns[0].seconds = 468;
        detail.contextUsage = { usedTokens: 105000, windowTokens: 258400 };
        data = 'ACCEPTED';
      } else if (route.request().method() === 'POST') {
        const id = path.split('/').pop();
        submission = route.request().postDataJSON();
        const { prompt, model, effort } = submission;
        detail = {
          contextUsage: { usedTokens: 209000, windowTokens: 258400 },
          session: { id, title: prompt, updatedAt: new Date().toISOString(), workspace: runtimes[1].workspace, runtimeId: submission.runtimeId, serverRunning: true },
          turns: [{ id, prompt, model, effort, status: 'RUNNING', text: [
            '已读取项目目录', '', '- **编辑配置**：选择目录', '- **维护模式**：暂停接收新任务',
            '', '| 项目 | 状态 |', '| --- | --- |', '| 目录 | 已核对 |', '',
            '<span data-reply-raw-html>原始 HTML</span>',
          ].join('\n'), seconds: 2, step: '读取目录', approvals: [] }],
        };
        data = detail;
      } else data = detail;
      await route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    const input = page.getByRole('textbox', { name: '执行指令' });
    const picker = page.getByRole('button', { name: /^模型与推理强度/ });
    const header = page.locator('.execution-main header');
    const toolbar = page.locator('.execution-toolbar');
    const runtimePicker = runtimePickerFor(page);
    const activity = page.getByRole('complementary', { name: '会话', exact: true });
    const checkToolbar = async (permissionLabel = '工作区可写') => {
      const narrow = page.viewportSize().width <= 768;
      assert.equal(await toolbar.getByRole('heading').count(), 0);
      const sessions = toolbar.getByRole('button', { name: '会话', exact: true });
      if (narrow) {
        const running = toolbar.locator('#execution-menu-activity');
        assert.ok(await running.isVisible());
        assert.match(await running.innerText(), /^运行中 \d+/);
      }
      const settingsButton = toolbar.getByRole('button', { name: '智能体设置', exact: true });
      const controls = [
        ...(narrow ? [sessions] : []),
        runtimePicker.trigger,
        toolbar.locator('.execution-permission').filter({ hasText: permissionLabel }),
        toolbar.getByRole('button', { name: /^运行时限额/ }),
        settingsButton,
      ];
      const boxes = await Promise.all(controls.map(el => el.boundingBox()));
      const row = await toolbar.boundingBox();
      assert.ok(row.height < 56 && Math.abs(row.x + row.width - boxes.at(-1).x - boxes.at(-1).width) <= 14);
      const [permission, limits, settings] = boxes.slice(-3);
      assert.ok(limits.x - permission.x - permission.width <= 12);
      assert.ok(settings.x - limits.x - limits.width <= 12);
      assert.equal(await settingsButton.innerText(), '');
      const icon = await settingsButton.locator('svg').boundingBox();
      assert.ok(icon.width >= 18 && Math.abs(icon.x + icon.width / 2 - settings.x - settings.width / 2) < 1);
      if (process.env.MANAGEMENT_SCREENSHOTS && permissionLabel === '完全访问') {
        await toolbar.screenshot({ path: output + 'toolbar-full-access-' + page.viewportSize().width + '.png' });
      }
      if (narrow) {
        assert.ok(boxes[0].x - row.x <= 8);
        for (const i of [0, 1, 3, 4]) assert.ok(boxes[i].width >= 44 && boxes[i].height >= 44);
      }
      for (const [i, box] of boxes.entries()) {
        assert.ok(box && box.width > 0 && box.x + box.width <= page.viewportSize().width);
        if (i) assert.ok(box.x >= boxes[i - 1].x + boxes[i - 1].width - 1);
        assert.ok(Math.abs(box.y + box.height / 2 - boxes[0].y - boxes[0].height / 2) < 2);
      }
    };
    const directory = page.locator('footer').getByRole('img', { name: '默认目录' });
    const policyPicker = page.getByRole('button', { name: /^权限策略，/ });
    await picker.waitFor();
    await runtimePicker.check(runtimes[0].name);
    await checkToolbar();
    assert.equal(await header.getByRole('combobox').count(), 0);
    assert.equal(await header.getByText(/当前并发|最大并发/).count(), 0);
    const panel = page.getByRole('region', { name: '智能体', exact: true });
    const maximize = header.getByRole('button', { name: '最大化', exact: true });
    const restore = header.getByRole('button', { name: '还原', exact: true });
    const original = await panel.boundingBox();
    const toggle = page.getByRole('button', { name: '会话', exact: true });
    const checkSidebar = async () => {
      // Measure both grid cells in one frame while the desktop layout settles.
      const [sidebar, pane] = await panel.evaluate(el =>
        ['aside#execution-session-list', '.execution-main'].map(selector =>
          el.querySelector(selector).getBoundingClientRect().toJSON()
        )
      );
      assert.ok(sidebar.width > 0 && sidebar.x + sidebar.width <= pane.x + 1);
      assert.equal(sidebar.y, pane.y);
      assert.equal(await toggle.count(), 0);
    };
    await checkSidebar();
    await input.fill('最大化时保留草稿');
    await maximize.click();
    await restore.waitFor();
    assert.equal(await page.evaluate(() => document.fullscreenElement === null), true);
    assert.deepEqual(await panel.boundingBox(), { x: 0, y: 0, ...page.viewportSize() });
    await checkSidebar();
    await directory.hover();
    await panel.locator('.arco-tooltip-content').getByText(runtimes[0].workspace, { exact: true }).waitFor();
    await restore.click();
    await maximize.waitFor();
    assert.deepEqual(await panel.boundingBox(), original);
    await maximize.click();
    await toolbar.getByText('工作区可写', { exact: true }).click();
    await page.keyboard.press('Escape');
    await maximize.waitFor();
    assert.deepEqual(await panel.boundingBox(), original);
    assert.equal(await input.inputValue(), '最大化时保留草稿');
    await input.fill('');
    await input.hover();
    await panel.locator('.arco-tooltip-content').getByText(runtimes[0].workspace, { exact: true }).waitFor({ state: 'hidden' });
    assert.equal(await page.getByText(runtimes[0].workspace, { exact: true }).isVisible(), false);
    await directory.hover();
    await page.getByText(runtimes[0].workspace, { exact: true }).waitFor();
    await activity.getByText('运行中 0/1', { exact: true }).waitFor();
    await runtimePicker.choose(runtimes[1].name);
    await activity.getByText('运行中 0/4', { exact: true }).waitFor();
    limit = 6;
    await activity.getByText('运行中 0/6', { exact: true }).waitFor();
    await policyPicker.click();
    await page.getByRole('menuitemradio', { name: /帮我批准/ }).click();
    await page.reload();
    await picker.waitFor();
    await runtimePicker.check(runtimes[1].name);
    assert.match(await policyPicker.getAttribute('aria-label'), /帮我批准/);
    await directory.focus();
    await page.getByText(runtimes[1].workspace, { exact: true }).waitFor();
    await picker.focus();
    assert.match(await picker.getAttribute('aria-label'), /模型 A，ultra/);
    await picker.click();
    const slider = page.getByRole('slider', { name: '推理强度' });
    const fastMode = page.getByRole('button', { name: '加速', exact: true });
    assert.equal(await fastMode.isDisabled(), true);
    assert.equal(await slider.getAttribute('max'), '7');
    const levels = page.getByRole('group', { name: '推理档位' });
    const efforts = models.options[0].efforts;
    assert.deepEqual(await levels.getByRole('button').allTextContents(), efforts);
    await slider.press('Home');
    for (const label of efforts.slice(0, -1)) {
      assert.equal(await slider.getAttribute('aria-valuetext'), label);
      await slider.press('ArrowRight');
    }
    assert.equal(await slider.getAttribute('aria-valuetext'), 'future.V2');
    await page.getByRole('button', { name: '选择模型，模型 A' }).click();
    const modelA = page.getByRole('menuitemradio', { name: '模型 A' });
    assert.equal(await modelA.getAttribute('aria-checked'), 'true');
    await modelA.press('ArrowDown');
    await page.keyboard.press('Enter');
    assert.equal(await slider.getAttribute('aria-valuetext'), 'low');
    assert.equal(await fastMode.getAttribute('aria-pressed'), 'false');
    const popupBolt = fastMode.locator('svg');
    const triggerBolt = picker.locator('.picker-trigger-bolt');
    assert.equal(await popupBolt.getAttribute('fill'), 'none');
    assert.equal(await triggerBolt.count(), 0);
    await fastMode.press('Space');
    assert.equal(await fastMode.getAttribute('aria-pressed'), 'true');
    assert.equal(await popupBolt.getAttribute('fill'), 'currentColor');
    assert.equal(await triggerBolt.getAttribute('fill'), 'currentColor');
    assert.equal(await slider.getAttribute('max'), '1');
    await slider.press('ArrowRight');
    assert.equal(await slider.getAttribute('aria-valuetext'), 'high');
    await slider.press('Escape');
    assert.equal(await picker.getAttribute('aria-expanded'), 'false');
    await input.fill('查看项目结构');
    assert.equal(await page.getByRole('button', { name: '发送' }).isEnabled(), true);
    await input.press('Enter');
    await page.getByText('已读取项目目录').waitFor();
    await page.getByText('执行中 · 2 秒').waitFor();
    const answer = page.locator('.execution-answer');
    assert.deepEqual(await answer.locator('li strong').allTextContents(), ['编辑配置', '维护模式']);
    assert.equal(await answer.getByRole('table').count(), 1);
    assert.equal(await answer.locator('[data-reply-raw-html]').count(), 0);
    const contextUsage = page.getByRole('button', { name: /^上下文窗口，/ });
    await contextUsage.hover();
    await page.getByText('81% 已用（剩余 19%）', { exact: true }).waitFor();
    await page.getByText('已用 209k 标记，共 258k', { exact: true }).waitFor();
    await activity.getByText('运行中 1/6', { exact: true }).waitFor();
    await page.setViewportSize({ width: 390, height: 844 });
    await toolbar.getByText('运行中 1/6', { exact: true }).waitFor();
    assert.equal(await activity.count(), 0);
    await toggle.click();
    const drawer = page.getByRole('dialog', { name: '会话', exact: true }).locator('.execution-active-count');
    await drawer.filter({ hasText: '运行中 1/6' }).waitFor();
    await page.getByRole('button', { name: '刷新会话' }).press('Escape');
    await drawer.waitFor({ state: 'hidden' });
    await toggle.click();
    await drawer.waitFor();
    await page.setViewportSize({ width: 1280, height: 900 });
    await activity.waitFor();
    await checkSidebar();
    assert.equal(await drawer.count(), 0);
    await page.getByRole('button', { name: '停止执行' }).click();
    await page.getByText('已停止 · 7 分钟 48 秒').waitFor();
    await activity.getByText('运行中 0/6', { exact: true }).waitFor();
    assert.equal(stopCount, 1);
    await contextUsage.focus();
    await page.getByText('41% 已用（剩余 59%）', { exact: true }).waitFor();
    assert.deepEqual(submission, { runtimeId: runtimes[1].id, permissionPolicy: 'AUTO_REVIEW', prompt: '查看项目结构', model: 'model-b', effort: 'high', serviceTier: 'priority' });
    if (process.env.MANAGEMENT_SCREENSHOTS) {
      await page.locator('.agent-execution').screenshot({ path: output + 'agent-execution.png' });
    }
    await page.getByRole('button', { name: '新建会话' }).click();
    await page.getByText('输入第一条指令，开始新的执行会话').waitFor();
    assert.match(await picker.getAttribute('aria-label'), /模型 A，ultra/);
    assert.equal(await contextUsage.getAttribute('aria-label'), '上下文窗口，暂无用量数据');
    await page.setViewportSize({ width: 390, height: 844 });
    detail.turns[0].seconds = 3661;
    await openRecentChat(page, '查看项目结构');
    await page.getByText('已读取项目目录').waitFor();
    await page.getByText('已停止 · 1 小时 1 分钟 1 秒').waitFor();
    await header.getByRole('status').getByText('已停止', { exact: true }).waitFor();
    assert.match(await picker.getAttribute('aria-label'), /模型 B，high/);
    assert.match(await contextUsage.getAttribute('aria-label'), /41% 已用/);
    await picker.click();
    assert.equal(await fastMode.getAttribute('aria-pressed'), 'true');
    await fastMode.click();
    assert.equal(await fastMode.getAttribute('aria-pressed'), 'false');
    assert.equal(await popupBolt.getAttribute('fill'), 'none');
    assert.equal(await triggerBolt.count(), 0);
    await page.getByRole('button', { name: '选择模型，模型 B' }).click();
    const popup = await page.getByRole('dialog', { name: '模型与推理强度' }).boundingBox();
    assert.ok(popup.x >= 0 && popup.x + popup.width <= 390);
    assert.equal(await page.locator('.agent-execution').evaluate(el => el.scrollWidth <= el.clientWidth + 1), true);
    availableRuntimes = [runtimes[0]];
    permissionPolicies = ['ASK', 'FULL_ACCESS'];
    await page.reload();
    await toggle.click();
    await page.getByRole('button', { name: '新建会话' }).click();
    await drawer.waitFor({ state: 'hidden' });
    await page.getByText('输入第一条指令，开始新的执行会话').waitFor();
    assert.equal(await header.getByRole('button', { name: '详情', exact: true }).count(), 0);
    await checkToolbar();
    await page.setViewportSize({ width: 320, height: 844 });
    await checkToolbar();
    await runtimePicker.check(runtimes[0].name);
    assert.match(await policyPicker.getAttribute('aria-label'), /请求批准/);
    await policyPicker.click();
    await page.getByRole('menuitemradio', { name: /^完全访问权限/ }).click();
    await checkToolbar('完全访问');
    await page.setViewportSize({ width: 1280, height: 900 });
    await toolbar.locator('.runtime-switch').waitFor();
    await checkToolbar('完全访问');
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('agent execution resumes two different history threads while both are starting on one runtime', async () => {
  const runtime = { id: 'work', name: 'work', workspace: '/project' };
  const sessions = ['历史会话一', '历史会话二'].map((title, i) => ({
    id: 'thread-' + i, title, runtimeId: runtime.id, workspace: runtime.workspace,
  }));
  const details = new Map(sessions.map(session => [session.id, { session, turns: [] }]));
  const starts = [];
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions\//, route => route.fulfill({
      json: { code: 10000, data: details.get(new URL(route.request().url()).pathname.split('/').pop()) },
    }));
    await page.routeWebSocket(/\/ws\/v1\/agent-executions/, ws => {
      const send = data => ws.send(JSON.stringify(data));
      ws.onMessage(raw => {
        const { id, method, params } = JSON.parse(raw);
        const detail = details.get(params.threadId);
        if (method === 'turn/start') {
          starts.push(params);
          detail.session.serverRunning = true;
          detail.liveRevision = 1;
          detail.turns.push({ id: params.turnId, prompt: params.prompt, text: '', status: 'RUNNING',
            step: '启动中', seconds: 0, approvals: [] });
        }
        send({ id, result: method === 'turn/start' ? detail : true });
        if (method === 'thread/list' || method === 'turn/start') {
          send({ method: 'summer/runtime/concurrencyChanged', params: [
            { runtimeId: runtime.id, currentConcurrency: starts.length, maxConcurrency: 6 },
          ] });
          send({ method: 'summer/session/index', params: { available: true, writable: true, runtimes: [runtime], sessions } });
        }
      });
    });
  });
  try {
    const sidebar = page.getByRole('complementary', { name: '会话', exact: true });
    for (const [i, chat] of sessions.entries()) {
      await openRecentChat(page, chat.title);
      await page.getByRole('textbox', { name: '执行指令' }).fill('继续' + i);
      await page.getByRole('button', { name: '发送', exact: true }).click();
      await sidebar.getByText(`运行中 ${i + 1}/6`, { exact: true }).waitFor();
      assert.equal(await page.locator('.execution-session-heading .execution-concurrency').count(), 0);
    }
    assert.deepEqual(starts.map(turn => turn.threadId), sessions.map(chat => chat.id));
    assert.equal(new Set(starts.map(turn => turn.turnId)).size, 2);
    assert.ok(starts.every(turn => !Object.hasOwn(turn, 'runtimeId')));
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('agent execution keeps selected runtime concurrency separate from desktop continuation', async () => {
  const runtime = { id: 'registered', name: '本机 Codex App Server', workspace: '/workspace' };
  const desktop = { id: 'desktop', title: '从桌面继续', runtimeId: null, workspace: '/desktop/project' };
  const activeDesktop = { id: 'active', title: '桌面任务', desktopRunning: true };
  let runtimes = [runtime];
  let rows = [
    { runtimeId: null, currentConcurrency: 0, maxConcurrency: 1 },
    { runtimeId: runtime.id, currentConcurrency: 2, maxConcurrency: 6 },
  ];
  const detail = { session: desktop, turns: [] };
  let continuation;
  const { page, errors } = await open('agent-execution', '', false, async (page) => {
    await page.route(/\/agent-executions(?:\/|$)/, async (route) => {
      const request = route.request();
      const path = new URL(request.url()).pathname;
      let data;
      if (path.endsWith('/agent-executions')) {
        data = { available: true, writable: true, workspace: '/desktop/project', sessions: [desktop, activeDesktop], runtimes };
      } else if (path.endsWith('/concurrency')) {
        data = rows;
      } else if (request.method() === 'POST') {
        continuation = { path, body: request.postDataJSON() };
        detail.turns = [{ id: path.split('/').pop(), prompt: continuation.body.prompt, text: '已续聊',
          status: 'SUCCEEDED', seconds: 1, approvals: [] }];
        data = detail;
      } else {
        data = detail;
      }
      await route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    const header = page.locator('.execution-main header');
    const toolbar = page.locator('.execution-sidebar-heading');
    const selected = page.getByRole('complementary', { name: '会话', exact: true });
    const heading = header.locator('.execution-session-heading');
    const count = (section, text) => section.getByText(text, { exact: true });
    const selector = runtimePickerFor(page);
    await count(selected, '运行中 1/1').waitFor();
    assert.match(await selected.getByRole('status').getAttribute('title'), /当前并发 0，最大并发 1/);
    await openRecentChat(page, desktop.title);
    await count(heading, '此会话 · 默认工作区 · 运行中 0/1').waitFor();
    await page.setViewportSize({ width: 390, height: 844 });
    const details = header.getByRole('button', { name: '详情', exact: true });
    assert.equal(await details.getAttribute('aria-expanded'), 'false');
    await details.click();
    await count(heading, '此会话 · 默认工作区 · 运行中 0/1').waitFor();
    await page.setViewportSize({ width: 1280, height: 900 });
    await selector.check('默认工作区');
    const input = page.getByRole('textbox', { name: '执行指令' });
    await input.fill('继续桌面会话');
    await input.press('Enter');
    await page.getByText('已续聊', { exact: true }).waitFor();
    assert.match(continuation.path, /\/agent-executions\/desktop\/turns\/[^/]+$/);
    assert.equal(Object.hasOwn(continuation.body, 'runtimeId'), false);
    rows[0].currentConcurrency = 1;
    rows[1].maxConcurrency = 9;
    await count(selected, '运行中 1/1').waitFor();
    await count(heading, '此会话 · 默认工作区 · 运行中 1/1').waitFor();
    await selector.choose(runtime.name);
    await heading.getByRole('heading', { name: '新会话' }).waitFor();
    await selector.check(runtime.name);
    assert.equal(await heading.locator('.execution-concurrency').count(), 0);

    await count(selected, '运行中 0/9').waitFor();
    assert.equal(await selected.getByText(desktop.title).count(), 0);
    rows = [rows[0]];
    await count(selected, '运行中 0').waitFor();
    await selector.choose('默认工作区');
    await heading.getByRole('heading', { name: desktop.title }).waitFor();
    runtimes = null;
    await page.reload();
    await count(selected, '运行中 1/1').waitFor();
    assert.equal(await selector.trigger.count(), 0);
    await openRecentChat(page, desktop.title);
    await heading.getByRole('heading', { name: desktop.title }).waitFor();
    assert.equal(await header.locator('.execution-concurrency').count(), 0);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

async function openDesktopTimer(seconds) {
  const session = { id: 'desktop', title: '桌面计时', desktopRunning: true };
  const turn = { id: 'run', status: 'DESKTOP_RUNNING', seconds, text: '', prompt: '计时', approvals: [] };
  const detail = { session, turns: [turn] };
  const index = { available: true, sessions: [session] };
  const connection = { reads: 0, fail: false };
  const { page, errors } = await open('agent-execution', '', false, async page => {
    const now = Date.now();
    await page.clock.install({ time: now });
    await page.clock.pauseAt(now + 10000);
    await page.route(url => url.pathname === turnRoot, route =>
      route.fulfill({ json: { code: 10000, data: index } }));
    await page.route(url => url.pathname === turnRoot + '/concurrency', route =>
      route.fulfill({ json: { code: 10000, data: [] } }));
    await page.route(url => url.pathname === turnRoot + '/desktop', route => {
      connection.reads++;
      if (connection.fail) return route.fulfill({
        status: 503, json: failureEnvelope({ code: 40109, message: '暂时无法读取会话' }),
      });
      return route.fulfill({ json: { code: 10000, data: detail } });
    });
    await page.routeWebSocket(/\/ws\/v1\/agent-executions/, ws => {
      connection.socket = ws;
      const send = data => ws.send(JSON.stringify(data));
      ws.onMessage(raw => {
        const { id, method, params } = JSON.parse(raw);
        send({ id, result: true });
        if (method === 'thread/list') {
          send({ method: 'summer/session/index', params: index });
        }
        if (method === 'thread/read') {
          connection.publish = () => send({ method: 'summer/session/detail',
            params: { token: params.token, prefix: 0, detail, running: session.desktopRunning } });
        }
      });
    });
  });
  return { page, errors, connection, session, turn };
}

test('desktop execution ticks between snapshots and stops at the reported duration', async () => {
  const { page, errors, connection, session, turn } = await openDesktopTimer(58);
  try {
    const status = page.locator('article .execution-status');
    await status.waitFor();
    assert.equal(await status.innerText(), '客户端执行中 · 58 秒');
    const before = connection.reads;
    await page.clock.fastForward(2000);
    assert.equal(await status.innerText(), '客户端执行中 · 1 分钟');
    await page.clock.fastForward(1000);
    assert.equal(await status.innerText(), '客户端执行中 · 1 分钟 1 秒');
    turn.seconds = 60;
    turn.text = '延迟到达的进度';
    connection.publish();
    await page.getByText(turn.text, { exact: true }).waitFor();
    assert.equal(await status.innerText(), '客户端执行中 · 1 分钟 1 秒');
    await page.clock.fastForward(3000);
    assert.equal(await status.innerText(), '客户端执行中 · 1 分钟 4 秒');
    assert.equal(connection.reads, before);
    session.desktopRunning = false;
    turn.status = 'SUCCEEDED';
    turn.seconds = 63;
    connection.publish();
    await status.filter({ hasText: '已完成' }).waitFor();
    await page.clock.fastForward(2000);
    assert.equal(await status.innerText(), '已完成 · 1 分钟 3 秒');
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('desktop execution freezes on disconnect until a fresh detail arrives', async () => {
  const { page, errors, connection, turn } = await openDesktopTimer(10);
  try {
    const status = page.locator('article .execution-status');
    await status.waitFor();
    await page.clock.fastForward(2000);
    assert.equal(await status.innerText(), '客户端执行中 · 12 秒');
    connection.fail = true;
    await connection.socket.close();
    await page.getByText(/暂时无法读取会话/).waitFor();
    await page.clock.fastForward(1000);
    assert.equal(await status.innerText(), '客户端执行中 · 12 秒');
    turn.seconds = 11;
    connection.fail = false;
    await page.clock.fastForward(500);
    await status.filter({ hasText: '11 秒' }).waitFor();
    await page.clock.fastForward(1000);
    assert.equal(await status.innerText(), '客户端执行中 · 12 秒');
    // A silent subscription must expire even when the WebSocket stays open.
    await page.clock.runFor(10000);
    const frozen = await status.innerText();
    await page.clock.fastForward(3000);
    assert.equal(await status.innerText(), frozen);
    turn.seconds = 17;
    connection.publish();
    await status.filter({ hasText: '17 秒' }).waitFor();
    await page.clock.fastForward(1000);
    assert.equal(await status.innerText(), '客户端执行中 · 18 秒');
    await page.context().setOffline(true);
    await page.waitForFunction(() => !navigator.onLine);
    await page.clock.fastForward(4000);
    assert.equal(await status.innerText(), '客户端执行中 · 18 秒');
    turn.seconds = 25;
    await page.context().setOffline(false);
    await status.filter({ hasText: '25 秒' }).waitFor();
    await page.clock.fastForward(1000);
    assert.equal(await status.innerText(), '客户端执行中 · 26 秒');
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('agent execution locks an open desktop chat and restores its draft when the client finishes', async () => {
  const chat = { id: 'desktop', title: '桌面会话', desktopRunning: false, updatedAt: '2026-12-12T00:00:00Z' };
  const desktopTurns = [];
  const server = { id: 'server', title: '标题很长的后台会话，用于验证窄屏状态不会被挤掉', serverRunning: true };
  const turn = { id: 'run', prompt: '核对状态', text: '', status: 'RUNNING', seconds: 2, approvals: [] };
  let posts = 0;
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions(?:\/|$)/, async route => {
      const path = new URL(route.request().url()).pathname;
      if (route.request().method() === 'POST') posts++;
      const data = path.endsWith('/agent-executions')
        ? { available: true, writable: true, sessions: [chat, server] }
        : path.endsWith('/concurrency') ? [] : path.endsWith('/server')
        ? { session: server, turns: [turn] }
        : { session: chat, turns: desktopTurns };
      await route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    const input = page.getByRole('textbox', { name: '执行指令' });
    const add = page.getByRole('button', { name: '添加图片或附件' });
    const send = page.getByRole('button', { name: '发送', exact: true });
    await input.fill('待发送草稿');
    await page.locator('.execution-composer input[type=file]').setInputFiles({
      name: 'draft.txt', mimeType: 'text/plain', buffer: Buffer.from('draft'),
    });
    chat.desktopRunning = true;
    await page.locator('#execution-client-busy').waitFor({ timeout: 15000 });
    assert.equal(await page.locator('#execution-client-busy [role="status"]').innerText(), '客户端执行中');
    const menu = page.getByRole('button', { name: '会话', exact: true });
    const recent = page.getByRole('navigation', { name: '最近会话' });
    const serverRow = recent.getByRole('button', { name: new RegExp('^' + server.title) });
    const serverRing = serverRow.locator('.execution-activity-ring');
    const clientRing = recent.getByRole('button', { name: '桌面会话 客户端执行中' }).locator('.execution-activity-ring');
    const appearance = el => {
      const style = getComputedStyle(el);
      return [style.animationName, style.animationDuration, style.color];
    };
    const [serverStyle, clientStyle] = await Promise.all([serverRing.evaluate(appearance), clientRing.evaluate(appearance)]);
    assert.equal(serverStyle[0], 'execution-ring-spin');
    assert.deepEqual(serverStyle.slice(0, 2), clientStyle.slice(0, 2));
    assert.notEqual(serverStyle[2], clientStyle[2]);
    const total = page.locator('.execution-history-heading .execution-active-count');
    assert.equal(await total.innerText(), '运行中 2');
    await serverRow.press('Escape');
    assert.equal(await recent.isVisible(), true);
    await page.setViewportSize({ width: 320, height: 844 });
    assert.equal(await menu.getAttribute('aria-expanded'), 'false');
    const mobileActivity = page.locator('#execution-menu-activity');
    assert.equal(await mobileActivity.innerText(), '运行中 2');
    const [animation] = await mobileActivity.locator('.execution-activity-ring').evaluate(appearance);
    assert.equal(animation, 'execution-ring-spin');
    assert.ok(await page.locator('.execution-session-actions').evaluate(el => el.scrollWidth <= el.parentElement.clientWidth));
    await page.setViewportSize({ width: 390, height: 844 });
    const mobileStatus = page.locator('.execution-header').getByRole('status');
    await mobileStatus.getByText('客户端执行中', { exact: true }).waitFor();
    await page.setViewportSize({ width: 1280, height: 900 });
    server.serverRunning = false;
    assert.equal(await input.isDisabled(), true);
    assert.equal(await add.isDisabled(), true);
    assert.equal(await send.isDisabled(), true);
    assert.equal(await page.getByRole('button', { name: '停止执行' }).count(), 0);
    await page.locator('.execution-composer form').evaluate(form => {
      const transfer = new DataTransfer();
      transfer.items.add(new File(['extra'], 'extra.txt'));
      form.dispatchEvent(new DragEvent('drop', { bubbles: true, dataTransfer: transfer }));
      form.dispatchEvent(new ClipboardEvent('paste', { bubbles: true, clipboardData: transfer }));
      form.requestSubmit();
    });
    assert.equal(posts, 0);
    assert.equal(await page.locator('.execution-attachments li').count(), 1);
    chat.desktopRunning = false;
    await page.locator('#execution-client-busy').waitFor({ state: 'detached' });
    await recent.waitFor();
    await serverRing.waitFor({ state: 'detached', timeout: 10000 });
    assert.equal(await clientRing.count(), 0);
    assert.equal(await total.innerText(), '运行中 0');
    assert.equal(await total.locator('.execution-activity-ring').count(), 0);
    await serverRow.press('Escape');
    assert.equal(await recent.isVisible(), true);
    assert.equal(await input.inputValue(), '待发送草稿');
    assert.equal(await input.isEnabled(), true);
    assert.equal(await add.isEnabled(), true);
    assert.equal(await send.isEnabled(), true);
    assert.equal(await page.getByRole('button', { name: '移除 draft.txt' }).isEnabled(), true);
    desktopTurns.push({ id: 'client-complete', prompt: '客户端短任务', text: '客户端新答复',
      status: 'SUCCEEDED', seconds: 1, approvals: [] });
    chat.updatedAt = '2026-12-12T00:00:01Z';
    await page.getByText('客户端新答复', { exact: true }).waitFor({ timeout: 12000 });
    assert.equal(await input.inputValue(), '待发送草稿');
    server.serverRunning = true;
    await page.setViewportSize({ width: 320, height: 844 });
    await page.getByRole('button', { name: '会话', exact: true }).click();
    await serverRow.click();
    const header = page.locator('.execution-header');
    assert.equal(await header.getByRole('button', { name: '详情', exact: true }).count(), 0);
    await mobileStatus.getByText('服务端执行中', { exact: true }).waitFor();
    const box = await mobileStatus.boundingBox();
    assert.ok(box.x >= 0 && box.x + box.width <= 320);
    assert.ok(await header.getByRole('heading').evaluate(el => el.scrollWidth > el.clientWidth));
    server.serverRunning = false;
    turn.status = 'SUCCEEDED';
    await mobileStatus.getByText('已完成', { exact: true }).waitFor();
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('agent execution keeps a draft editable until an idle writer releases the conversation', async () => {
  const session = { id: 'held', title: '桌面会话', desktopRunning: false, writerBusy: true };
  const turn = { id: 'prior', prompt: '检查', text: '完成', status: 'SUCCEEDED', seconds: 1, approvals: [] };
  const submissions = [];
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions(?:\/|$)/, async route => {
      const request = route.request();
      const path = new URL(request.url()).pathname;
      let data = { session, turns: [turn] };
      if (path.endsWith('/agent-executions')) data = { available: true, sessions: [session] };
      else if (path.endsWith('/concurrency')) data = [];
      else if (request.method() === 'POST') submissions.push(request.postDataJSON().prompt);
      await route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    const input = page.getByRole('textbox', { name: '执行指令' });
    const send = page.getByRole('button', { name: '发送', exact: true });
    const note = page.getByText('会话被占用，可编辑草稿', { exact: true });
    await note.waitFor();
    await input.fill('先保留这段草稿');
    await input.press('Enter');
    assert.equal(await send.isEnabled(), false);
    assert.deepEqual(submissions, []);
    session.writerBusy = false;
    await note.waitFor({ state: 'hidden', timeout: 12000 });
    assert.equal(await input.inputValue(), '先保留这段草稿');
    assert.deepEqual(submissions, []);
    await send.click();
    await page.waitForFunction(() => document.querySelector('textarea').value === '');
    assert.deepEqual(submissions, ['先保留这段草稿']);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('agent execution creates a chat branch from an occupied session and keeps the draft unsent', async () => {
  const parent = { id: 'held', title: '原始会话', desktopRunning: false, writerBusy: true };
  const child = { id: 'child', title: '分支 · 原始会话', writerBusy: false };
  const turn = { id: 'finished', prompt: '此前的检查', text: '原始答复', status: 'SUCCEEDED', seconds: 1, approvals: [] };
  const attempts = [], submissions = [];
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions(?:\/|$)/, async route => {
      const request = route.request();
      const path = new URL(request.url()).pathname;
      let data;
      if (path.endsWith('/agent-executions')) {
        data = { available: true, chatBranchAvailable: true, sessions: attempts.length > 1 ? [child, parent] : [parent] };
      } else if (path.endsWith('/concurrency')) data = [];
      else if (request.method() === 'POST' && path.includes('/held/branches/')) {
        attempts.push(path);
        if (attempts.length === 1) return route.fulfill({ status: 503 });
        data = child;
      } else {
        if (request.method() === 'POST') submissions.push(path);
        data = { session: path.endsWith('/child') ? child : parent, turns: [turn] };
      }
      await route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    const input = page.getByRole('textbox', { name: '执行指令' });
    const branch = page.getByRole('button', { name: '创建聊天分支', exact: true });
    const send = page.getByRole('button', { name: '发送', exact: true });
    await page.setViewportSize({ width: 320, height: 780 });
    await input.fill('待编辑的后续问题');
    const status = page.locator('#execution-writer-busy [role="status"]');
    assert.equal(await status.innerText(), '会话被占用，可编辑草稿');
    const [notice, button] = await Promise.all([status.boundingBox(), branch.boundingBox()]);
    assert.ok(button.y < notice.y + notice.height, '分支按钮应与占用提示并排');
    assert.ok(await send.isDisabled());
    await branch.click();
    await page.locator('.execution-heading .arco-alert-error').waitFor();
    assert.equal(await input.inputValue(), '待编辑的后续问题');
    await branch.click();
    await page.getByRole('heading', { name: child.title }).waitFor();
    await page.getByText('原始答复', { exact: true }).waitFor();
    assert.equal(attempts.length, 2);
    assert.equal(attempts[0], attempts[1]);
    assert.equal(await input.inputValue(), '待编辑的后续问题');
    assert.ok(await send.isEnabled());
    assert.deepEqual(submissions, []);
    await input.fill('');
    await page.reload();
    await page.getByRole('heading', { name: child.title }).waitFor();
    assert.deepEqual(submissions, []);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('agent execution previews a suggested prompt for its source turn and accepts it as an editable draft', async () => {
  const sessions = [{ id: 'alpha', title: '第一条会话' }, { id: 'beta', title: '第二条会话' }];
  let releaseSuggestion, firstRequest;
  const heldSuggestion = new Promise(resolve => { releaseSuggestion = resolve; });
  const submissions = [];
  let predictionRequests = 0;
  let predictionUnavailable = false;
  const { page, errors } = await open('agent-execution', '', false, async page => {
    // This listener starts before the initial Vite navigation.
    firstRequest = page.waitForRequest(r => r.url().endsWith('/turn-alpha/suggestion'), { timeout: 25000 });
    await page.route(/\/agent-executions(?:\/|$)/, async route => {
      const path = new URL(route.request().url()).pathname;
      let data;
      if (path.endsWith('/agent-executions')) {
        data = { available: true, suggestedPromptsAvailable: true, sessions };
      } else if (path.endsWith('/concurrency')) {
        data = [{ runtimeId: null, currentConcurrency: 0, maxConcurrency: 1 }];
      } else {
        const session = sessions.find(item => path.includes('/' + item.id));
        if (path.endsWith('/suggestion')) {
          predictionRequests++;
          if (predictionUnavailable) return route.fulfill({ status: 503 });
          if (session === sessions[0]) {
            await heldSuggestion;
          }
          data = { text: '继续检查' + session.title };
        } else {
          if (route.request().method() === 'POST') submissions.push(route.request().postDataJSON());
          data = { session, turns: [{ id: 'turn-' + session.id, prompt: '检查', text: '检查完成', status: 'SUCCEEDED', seconds: 1, approvals: [] }] };
        }
      }
      await route.fulfill({ json: { code: 10000, data } });
    });
  });
  const input = page.getByRole('textbox', { name: '执行指令' });
  const settingsButton = page.getByRole('button', { name: '智能体设置', exact: true });
  const settings = page.getByRole('dialog', { name: '智能体设置' });
  const setting = settings.getByRole('switch', { name: '提示词推荐' });
  const settingLabel = settings.getByText('提示词推荐', { exact: true });
  const accept = page.getByRole('button', { name: '按 Tab 键接受' });
  try {
    await firstRequest;
    await openRecentChat(page, sessions[1].title);
    await accept.waitFor();
    const response = page.waitForResponse(r => r.url().endsWith('/turn-alpha/suggestion'));
    releaseSuggestion();
    await response;
    assert.equal(await input.getAttribute('placeholder'), '继续检查第二条会话');
    assert.equal(await input.inputValue(), '');
    await input.press('Enter');
    await input.press('Shift+Tab');
    assert.equal(await input.inputValue(), '');
    await input.press('Tab');
    assert.equal(await input.inputValue(), '继续检查第二条会话');
    assert.equal(await input.evaluate(el => el === document.activeElement), true);
    assert.equal(submissions.length, 0);
    await input.fill('先运行回归测试');
    await input.press('Enter');
    await page.waitForFunction(() => document.querySelector('textarea').value === '');
    assert.equal(submissions[0].prompt, '先运行回归测试');
    assert.equal(await page.getByRole('switch', { name: '提示词推荐' }).count(), 0);
    await settingsButton.click();
    assert.equal(await setting.isChecked(), true);
    assert.equal(await settings.getByRole('button', { name: '从运行时导入项目' }).count(), 0);
    await settingLabel.click();
    assert.equal(await setting.isChecked(), false);
    await settings.getByRole('button', { name: '完成' }).click();
    const count = predictionRequests;
    await page.reload();
    await settingsButton.click();
    await page.getByText('检查完成').waitFor();
    assert.equal(await setting.isChecked(), false);
    assert.equal(predictionRequests, count);
    await page.keyboard.press('Escape');
    await settings.waitFor({ state: 'hidden' });
    await input.fill('保留我的草稿');
    await settingsButton.click();
    await setting.press('Space');
    assert.equal(await setting.isChecked(), true);
    await settings.getByRole('button', { name: '完成' }).click();
    await page.waitForLoadState('networkidle');
    assert.equal(await accept.count(), 0);
    assert.equal(await input.inputValue(), '保留我的草稿');
    await page.locator('input[type=file]').setInputFiles({
      name: '项目说明.txt', mimeType: 'text/plain', buffer: Buffer.from('项目说明'),
    });
    await input.fill('');
    assert.equal(await accept.count(), 0);
    await page.getByRole('button', { name: '移除 项目说明.txt' }).click();
    await accept.waitFor();
    await page.getByRole('button', { name: '最大化', exact: true }).click();
    await input.press('Escape');
    assert.equal(await accept.count(), 0);
    await page.getByRole('button', { name: '还原', exact: true }).waitFor();
    await openRecentChat(page, sessions[0].title);
    await page.setViewportSize({ width: 390, height: 844 });
    await accept.click();
    assert.equal(await input.inputValue(), '继续检查第一条会话');
    assert.equal(submissions.length, 1);
    predictionUnavailable = true;
    const failure = page.waitForResponse(r => r.url().endsWith('/suggestion') && r.status() === 503);
    await page.reload();
    await failure;
    assert.equal(await accept.count(), 0);
    await input.fill('手动续聊');
    assert.equal(await page.getByRole('button', { name: '发送' }).isEnabled(), true);
    assert.deepEqual(errors, []);
  } finally {
    releaseSuggestion();
    await page.close();
  }
});

test('agent execution opens local Codex import only from its settings', async () => {
  let canImport = true, sourceRequests = 0;
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions(?:\/|$)/, async route => {
      const path = new URL(route.request().url()).pathname;
      let data = [];
      if (path.endsWith('/agent-executions')) {
        data = { available: true, sessions: [], projects: [], codexImportAvailable: canImport };
      } else if (path.endsWith('/projects/codex')) {
        sourceRequests++;
        data = [{ id: 'local', name: '本机示例项目', roots: ['/workspace/example'] }];
      }
      await route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    await page.setViewportSize({ width: 390, height: 844 });
    const openSettings = page.getByRole('button', { name: '智能体设置', exact: true });
    await openSettings.waitFor();
    const startImport = page.getByRole('button', { name: '从运行时导入项目' });
    assert.equal(await startImport.count(), 0);
    await openSettings.click();
    const settings = page.getByRole('dialog', { name: '智能体设置' });
    assert.equal(await settings.getByRole('switch', { name: '提示词推荐' }).count(), 0);
    assert.equal(sourceRequests, 0);
    await settings.getByRole('button', { name: '从运行时导入项目' }).click();
    const importer = page.getByRole('dialog', { name: '从运行时导入项目' });
    await importer.getByText('本机示例项目').waitFor();
    assert.equal(sourceRequests, 1);
    assert.equal(await settings.count(), 0);
    await importer.getByRole('button', { name: '取消' }).click();
    await page.waitForFunction(() => document.activeElement?.getAttribute('aria-label') === '智能体设置');
    canImport = false;
    await page.reload();
    await page.getByRole('button', { name: '会话', exact: true }).click();
    await page.getByRole('button', { name: '创建项目' }).waitFor();
    assert.equal(await openSettings.count(), 0);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('agent execution combines runtime catalogs and submits only accessible roots on the owning runtime', async () => {
  const runtimes = [
    { id: 'first', name: '本机甲', workspace: '/a', repositoryId: 'one', repositoryDirectory: 'a' },
    { id: 'second', name: '本机乙', workspace: '/b', repositoryId: 'two', repositoryDirectory: 'b' },
  ];
  const imports = [];
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route('**/api/v1/platform/file-repositories', route => route.fulfill({ json: { code: 10000, data: [] } }));
    await page.route('**/repositories/two/folders?*', route => route.fulfill({ json: { code: 10000, data: [] } }));
    await page.route(/\/agent-executions(?:\/|$)/, async route => {
      const url = new URL(route.request().url());
      let data = [];
      if (url.pathname.endsWith('/agent-executions')) {
        data = { available: true, suggestedPromptsAvailable: true, sessions: [], projects: [], runtimes, codexImportAvailable: true };
      } else if (url.pathname.endsWith('/projects/codex')) {
        data = url.searchParams.get('runtimeId') === 'first'
          ? [{ id: 'shared', name: '共享项目', roots: [] }, { id: 'locked', name: '其他项目', roots: [] }]
          : [{ id: 'shared', name: '共享项目', roots: ['/b/p'] }, { id: 'unique', name: '独立项目', roots: ['/b/q'] }];
      } else if (route.request().method() === 'PUT') {
        imports.push(route.request().postDataJSON());
      }
      await route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    await page.getByRole('button', { name: '智能体设置', exact: true }).click();
    await page.getByRole('switch', { name: '提示词推荐' }).waitFor();
    await page.getByRole('button', { name: '从运行时导入项目' }).click();
    const dialog = page.getByRole('dialog', { name: '从运行时导入项目' });
    await dialog.getByRole('combobox', { name: '运行时' }).selectOption('');
    await dialog.getByText('运行时项目（3）').waitFor();
    const shared = dialog.getByRole('checkbox', { name: /共享项目/ });
    assert.ok(await shared.isEnabled());
    assert.ok(await dialog.getByRole('checkbox').first().isEnabled());
    assert.ok(await dialog.getByRole('checkbox', { name: /其他项目/ }).isDisabled());
    const filter = dialog.getByRole('combobox', { name: '运行时' });
    await filter.selectOption('first');
    assert.ok(await shared.isDisabled());
    assert.equal(await dialog.getByText('独立项目').count(), 0);
    await filter.selectOption('');
    await shared.check();
    await dialog.getByRole('button', { name: /导入所选项目/ }).click();
    await dialog.waitFor({ state: 'hidden' });
    assert.deepEqual(imports, [{ runtimeId: 'second', localDirectory: '/b/p', repositoryId: 'two', repositoryDirectory: 'b' }]);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('agent execution reserves the toolbar and title until the index arrives', async () => {
  let resume;
  const ready = new Promise(resolve => { resume = resolve; });
  const session = { id: 'first', runtimeId: 'r', title: '已加载的会话' };
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions(?:\/|$)/, async route => {
      const path = new URL(route.request().url()).pathname;
      if (path === turnRoot) await ready;
      const data = path === turnRoot
        ? { available: true, runtimes: [{ id: 'r', name: '本机' }], sessions: [session] }
        : path.endsWith('/concurrency') ? [] : { session, turns: [] };
      await route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    const toolbar = page.locator('.execution-toolbar');
    await page.getByLabel('正在加载运行时').waitFor();
    await page.getByRole('heading', { name: '正在加载会话标题' }).waitFor();
    assert.equal(await page.getByRole('heading', { name: '新会话', exact: true }).count(), 0);
    const before = await toolbar.boundingBox();
    resume();
    await page.getByRole('heading', { name: session.title }).waitFor();
    assert.equal((await toolbar.boundingBox()).height, before.height);
    assert.equal(await page.getByLabel('正在加载运行时').count(), 0);
    assert.deepEqual(errors, []);
  } finally { resume(); await page.close(); }
});

test('agent execution imports the actual Claude and DeepSeek project directories, not workspace children', async () => {
  const runtimes = ['Claude Code', 'DeepSeek Harness'].map((name, i) => ({
    name, id: 'rt' + i, workspace: '/dev/summer', repositoryId: 'repo', repositoryDirectory: 'root',
    capabilities: { desktopHistory: false, modelSelection: false, imageInput: false, permissionPolicies: ['ASK'] },
  }));
  const projects = [{ id: 'saved', name: '已有', runtimeId: 'rt0', localDirectory: '/dev/app', version: 1 }];
  const reads = [], writes = [];
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route('**/api/v1/platform/file-repositories', route => route.fulfill({ json: { code: 10000, data: [] } }));
    await page.route('**/repositories/repo/folders?*', route => route.fulfill({ json: { code: 10000, data: [] } }));
    await page.route(/\/agent-executions(?:\/|$)/, async route => {
      const req = route.request(), url = new URL(req.url());
      let data = [];
      if (url.pathname === turnRoot) {
        data = { available: true, sessions: [], projects, runtimes, codexImportAvailable: false };
      } else if (url.pathname.endsWith('/projects/folders')) {
        const params = Object.fromEntries(url.searchParams);
        reads.push(params);
        data = params.runtimeId === 'rt0' ? ['/dev/app', '/claude/group/child'] : ['/deepseek/app', '/deepseek/group'];
      } else if (req.method() === 'PUT') {
        const body = req.postDataJSON();
        writes.push({ path: url.pathname, body });
        if (writes.length === 2)
          return route.fulfill({ status: 409, json: failureEnvelope({ code: 30001, message: '项目名称已使用' }) });
        data = { ...body, id: url.pathname.split('/').pop(), version: 1 };
        projects.push(data);
      } else if (!url.pathname.endsWith('/concurrency')) reads.push(url.pathname);
      await route.fulfill({ json: { code: 10000, data } });
    });
  });
  try {
    const openImport = async () => {
      await page.getByRole('button', { name: '智能体设置', exact: true }).click();
      await page.getByRole('button', { name: '从运行时导入项目' }).click();
    };
    const dialog = page.getByRole('dialog', { name: '从运行时导入项目' });
    const submit = dialog.getByRole('button', { name: /导入所选项目/ });
    const app = dialog.getByRole('checkbox', { name: /^app/ });
    await openImport();
    await app.waitFor();
    assert.ok(await app.isDisabled());
    await dialog.getByText('/claude/group/child', { exact: true }).waitFor();
    assert.equal(await dialog.getByText(/summer/).count(), 0);
    await dialog.getByRole('checkbox', { name: 'child' }).check();
    await submit.click();
    await dialog.waitFor({ state: 'hidden' });
    await page.locator('aside summary').getByText('child').waitFor();
    assert.deepEqual(writes[0].body, {
      name: 'child', runtimeId: 'rt0', localDirectory: '/claude/group/child',
      repositoryId: 'repo', repositoryDirectory: 'root', version: 0,
    });
    await runtimePickerFor(page).choose('DeepSeek Harness');
    await openImport();
    await app.check();
    await dialog.getByText('/deepseek/app', { exact: true }).waitFor();
    assert.equal(await dialog.getByText(/summer/).count(), 0);
    await dialog.getByRole('checkbox', { name: 'group' }).check();
    await submit.click();
    await dialog.getByText(/项目名称已使用/).waitFor();
    await dialog.getByRole('textbox', { name: /项目名称/ }).fill('app-test');
    await submit.click();
    await dialog.waitFor({ state: 'hidden' });
    assert.deepEqual(reads, ['rt0', 'rt1'].map(runtimeId => ({runtimeId, projectCatalog: 'true'})));
    assert.equal(writes.length, 4);
    assert.equal(writes[1].path, writes[3].path);
    assert.equal(writes[3].body.name, 'app-test');
    assert.equal(writes[3].body.localDirectory, '/deepseek/app');
    for (const write of writes.slice(1)) {
      assert.equal(write.body.runtimeId, 'rt1');
      assert.match(write.path, /\/projects\/[a-f0-9-]{36}$/);
    }
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test('agent execution remembers unsubmitted permission choices for each conversation', async () => {
  const first = { id: 'f5c1bd3f-785a-4f34-b3a0-f6802254dc51', title: '第一条会话' };
  const second = { id: 'f0fe77e7-1291-45a1-9e45-631c08c01cb0', title: '第二条会话' };
  const sessions = [first, second];
  let policies = ['ASK', 'AUTO_REVIEW', 'FULL_ACCESS'];
  const submissions = [];
  const { page, errors } = await open('agent-execution', '', false, async (page) => {
    await page.route(/\/agent-executions(?:\/|$)/, async route => {
      const path = new URL(route.request().url()).pathname;
      let data;
      if (path.endsWith('/agent-executions')) {
        data = { available: true, writable: true, sessions, permissionPolicies: policies };
      } else if (path.endsWith('/concurrency')) {
        data = [{ runtimeId: null, currentConcurrency: 0, maxConcurrency: 1 }];
      } else {
        const session = sessions.find(s => path.includes(s.id));
        if (route.request().method() === 'POST') submissions.push(route.request().postDataJSON());
        data = { session, turns: [], permissionPolicy: session.id === second.id ? 'AUTO_REVIEW' : 'ASK' };
      }
      await route.fulfill({ json: { code: 10000, data } });
    });
  });
  const policy = page.getByRole('button', { name: /^权限策略，/ });
  const openChat = title => openRecentChat(page, title);
  const check = async label => {
    await page.getByRole('button', { name: '权限策略，' + label, exact: true, disabled: false }).waitFor();
  };
  const choose = async label => {
    await policy.click();
    await page.getByRole('menuitemradio', { name: new RegExp('^' + label) }).click();
    await check(label);
  };
  try {
    await check('请求批准');
    await choose('帮我批准');
    await openChat(second.title);
    await check('帮我批准');
    await choose('请求批准');
    await choose('完全访问权限');
    await page.locator('.execution-sidebar-heading').getByText('完全访问', { exact: true }).waitFor();
    await openChat(first.title);
    await check('帮我批准');
    await page.getByRole('button', { name: '新建会话', exact: true }).click();
    await check('请求批准');
    await openChat(second.title);
    await check('完全访问权限');
    await page.reload();
    await page.getByRole('heading', { name: second.title, exact: true }).waitFor();
    await check('完全访问权限');
    const executionUrl = page.url();
    await page.goto('about:blank');
    await page.goto(executionUrl);
    await page.getByRole('heading', { name: second.title, exact: true }).waitFor();
    await check('完全访问权限');
    assert.equal(submissions.length, 0);
    await page.getByRole('textbox', { name: '执行指令' }).fill('验证续聊使用已保存的策略');
    await page.getByRole('button', { name: '发送', exact: true }).click();
    await page.waitForFunction(() => document.querySelector('textarea').value === '');
    assert.equal(submissions[0].permissionPolicy, 'FULL_ACCESS');
    policies = ['ASK', 'AUTO_REVIEW'];
    await page.reload();
    await check('请求批准');
    await openChat(first.title);
    await check('帮我批准');
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('agent execution streams deltas, reconnects and never replays a turn', async () => {
  let detail, socket, connects = 0, starts = 0, polls = 0;
  const session = { id: 'chat', title: '推送验收', updatedAt: new Date().toISOString() };
  const index = { available: true, writable: true, sessions: [] };
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions(?:\/|$)/, route => {
      const path = new URL(route.request().url()).pathname;
      if (!path.endsWith('/' + session.id)) polls++;
      return route.fulfill({ json: { code: 10000, data: path.endsWith('/agent-executions') ? index : path.endsWith('/concurrency') ? [] : detail } });
    });
    await page.routeWebSocket(/\/ws\/v1\/agent-executions/, ws => {
      socket = ws;
      connects++;
      const send = data => ws.send(JSON.stringify(data));
      ws.onMessage(raw => {
        const { id, method, params } = JSON.parse(raw);
        if (method === 'thread/list') {
          send({ method: 'summer/runtime/concurrencyChanged', params: [
            { runtimeId: null, currentConcurrency: starts, maxConcurrency: starts ? 6 : 4 },
          ] });
          send({ method: 'summer/session/index', params: index });
        }
        if (method === 'turn/start') {
          starts++;
          session.serverRunning = true;
          send({ method: 'summer/runtime/concurrencyChanged', params: [
            { runtimeId: null, currentConcurrency: 1, maxConcurrency: 6 },
          ] });
          session.id = params.threadId;
          index.sessions = [session];
          detail = { session, liveRevision: 1, turns: [{ id: params.turnId, status: 'RUNNING',
            text: '已收到', prompt: params.prompt, seconds: 1, approvals: [] }] };
          return send({ id, result: detail });
        }
        send({ id, result: true });
        if (method === 'summer/session/sync') {
          send({ method: 'item/agentMessage/delta', params: { ...params, revision: 2,
            delta: connects === 1 ? '首次增量' : '恢复增量', seconds: 2 } });
        }
      });
    });
  });
  try {
    const activity = page.getByRole('complementary', { name: '会话', exact: true });
    await activity.getByText('运行中 0/4', { exact: true }).waitFor();
    await page.getByRole('textbox', { name: '执行指令' }).fill('测试推送');
    await page.getByRole('button', { name: '发送', exact: true }).click();
    await page.getByText('已收到首次增量', { exact: true }).waitFor();
    await activity.getByText('运行中 1/6', { exact: true }).waitFor();
    await page.waitForTimeout(1550);
    assert.equal(polls, 0);
    await socket.close();
    await page.getByText('已收到恢复增量', { exact: true }).waitFor();
    assert.equal(starts, 1);
    assert.equal(connects, 2);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('agent execution clears a denied fallback list only after a fresh socket index', async () => {
  let connections = 0;
  let publish;
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions$/, route => route.fulfill({
      status: 403, json: failureEnvelope({ code: 20001, message: '会话列表访问被拒绝' }),
    }));
    await page.routeWebSocket(/\/ws\/v1\/agent-executions/, ws => {
      if (++connections === 1) return ws.close();
      ws.onMessage(raw => {
        const { id, method } = JSON.parse(raw);
        ws.send(JSON.stringify({ id, result: true }));
        if (method === 'thread/list') publish = () => ws.send(JSON.stringify({
          method: 'summer/session/index', params: { available: true, sessions: [] },
        }));
      });
    });
  });
  try {
    const denied = page.getByText('会话列表访问被拒绝', { exact: true });
    await denied.waitFor();
    await page.waitForTimeout(2000);
    assert.ok(await denied.isVisible());
    publish();
    await denied.waitFor({ state: 'hidden', timeout: 3000 });
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test('agent execution stops polling denied details and concurrency until retry', async () => {
  let details = 0, usage = 0;
  const session = { id: 'restricted', title: '权限验证' };
  const { page, errors } = await open('agent-execution', '', false, async page => {
    await page.route(/\/agent-executions(?:\/|$)/, route => {
      const path = new URL(route.request().url()).pathname;
      if (path.endsWith('/agent-executions'))
        return route.fulfill({ json: { code: 10000, data: { available: true, sessions: [session] } } });
      if (path.endsWith('/concurrency')) usage++;
      else if (++details > 1)
        return route.fulfill({ json: { code: 10000, data: { session, turns: [] } } });
      return route.fulfill({
        status: 403, json: failureEnvelope({ code: 20001, message: '会话详情访问被拒绝' }),
      });
    });
  });
  try {
    const denied = page.getByText('会话详情访问被拒绝', { exact: true });
    await denied.waitFor();
    await page.waitForTimeout(5500);
    assert.deepEqual([details, usage], [1, 1]);
    await page.getByRole('button', { name: '刷新', exact: true }).click();
    await denied.waitFor({ state: 'hidden', timeout: 3000 });
    assert.equal(details, 2);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});
