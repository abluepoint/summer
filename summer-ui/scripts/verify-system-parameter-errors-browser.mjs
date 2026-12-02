import assert from 'node:assert/strict';
import {before,after,test} from 'node:test';
import {fileURLToPath} from 'node:url';
import {createServer} from 'vite';
import {chromium} from 'playwright-core';
let vite,browser,origin,pageErrors=0;
const success=data=>({success:true,data,requestId:'component-read'});
before(async()=>{vite=await createServer({root:fileURLToPath(new URL('..',import.meta.url)),logLevel:'error',cacheDir:process.env.SUMMER_PARAMETER_COMPONENT_CACHE_DIR,server:{port:0,hmr:false,watch:{ignored:['**/*']}},plugins:[{name:'parameter-errors',configureServer(server){server.middlewares.use(async(req,res,next)=>{if(!req.url.startsWith('/__t18-t19/'))return next();res.setHeader('Content-Type','text/html');res.end(await server.transformIndexHtml(req.url,'<div id="root"></div><script type="module" src="/scripts/t18-t19-browser-fixture.tsx"></script>'));});}}]});await vite.listen();origin=`http://127.0.0.1:${vite.httpServer.address().port}`;browser=await chromium.launch({headless:true,executablePath:'/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'});});
after(async()=>{await browser?.close();await vite?.watcher.close();vite?.httpServer.closeAllConnections();await vite?.close();assert.equal(pageErrors,0);});
const violations = [{ field: 'value', message: 'must not exceed maximum', rejectedValue: 'MUST_NOT_RENDER' }];
const scenarios = [
  { name: 'creation retains field validation in the drawer', create: true, status: 400, code: 'SUMMER_PARAMETER_INVALID', requestId: 'parameter-create-invalid', violations },
  { name: 'editing reports field violations in the modal', status: 400, code: 'SUMMER_PARAMETER_INVALID', requestId: 'parameter-edit-invalid', violations },
  { name: 'editing retains unsaved values on conflict and confirms discard', status: 409, code: 'SUMMER_PARAMETER_VERSION_CONFLICT', requestId: 'parameter-conflict', violations: [] },
];
for (const scenario of scenarios) test(scenario.name, async () => {
  const page = await browser.newPage();
  page.setDefaultTimeout(5000);
  page.setDefaultNavigationTimeout(30000);
  page.on('pageerror', () => pageErrors++);
  await page.route('**/api/**', (route) => {
    const req = route.request();
    const parameter = { id: 'param', key: 'component.parameter', type: 'STRING', value: 'current', status: 'ACTIVE', version: 1 };
    const read = req.method() === 'GET';
    const data = new URL(req.url()).pathname.includes('system-parameter-events') ? { items: [] } :
      { items: [parameter], page: 0, size: 20, totalElements: 1, totalPages: 1, projection: 'detail' };
    const body = read ? success(data) : {
      success: false,
      error: { code: scenario.code, message: 'controlled failure', violations: scenario.violations },
      requestId: scenario.requestId,
    };
    return route.fulfill({ status: read ? 200 : scenario.status, contentType: 'application/json', body: JSON.stringify(body) });
  });
  try {
    await page.goto(origin + '/__t18-t19/system-parameters');
    const trigger = page.getByRole('button', { name: scenario.create ? '新建参数' : '编辑', exact: true });
    await trigger.click();
    const editor = scenario.create ? page.locator('.arco-drawer') : page.getByRole('dialog', { name: '编辑', exact: true });
    const value = editor.getByRole('textbox', { name: '值', exact: true });
    if (scenario.create) await editor.getByRole('textbox', { name: '键', exact: true }).fill('component.new');
    await value.fill('unsaved-value');
    await editor.getByRole('button', { name: '确定', exact: true }).click();
    await editor.getByText(new RegExp(scenario.requestId)).waitFor();
    if (scenario.violations.length) await editor.getByText(violations[0].message, { exact: true }).waitFor();
    assert.equal(await value.inputValue(), 'unsaved-value');
    assert.ok(!(await editor.innerText()).includes('MUST_NOT_RENDER'));

    if (scenario.status === 409) {
      const confirm = page.getByRole('dialog', { name: '放弃未保存的配置？' });
      await value.press('Escape');
      await confirm.getByRole('button', { name: '继续编辑' }).click();
      await confirm.waitFor({ state: 'hidden' });
      assert.equal(await value.inputValue(), 'unsaved-value');
      await editor.getByRole('button', { name: '取消', exact: true }).click();
      await confirm.getByRole('button', { name: '放弃修改' }).click();
      await editor.waitFor({ state: 'hidden' });
      await trigger.and(page.locator(':focus')).waitFor();
    }
  } finally { await page.close(); }
});
