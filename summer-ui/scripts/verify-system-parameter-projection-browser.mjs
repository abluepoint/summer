// Synthetic identity/HTTP component regression; real acceptance lives in scripts/acceptance/t07.
import assert from 'node:assert/strict';
import {before,after,test} from 'node:test';
import {fileURLToPath} from 'node:url';
import {createServer} from 'vite';
import {chromium} from 'playwright-core';
let vite,browser,origin,pageErrors=0;
before(async()=>{vite=await createServer({root:fileURLToPath(new URL('..',import.meta.url)),logLevel:'error',cacheDir:process.env.SUMMER_PARAMETER_COMPONENT_CACHE_DIR,server:{port:Number(process.env.SUMMER_UI_PORT||20573),strictPort:true,hmr:false,watch:{ignored:['**/*']}},plugins:[{name:'parameter-projection',configureServer(server){server.middlewares.use(async(req,res,next)=>{if(!req.url.startsWith('/__t18-t19/'))return next();res.setHeader('Content-Type','text/html');res.end(await server.transformIndexHtml(req.url,'<div id="root"></div><script type="module" src="/scripts/t18-t19-browser-fixture.tsx"></script>'));});}}]});await vite.listen();origin=`http://127.0.0.1:${vite.httpServer.address().port}`;browser=await chromium.launch({headless:true,executablePath:'/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'});});
after(async()=>{await browser?.close();await vite?.watcher.close();vite?.httpServer.closeAllConnections();await vite?.close();assert.equal(pageErrors,0);});
const details=[['false',false,'BOOLEAN'],['zero',0,'INTEGER'],['null',null,'STRING'],['empty','','STRING']].map(([suffix,value,type])=>({id:'fixture-'+suffix,key:'component.'+suffix,type,value,status:'ACTIVE',description:suffix==='false'?'Fixture description':undefined,version:0}));
async function open({ summary = false } = {}) {
  const page = await browser.newPage();
  page.setDefaultTimeout(10000);
  page.setDefaultNavigationTimeout(30000);
  page.on('pageerror', () => pageErrors++);
  await page.route('**/api/**', (route) => {
    const url = new URL(route.request().url());
    let data = { items: [] };
    if (!url.pathname.includes('system-parameter-events')) {
      const keyword = url.searchParams.get('keyword')?.toLowerCase() ?? '';
      const type = url.searchParams.get('type');
      const status = url.searchParams.get('status');
      const matches = details.filter((item) =>
        (!type || item.type === type) && (!status || item.status === status) &&
        (item.key.includes(keyword) || item.description?.toLowerCase().includes(keyword))
      );
      const items = summary ? matches.map(({ id, key, type, status, description }) => ({
        id, key, type, status, description,
      })) : matches;
      data = { items, page: 0, size: 20, totalElements: items.length, totalPages: 1, projection: summary ? 'summary' : 'detail' };
    }
    return route.fulfill({ contentType: 'application/json', body: JSON.stringify({ success: true, data, requestId: 'component-projection' }) });
  });
  await page.goto(origin + '/__t18-t19/system-parameters');
  await page.getByRole('cell', { name: 'component.false', exact: true }).waitFor();
  return page;
}
const table=page=>page.locator('.arco-table').first();
const row=(page,key)=>table(page).getByRole('row').filter({has:page.getByRole('cell',{name:key,exact:true})});
test('summary omitted value and version use explicit display placeholders',async()=>{const page=await open({summary:true});try{const cells=row(page,'component.false').getByRole('cell');assert.equal(await cells.nth(2).innerText(),'—');assert.equal(await cells.nth(3).innerText(),'Fixture description');assert.equal(await cells.nth(5).innerText(),'—');assert.equal((await table(page).innerText()).includes('undefined'),false);assert.equal(await row(page,'component.false').getByRole('button',{name:'编辑',exact:true}).isDisabled(),true);}finally{await page.close();}});
test('detail retains false zero null and empty values with version zero',async()=>{const page=await open();try{for(const item of details){const cells=row(page,item.key).getByRole('cell');assert.equal(await cells.nth(2).innerText(),String(item.value));assert.equal(await cells.nth(5).innerText(),'0');}assert.equal(await row(page,'component.false').getByRole('button',{name:'编辑',exact:true}).isEnabled(),true);}finally{await page.close();}});
test('submits the edited filters on enter and restores all filters on reset', async () => {
  const page = await open();
  try {
    const search = page.getByRole('search', { name: '查询参数' });
    const keyword = search.getByRole('textbox', { name: '键或描述' });
    const type = search.getByRole('combobox', { name: '类型' });
    const status = search.getByRole('combobox', { name: '状态' });
    const requests = [];
    page.on('request', (request) => {
      const url = new URL(request.url());
      if (url.pathname.endsWith('/system-parameters')) requests.push(url.searchParams);
    });
    await keyword.fill(' description ');
    await type.click();
    await page.getByRole('option', { name: 'BOOLEAN', exact: true }).click();
    await status.click();
    await page.getByRole('option', { name: '已启用', exact: true }).click();
    assert.equal(requests.length, 0);
    await keyword.press('Enter');
    await row(page, 'component.zero').waitFor({ state: 'hidden' });
    assert.equal(await row(page, 'component.false').getByRole('cell', { name: 'Fixture description' }).isVisible(), true);
    assert.equal(requests.length, 1);
    assert.equal(requests[0].get('page'), '0');
    assert.equal(requests[0].get('keyword'), 'description');
    assert.equal(requests[0].get('type'), 'BOOLEAN');
    assert.equal(requests[0].get('status'), 'ACTIVE');
    assert.equal(requests[0].get('projection'), 'detail');
    await search.getByRole('button', { name: '重置', exact: true }).click();
    await row(page, 'component.zero').waitFor();
    assert.equal(await keyword.inputValue(), '');
    assert.equal(requests.length, 2);
    for (const name of ['keyword', 'type', 'status']) assert.equal(requests[1].has(name), false);
  } finally {
    await page.close();
  }
});
