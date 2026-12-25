import { failureEnvelope } from './api-fixture.mjs';
import assert from 'node:assert/strict';
import { before, after, test } from 'node:test';
import { createServer } from 'vite';
import { fileURLToPath } from 'node:url';
import { chromium } from 'playwright-core';
let vite, browser, origin;
const client = {
  clientId: 'fixture-client',
  clientName: 'Original client',
  authenticationMethods: ['none'],
  grantTypes: ['authorization_code'],
  redirectUris: ['https://example.test/callback'],
  postLogoutRedirectUris: [],
  scopes: ['openid'],
  status: 'ACTIVE',
  version: 7,
};
const loginApplication = {
  applicationId: 'login-app',
  name: '登录应用',
  description: '应用登录',
  version: 1,
};
const loginClient = {
  ...client,
  applicationId: loginApplication.applicationId,
  clientId: 'login-client',
  accessType: 'USER_LOGIN',
};
const reply = (route, data, status = 200) =>
  route.fulfill({
    status,
    contentType: 'application/json',
    headers: { 'X-Request-Id': 'oauth-fixture-request' },
    body: JSON.stringify(
      status < 400
        ? { code: 10000, data, requestId: 'oauth-fixture-request' }
        : failureEnvelope({ code: status === 412
                  ? 30105
                  : 10603, message: status === 412
                  ? 'Client version has changed'
                  : 'Invalid callback', requestId: 'oauth-fixture-request' })
    ),
  });
before(async () => {
  vite = await createServer({
    root: fileURLToPath(new URL('..', import.meta.url)),
    cacheDir: fileURLToPath(
      new URL('../node_modules/.vite-oauth-client-tests', import.meta.url)
    ),
    logLevel: 'error',
    server: { port: 0, strictPort: false },
    plugins: [
      {
        name: 'oauth-browser-fixture',
        configureServer(server) {
          server.middlewares.use(async (req, res, next) => {
            if (!req.url.startsWith('/__oauth/')) return next();
            res.setHeader('Content-Type', 'text/html');
            res.end(
              await server.transformIndexHtml(
                req.url,
                '<div id="root"></div><script type="module" src="/scripts/oauth-clients-browser-fixture.tsx"></script>'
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
async function open(
  write,
  applications = [],
  canDelete = false,
  query = '',
  clients = [client],
  grants = {}
) {
  const page = await browser.newPage();
  page.setDefaultTimeout(15000);
  await page.route('**/api/v1/platform/authorization/operations?*', (route) =>
    reply(route, {
      actions: {
        'applications.create': true,
        'applications.edit': true,
        'applications.status': true,
        'applications.delete': canDelete,
        'applications.credentials': true,
        'applications.rotate': true,
        'applications.security.read': true,
        'applications.security.write': true,
        'applications.permissions.read': true,
        'applications.permissions.write': true,
        ...grants,
      },
    })
  );
  await page.route('**/api/security/**', (route) => {
    const request = route.request();
    if (
      request.method() === 'GET' &&
      new URL(request.url()).pathname === '/api/security/oauth-clients'
    ) {
      return reply(route, { items: clients, applications });
    }
    return write(route);
  });
  await page.goto(`${origin}/__oauth/page${query}`);
  await applicationsList(page).waitFor({ state: 'attached' });
  return page;
}
const applicationsList = (page) => page.getByRole('list', { name: '应用列表' });
const applicationRow = (page, name) =>
  applicationsList(page).getByRole('listitem').filter({ hasText: name });
const moreActions = (row) => row.getByRole('button', { name: /更多操作/ });
const openConfiguredApplication = (write) =>
  open(write, [loginApplication], false, '', [loginClient, client]);
const openAccessConfiguration = (page) =>
  applicationRow(page, loginApplication.name)
    .getByRole('button', { name: '安全设置' })
    .click();

test('application cards wrap long fields and keep incomplete rows left-aligned', async () => {
  const applications = Array.from({ length: 5 }, (_, index) => ({
    ...loginApplication,
    applicationId: String(index),
    name: `应用 ${index}`,
    serviceUrl: `https://example.test/${'a'.repeat(index ? 8 : 90)}`,
  }));
  const page = await open(
    () => assert.fail('unexpected write'),
    applications,
    false,
    '',
    applications.map(({ applicationId }) => ({
      ...loginClient,
      applicationId,
      clientId: `client-${applicationId}`,
    }))
  );
  try {
    const list = applicationsList(page);
    const cards = list.getByRole('listitem');
    await cards.last().getByText('已启用').waitFor();
    for (const [width, columns] of [
      [1440, 4],
      [1160, 4],
      [960, 3],
      [720, 2],
      [390, 1],
    ]) {
      await page.setViewportSize({ width, height: 900 });
      const boxes = await cards.evaluateAll((items) =>
        items.map((item) => {
          const { x, y, width } = item.getBoundingClientRect();
          return { x, y, width, overflow: item.scrollWidth > item.clientWidth };
        })
      );
      assert.equal(boxes.filter(({ y }) => y === boxes[0].y).length, columns);
      assert.equal(boxes[columns].x, boxes[0].x);
      assert.equal(boxes[columns].width, boxes[0].width);
      assert.ok(boxes.every(({ overflow }) => !overflow));
      assert.ok(await list.evaluate((el) => el.scrollWidth <= el.clientWidth));
      const actionRows = await cards.first().locator('footer button').evaluateAll(
        (buttons) => buttons.map((button) => button.getBoundingClientRect().y)
      );
      assert.equal(new Set(actionRows).size, 1);
    }
  } finally {
    await page.close();
  }
});

test('application search, cancel and versioned deletion respect the delete grant', async () => {
  const applications = [
    {
      applicationId: '33c56d42-8f4a-46a4-aae3-ed0f2b3a5711',
      enterpriseId: 'fixture-enterprise',
      name: '仓库应用',
      owner: 'fixture-creator',
      description: '仓库管理',
      version: 3,
    },
  ];
  const denied = await open(
    () => assert.fail('unexpected write'),
    applications,
    false,
    '',
    [client],
    { 'applications.edit': false }
  );
  try {
    const row = applicationRow(denied, '仓库应用');
    await row.getByText('fixture-creator', { exact: true }).waitFor();
    assert.equal(
      await denied.getByText('应用管理', { exact: true }).isVisible(),
      true
    );
    assert.equal(
      await applicationsList(denied).getByRole('listitem').count(),
      1
    );
    assert.equal(
      await denied.getByText('Original client', { exact: true }).count(),
      0
    );
    assert.equal(
      await denied
        .getByText('独立 OAuth 客户端与授权', { exact: true })
        .count(),
      0
    );
    const labels = ['应用名称', '应用描述', '创建人', '应用状态'];
    for (const label of labels) {
      assert.equal(
        await row.getByText(label, { exact: true }).isVisible(),
        true
      );
    }
    await moreActions(row).press('Enter');
    const rotate = row.getByRole('menuitem', { name: '生成 Client Secret' });
    await rotate.waitFor();
    await denied.keyboard.press('Tab');
    assert.equal(
      await rotate.evaluate((item) => item === document.activeElement),
      true
    );
    assert.equal(
      await row.getByRole('menuitem', { name: '删除应用' }).count(),
      0
    );
    await denied.keyboard.press('Escape');
    await rotate.waitFor({ state: 'hidden' });
    assert.equal(
      await moreActions(row).evaluate(
        (button) => button === document.activeElement
      ),
      true
    );
    assert.equal(
      await row.getByRole('button', { name: '编辑应用资料' }).count(),
      0
    );
    assert.equal(
      await row.getByRole('button', { name: '应用接口权限' }).isVisible(),
      true
    );

    await denied.setViewportSize({ width: 390, height: 800 });
    for (const label of labels) {
      assert.equal(
        await row.getByText(label, { exact: true }).isVisible(),
        true
      );
    }
    const narrow = await row
      .locator('.application-list-identity')
      .boundingBox();
    const narrowDetails = await row
      .locator('.application-list-details')
      .boundingBox();
    assert.ok(narrowDetails.y >= narrow.y + narrow.height);
  } finally {
    await denied.close();
  }

  const writes = [];
  const page = await open(
    (route) => {
      writes.push([route.request().method(), route.request().url()]);
      return reply(route, {
        applicationId: applications.shift().applicationId,
      });
    },
    applications,
    true
  );
  try {
    const search = page.getByPlaceholder(
      '搜索应用名称、描述、服务地址或客户端 ID'
    );
    await search.fill('无匹配应用');
    await page.getByText('没有符合搜索条件的应用', { exact: true }).waitFor();
    await search.fill('仓库');
    const row = applicationRow(page, '仓库应用');
    const remove = async () => {
      await moreActions(row).click();
      await row.getByRole('menuitem', { name: '删除应用' }).click();
    };
    const confirm = page.getByRole('dialog', { name: '删除应用' });
    await remove();
    await confirm.waitFor();
    assert.equal(
      await page.evaluate(() => document.activeElement.textContent),
      '取消'
    );
    await page.keyboard.press('Escape');
    await confirm.waitFor({ state: 'hidden' });
    assert.equal(writes.length, 0);
    await remove();
    await confirm.getByRole('button', { name: '删除应用' }).click();
    await row.waitFor({ state: 'hidden' });
    assert.deepEqual(
      writes.map(([method, url]) => [
        method,
        new URL(url).pathname,
        new URL(url).search,
      ]),
      [
        [
          'DELETE',
          '/api/security/applications/33c56d42-8f4a-46a4-aae3-ed0f2b3a5711',
          '?version=3',
        ],
      ]
    );
  } finally {
    await page.close();
  }
});
const modal = (page) =>
  page.locator('.arco-modal:visible').filter({ has: page.locator('form') });

test('creates and edits a login proxy application from the application form', async () => {
  const applications = [];
  const writes = [];
  const servicePath = '/apps/inventory';
  const serviceUrl = 'http://inventory:8080/web';
  const page = await open((route) => {
    const request = route.request();
    const body = request.postData();
    writes.push(body);
    if (request.method() === 'POST') {
      applications.push({
        applicationId: 'inventory',
        name: '库存转发',
        description: '库存服务',
        serviceUrl,
        servicePath,
        version: 1,
      });
      return reply(route, { applicationId: 'inventory', version: 1 }, 201);
    }
    assert.equal(request.method(), 'PATCH');
    applications[0].servicePath = '/apps/stock';
    applications[0].version = 2;
    return reply(route, { applicationId: 'inventory', version: 2 });
  }, applications);
  try {
    await page.setViewportSize({ width: 390, height: 844 });
    await page.getByRole('button', { name: '新增应用', exact: true }).click();
    const field = (name) => modal(page).getByRole('textbox', { name, exact: true });
    assert.equal(await field('应用服务路径').count(), 0);
    await modal(page).getByText('登录转发', { exact: true }).click();
    await field('应用名称').fill('库存转发');
    await field('应用描述').fill('库存服务');
    await field('转发目标').fill(serviceUrl);
    const save = modal(page).getByRole('button', { name: '保存', exact: true });
    await save.click();
    await modal(page).getByText('请输入有效的应用服务路径，例如 /apps/inventory。', { exact: true }).waitFor();
    assert.equal(writes.length, 0);
    await field('应用服务路径').fill(servicePath);
    await save.click();
    const row = applicationRow(page, '库存转发');
    const link = row.getByRole('link', { name: '库存转发', exact: true });
    await link.waitFor();
    assert.equal(await link.getAttribute('href'), servicePath + '/');
    await row.getByText('待确认（优先 HTTP/2）', { exact: true }).waitFor();
    applications[0].proxyProtocol = 'HTTP_1_1';
    await page.reload();
    await row.getByText('HTTP/1.1（已降级）', { exact: true }).waitFor();
    applications[0].proxyProtocol = 'HTTP_2';
    await page.reload();
    await row.getByText('HTTP/2（优先）', { exact: true }).waitFor();
    assert.match(writes[0], /name="accessType"\r\n\r\nPROXY/);
    assert.ok(writes[0].includes(serviceUrl));
    assert.ok(writes[0].includes(servicePath));
    await row.getByRole('button', { name: '编辑应用资料' }).click();
    assert.equal(await field('应用服务路径').inputValue(), servicePath);
    assert.equal(await field('转发目标').inputValue(), serviceUrl);
    await field('应用服务路径').fill('/apps/stock');
    await save.click();
    await row.locator('a[href="/apps/stock/"]').waitFor();
    assert.match(writes[1], /name="version"\r\n\r\n1/);
    assert.ok(writes[1].includes('/apps/stock'));
  } finally {
    await page.close();
  }
});

test('a linked client is shown with its application and its state can be changed from the row', async () => {
  const application = {
    applicationId: 'linked',
    name: '报表服务',
    description: '定时报表',
    owner: 'report-owner',
    version: 1,
  };
  const linked = {
    ...client,
    applicationId: application.applicationId,
    clientId: 'report-client',
    accessType: 'SERVICE',
  };
  const page = await open(
    async (route) => {
      assert.equal(
        new URL(route.request().url()).pathname,
        '/api/security/oauth-clients/report-client'
      );
      assert.deepEqual(route.request().postDataJSON(), {
        status: 'DISABLED',
        version: 7,
      });
      linked.status = 'DISABLED';
      return reply(route, linked);
    },
    [application],
    false,
    '',
    [linked, client]
  );
  try {
    await page
      .getByPlaceholder('搜索应用名称、描述、服务地址或客户端 ID')
      .fill(linked.clientId);
    const row = applicationRow(page, application.name);
    assert.equal(
      await row.getByText('客户端 ID', { exact: true }).isVisible(),
      true
    );
    await row.getByText('已启用', { exact: true }).waitFor();
    await moreActions(row).click();
    await row.getByRole('menuitem', { name: '停用应用' }).click();
    await row.getByText('已停用', { exact: true }).waitFor();
    const filter = page
      .locator('.application-list-toolbar')
      .getByRole('combobox', { name: '应用状态' });
    await filter.click();
    await page.getByRole('option', { name: '已启用', exact: true }).click();
    await row.waitFor({ state: 'hidden' });
    await filter.click();
    await page.getByRole('option', { name: '已停用', exact: true }).click();
    await row.waitFor();
    await page
      .getByPlaceholder('搜索应用名称、描述、服务地址或客户端 ID')
      .clear();
    assert.equal(
      await page.getByText('Original client', { exact: true }).count(),
      0
    );
    assert.equal(
      await page.getByText(linked.clientId, { exact: true }).count(),
      1
    );
  } finally {
    await page.close();
  }
});

const initialSecurity = {
  version: 7,
  ipAllowlist: ['127.0.0.1'],
  redirectUris: loginClient.redirectUris,
  inAppLoginUrls: [],
};

test('security settings save once and reopen with the saved values', async () => {
  const writes = [];
  let settings = initialSecurity;
  const page = await openConfiguredApplication(async (route) => {
    const request = route.request();
    assert.equal(
      new URL(request.url()).pathname,
      '/api/security/applications/login-app/security'
    );
    if (request.method() === 'GET') return reply(route, settings);
    assert.equal(request.method(), 'PUT');
    const body = request.postDataJSON();
    writes.push(body);
    await new Promise((resolve) => setTimeout(resolve, 150));
    settings = {
      version: 8,
      ipAllowlist: [body.ipAllowlist],
      redirectUris: [body.redirectUris],
      inAppLoginUrls: [body.inAppLoginUrls],
    };
    return reply(route, { version: settings.version });
  });
  try {
    await page.setViewportSize({ width: 390, height: 800 });
    await openAccessConfiguration(page);
    await modal(page)
      .getByRole('textbox', { name: 'IP 白名单', exact: true })
      .fill('192.0.2.*');
    await modal(page)
      .getByRole('textbox', { name: '端内免登地址', exact: true })
      .fill('https://example.test/launch');
    await modal(page)
      .getByRole('button', { name: '保存', exact: true })
      .evaluate((button) => {
        button.click();
        button.click();
      });
    await modal(page).waitFor({ state: 'hidden' });
    assert.deepEqual(writes, [
      {
        version: 7,
        ipAllowlist: '192.0.2.*',
        redirectUris: 'https://example.test/callback',
        inAppLoginUrls: 'https://example.test/launch',
      },
    ]);
    await openAccessConfiguration(page);
    assert.equal(
      await modal(page)
        .getByRole('textbox', { name: 'IP 白名单' })
        .inputValue(),
      '192.0.2.*'
    );
  } finally {
    await page.close();
  }
});

test('application permissions use the system group tree and preserve selections across groups', async () => {
  const catalog = {
    version: 1,
    permissionIds: ['disabled-profile'],
    legacyProfileAccess: false,
    assignablePermissionIds: ['application-api-profile', 'reports-profile'],
    groups: [
      {
        groupId: 'application-api',
        parentGroupId: null,
        name: '应用接口',
        sortOrder: 0,
        version: 1,
      },
      {
        groupId: 'application-child',
        parentGroupId: 'application-api',
        name: '应用目录子组',
        sortOrder: 0,
        version: 1,
      },
      {
        groupId: 'reports',
        parentGroupId: null,
        name: '报表权限',
        sortOrder: 1,
        version: 1,
      },
    ],
    choices: [
      {
        permissionId: 'application-api-profile',
        name: '读取企业应用资料',
        code: 'application-api-profile',
        groupId: 'application-child',
        status: 'ACTIVE',
        type: 'BUSINESS',
      },
      {
        permissionId: 'reports-profile',
        name: '查看报表',
        code: 'reports-profile',
        groupId: 'reports',
        status: 'ACTIVE',
        type: 'BUSINESS',
      },
      {
        permissionId: 'disabled-profile',
        name: '旧访问权限',
        code: 'disabled-profile',
        groupId: 'reports',
        status: 'DISABLED',
        type: 'BUSINESS',
      },
    ],
  };
  const page = await openConfiguredApplication((route) => {
    const request = route.request();
    assert.ok(
      new URL(request.url()).pathname.endsWith('/login-app/permissions')
    );
    if (request.method() === 'GET') return reply(route, catalog);
    const body = request.postDataJSON();
    assert.equal(body.version, 1);
    assert.deepEqual(body.permissionIds.split('\n').sort(), [
      'application-api-profile',
      'disabled-profile',
      'reports-profile',
    ]);
    catalog.permissionIds = body.permissionIds.split('\n');
    catalog.groups[1].name = '更新后的应用子组';
    return reply(route, { version: ++catalog.version });
  });
  try {
    const row = applicationRow(page, loginApplication.name);
    const openPermissions = () =>
      row.getByRole('button', { name: '应用接口权限' }).click();
    await openPermissions();
    const dialog = modal(page);
    await dialog.getByRole('button', { name: '应用接口', exact: true }).click();
    await dialog.getByText('读取企业应用资料', { exact: true }).click();
    await dialog.getByRole('button', { name: '报表权限', exact: true }).click();
    assert.equal(
      await dialog
        .getByRole('checkbox', { name: '旧访问权限', exact: true })
        .isChecked(),
      true
    );
    await dialog.getByText('查看报表', { exact: true }).click();
    await dialog.getByRole('button', { name: '保存' }).click();
    await dialog.waitFor({ state: 'hidden' });
    await page.setViewportSize({ width: 390, height: 800 });
    await openPermissions();
    await dialog
      .getByRole('button', { name: '更新后的应用子组', exact: true })
      .click();
    assert.equal(
      await dialog
        .getByRole('checkbox', { name: '读取企业应用资料', exact: true })
        .isChecked(),
      true
    );
    assert.ok(
      await dialog.evaluate(
        (element) =>
          element.getBoundingClientRect().right <= window.innerWidth + 1
      )
    );
  } finally {
    await page.close();
  }
});

test('conflict, invalid, denied and unavailable responses preserve the draft and requestId', async () => {
  for (const status of [412, 400, 403, 503]) {
    const page = await openConfiguredApplication((route) =>
      route.request().method() === 'GET'
        ? reply(route, initialSecurity)
        : reply(route, null, status)
    );
    try {
      await openAccessConfiguration(page);
      await modal(page)
        .getByRole('textbox', { name: '重定向 URL（回调域名）', exact: true })
        .fill('https://example.test/retained');
      await modal(page)
        .getByRole('button', { name: '保存', exact: true })
        .click();
      await modal(page)
        .getByText(/oauth-fixture-request/)
        .waitFor();
      assert.equal(
        await modal(page)
          .getByRole('textbox', { name: '重定向 URL（回调域名）', exact: true })
          .inputValue(),
        'https://example.test/retained'
      );
      await modal(page)
        .getByRole('button', { name: '取消', exact: true })
        .click();
      await page.getByText('放弃未保存修改？', { exact: true }).waitFor();
      await page
        .locator('.arco-modal')
        .getByRole('button', { name: '取消', exact: true })
        .last()
        .click();
      assert.equal(
        await modal(page)
          .getByRole('textbox', { name: '重定向 URL（回调域名）', exact: true })
          .inputValue(),
        'https://example.test/retained'
      );
    } finally {
      await page.close();
    }
  }
});

test('creating an application saves its HTTP address and shows both generated credentials', async () => {
  const writes = [];
  const applications = [];
  const registeredClients = [client];
  const serviceUrl = 'http://inventory:8080/api';
  const generatedId = 'app-generated';
  const generatedSecret = 'app-secret-fixture';
  const page = await open(
    (route) => {
      const path = new URL(route.request().url()).pathname;
      if (path === '/api/security/applications') {
        writes.push({
          path,
          body: route.request().postData(),
          size: route.request().postDataBuffer().length,
          tenant: route.request().headers()['x-tenant-id'],
        });
        applications.push({
          applicationId: 'application-fixture',
          name: 'New application',
          description: 'An internal app',
          serviceUrl,
          enterpriseId: 'fixture-enterprise',
          owner: 'Fixture owner',
          version: 1,
        });
        registeredClients.push({
          ...loginClient,
          clientId: generatedId,
          applicationId: 'application-fixture',
        });
        return reply(
          route,
          {
            applicationId: 'application-fixture',
            version: 1,
            clientId: generatedId,
            clientSecret: generatedSecret,
          },
          201
        );
      }
      assert.fail(`unexpected write to ${path}`);
    },
    applications,
    false,
    '',
    registeredClients
  );
  try {
    await page.getByRole('button', { name: '新增应用', exact: true }).click();
    const field = (name) =>
      modal(page).getByRole('textbox', { name, exact: true });
    const iconPanel = modal(page).getByRole('region', { name: '应用图标' });
    assert.equal(
      await iconPanel.evaluate((panel) => {
        const form = panel.parentElement.querySelector('form');
        return (
          !form.contains(panel) &&
          !!(
            panel.compareDocumentPosition(form) &
            Node.DOCUMENT_POSITION_FOLLOWING
          )
        );
      }),
      true
    );
    assert.equal(await field('客户端 ID').count(), 0);
    assert.equal(await field('企业 ID').count(), 0);
    assert.equal(await field('负责人').count(), 0);
    await field('应用名称').fill('New application');
    await field('应用描述').fill('An internal app');
    await field('服务地址').fill('ftp://inventory');
    await modal(page)
      .getByRole('button', { name: '保存', exact: true })
      .click();
    await modal(page)
      .getByText('请输入有效的 HTTP 或 HTTPS 服务地址。', { exact: true })
      .waitFor();
    assert.equal(writes.length, 0);
    await field('服务地址').fill(serviceUrl);
    const source = await page.evaluate(() => {
      const canvas = document.createElement('canvas');
      canvas.width = 800;
      canvas.height = 640;
      const context = canvas.getContext('2d');
      for (let y = 0; y < 320; y++) {
        const gradient = context.createLinearGradient(0, 0, 800, 0);
        gradient.addColorStop(0, `rgb(${y % 256}, 72, 134)`);
        gradient.addColorStop(1, `rgb(255, ${y % 256}, 64)`);
        context.fillStyle = gradient;
        context.fillRect(0, y, 800, 1);
      }
      return canvas.toDataURL('image/png').split(',')[1];
    });
    const sourceFile = {
      name: 'non-square.png',
      mimeType: 'image/png',
      buffer: Buffer.from(source, 'base64'),
    };
    const picker = iconPanel.locator('input[type="file"]');
    const changeIcon = iconPanel.getByRole('button', {
      name: '更换图标',
      exact: true,
    });
    const crop = page
      .locator('.arco-modal:visible')
      .filter({ hasText: '裁剪应用图标' });
    await picker.setInputFiles(sourceFile);
    await crop.waitFor();
    await page.keyboard.press('Escape');
    await crop.waitFor({ state: 'hidden' });
    assert.equal(await field('应用名称').inputValue(), 'New application');
    await page.waitForFunction(() =>
      document.activeElement.textContent.includes('更换图标')
    );
    await picker.setInputFiles(sourceFile);
    await crop.getByRole('slider', { name: '缩放' }).fill('2');
    await crop
      .getByRole('group', { name: '应用图标裁剪预览' })
      .press('ArrowRight');
    await crop.getByRole('button', { name: '应用裁剪', exact: true }).click();
    await crop.waitFor({ state: 'hidden' });
    const preview = iconPanel.locator('.arco-avatar img');
    assert.deepEqual(
      await preview.evaluate(async (image) => {
        await image.decode();
        const canvas = document.createElement('canvas');
        canvas.width = image.naturalWidth;
        canvas.height = image.naturalHeight;
        const context = canvas.getContext('2d');
        context.drawImage(image, 0, 0);
        return [
          canvas.width,
          canvas.height,
          context.getImageData(120, canvas.height / 8, 1, 1).data[3],
          context.getImageData(120, canvas.height * 0.75, 1, 1).data[3],
        ];
      }),
      [240, 240, 255, 0]
    );
    assert.equal(await changeIcon.isVisible(), true);
    await modal(page)
      .getByRole('button', { name: '保存', exact: true })
      .click();
    await modal(page).waitFor({ state: 'hidden' });
    assert.equal(writes.length, 1);
    assert.equal(writes[0].path, '/api/security/applications');
    assert.equal(writes[0].tenant, 'fixture-enterprise');
    assert.ok(writes[0].size < sourceFile.buffer.length / 2);
    assert.match(writes[0].body, /name="description"/);
    assert.match(
      writes[0].body,
      /name="serviceUrl"\r\n\r\nhttp:\/\/inventory:8080\/api/
    );
    assert.match(
      writes[0].body,
      /name="icon"; filename="application-icon.png"/
    );
    assert.doesNotMatch(
      writes[0].body,
      /name="(?:clientId|clientSecret|accessType|redirectUris|scopes|enterpriseId|owner)"/
    );
    const credentials = page.getByRole('dialog', { name: '应用凭据' });
    await credentials.getByText(generatedId, { exact: true }).waitFor();
    await credentials.getByText(generatedSecret, { exact: true }).waitFor();
    await credentials
      .getByRole('button', { name: '关闭', exact: true })
      .click();
    await credentials.waitFor({ state: 'hidden' });
    const row = applicationRow(page, 'New application');
    await row.getByText(serviceUrl, { exact: true }).waitFor();
    await row.getByText(generatedId, { exact: true }).waitFor();
    await row.getByRole('button', { name: '编辑应用资料' }).click();
    assert.equal(await field('服务地址').inputValue(), serviceUrl);
    assert.equal(
      await iconPanel.evaluate((panel) => {
        const form = panel.parentElement.querySelector('form');
        return (
          !form.contains(panel) &&
          !!(
            panel.compareDocumentPosition(form) &
            Node.DOCUMENT_POSITION_FOLLOWING
          )
        );
      }),
      true
    );
    await field('应用描述').fill('未保存的描述');
    await modal(page)
      .getByRole('button', { name: '取消', exact: true })
      .click();
    await page.getByRole('button', { name: '放弃修改', exact: true }).click();
    await modal(page).waitFor({ state: 'hidden' });
    assert.equal(writes.length, 1);
  } finally {
    await page.close();
  }
});

test('credentials can be viewed after reloading and again after rotation', async () => {
  const application = {
    applicationId: 'service-app',
    name: '库存服务',
    description: '服务接入',
    version: 1,
  };
  const registered = {
    ...client,
    applicationId: application.applicationId,
    clientId: 'app-generated-service',
    hasSecret: true,
  };
  let secret = 'fixture-first-secret';
  const page = await open(
    (route) => {
      const request = route.request();
      const url = new URL(request.url());
      assert.equal(request.method(), 'POST');
      if (url.pathname.endsWith('/credentials/rotate')) {
        assert.equal(url.searchParams.get('version'), '1');
        secret = 'fixture-updated-secret';
        application.version++;
      } else
        assert.equal(
          url.pathname,
          '/api/security/applications/service-app/credentials'
        );
      return reply(route, {
        clientId: registered.clientId,
        clientSecret: secret,
      });
    },
    [application],
    false,
    '',
    [registered]
  );
  try {
    const row = applicationRow(page, application.name);
    const credentials = page.getByRole('dialog', { name: '应用凭据' });
    const openCredentials = async () => {
      await row.getByRole('button', { name: '查看应用凭据' }).click();
    };
    await page.reload();
    await openCredentials();
    await credentials.getByText(registered.clientId, { exact: true }).waitFor();
    await credentials.getByText(secret, { exact: true }).waitFor();
    await credentials
      .getByRole('button', { name: '关闭', exact: true })
      .click();
    await page
      .getByText(secret, { exact: true })
      .waitFor({ state: 'detached' });
    await moreActions(row).click();
    await row.getByRole('menuitem', { name: '更新 Client Secret' }).click();
    await page.getByRole('button', { name: '更新 Client Secret' }).click();
    await credentials
      .getByText('fixture-updated-secret', { exact: true })
      .waitFor();
    await credentials
      .getByRole('button', { name: '关闭', exact: true })
      .click();
    await openCredentials();
    await credentials
      .getByText('fixture-updated-secret', { exact: true })
      .waitFor();
  } finally {
    await page.close();
  }
});

test('creating an application requires an active tenant', async () => {
  const page = await open(
    () => assert.fail('unexpected write'),
    [],
    false,
    '?withoutTenant'
  );
  try {
    await page
      .getByText('新增应用前，请先在顶部选择活动租户。', { exact: true })
      .waitFor();
    assert.equal(
      await page
        .getByRole('button', { name: '新增应用', exact: true })
        .isDisabled(),
      true
    );
  } finally {
    await page.close();
  }
});

test('serves Vite modules and deep links under a validated login proxy mount', async () => {
  const headers = {
    Accept: 'text/html',
    'X-Forwarded-Prefix': '/apps/dev-test',
  };
  const page = await fetch(origin + '/dashboard', { headers });
  assert.equal(page.status, 200);
  const html = await page.text();
  assert.ok(html.includes('src="/apps/dev-test/src/main.tsx"'));
  assert.ok(html.includes('href="/apps/dev-test/src/style/startup.css"'));
  assert.ok(html.indexOf('type="importmap"') < html.indexOf('type="module"'));
  const { imports } = JSON.parse(
    html.match(/<script type="importmap">([^<]+)<\/script>/)[1]
  );
  for (const key of ['/@react-refresh', '/@vite/', '/src/', '/node_modules/']) {
    assert.equal(imports[key], '/apps/dev-test' + key);
  }
  for (const prefix of ['', '/apps/../outside']) {
    const direct = await fetch(origin, {
      headers: { ...headers, 'X-Forwarded-Prefix': prefix },
    });
    assert.ok(!(await direct.text()).includes('summer-mount'));
  }
});
