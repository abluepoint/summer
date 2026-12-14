import { failureEnvelope } from './api-fixture.mjs';
// Component regression with synthetic identity/HTTP; root owns real T10 Chrome acceptance.
import assert from 'node:assert/strict';
import {before,after,test} from 'node:test';
import {fileURLToPath} from 'node:url';
import {createServer} from 'vite';
import {chromium} from 'playwright-core';
let vite,browser,origin,pageErrors=0;
before(async()=>{vite=await createServer({root:fileURLToPath(new URL('..',import.meta.url)),logLevel:'error',cacheDir:process.env.SUMMER_PARAMETER_COMPONENT_CACHE_DIR,server:{port:Number(process.env.SUMMER_UI_PORT||20573),strictPort:true,hmr:false,watch:{ignored:['**/*']}},plugins:[{name:'parameter-history',configureServer(server){server.middlewares.use(async(req,res,next)=>{if(!req.url.startsWith('/__t18-t19/'))return next();res.setHeader('Content-Type','text/html');res.end(await server.transformIndexHtml(req.url,'<div id="root"></div><script type="module" src="/scripts/t18-t19-browser-fixture.tsx"></script>'));});}}]});await vite.listen();origin=`http://127.0.0.1:${vite.httpServer.address().port}`;browser=await chromium.launch({headless:true,executablePath:'/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'});});
after(async()=>{await browser?.close();await vite?.watcher.close();vite?.httpServer.closeAllConnections();await vite?.close();assert.equal(pageErrors,0);});
const deferred=()=>{let release;const promise=new Promise(resolve=>{release=resolve;});return{promise,release};};
const root='/api/v1/platform/system-parameters',key='component.history',other='component.other';
const row=(page,name=key)=>page.locator('.arco-table').first().getByRole('row').filter({has:page.getByRole('cell',{name,exact:true})});
const history=(page,name=key)=>page.getByRole('dialog',{name:'版本历史 · '+name,exact:true});
async function open({inactive=false,racing=false}={}){
 const page=await browser.newPage();page.setDefaultTimeout(5000);page.setDefaultNavigationTimeout(30000);page.on('pageerror',()=>pageErrors++);
 const state={version:inactive?3:2,inactive,historyReads:0,otherReads:0,rollbackExpected:null,old:deferred(),oldStarted:deferred()};
 const detail=name=>({id:name,key:name,type:'STRING',value:'current',status:name===key&&state.inactive?'INACTIVE':'ACTIVE',version:name===key?state.version:22});
 const versions=name=>({currentVersion:name===key?state.version:22,currentState:name===key&&state.inactive?'INACTIVE':'PUBLISHED',items:[{revision:1,parameterKey:name,state:'PUBLISHED',value:'original',status:'ACTIVE',currentVersion:state.version},...(name===key&&state.inactive?[{revision:3,parameterKey:name,state:'INACTIVE',value:'current',status:'INACTIVE',currentVersion:state.version}]:[])]});
 await page.route('**/api/**',async route=>{const request=route.request(),url=new URL(request.url());let data,status=200;
  if(url.pathname.includes('system-parameter-events'))data={items:[]};
  else if(request.method()==='GET'&&url.pathname.endsWith('/versions')){const name=decodeURIComponent(url.pathname.slice(root.length+1,-'/versions'.length));data=versions(name);if(name===other)state.otherReads++;else{state.historyReads++;if(racing&&state.historyReads===1){state.oldStarted.release();await state.old.promise;}}}
  else if(request.method()==='GET')data={items:[detail(key),detail(other)],page:0,size:20,totalElements:2,totalPages:1,projection:'detail'};
  else if(url.pathname.endsWith('/deactivate')||url.pathname.endsWith('/enable')){state.version++;state.inactive=url.pathname.endsWith('/deactivate');data=detail(key);}
  else if(url.pathname.endsWith('/rollback')){state.rollbackExpected=request.postDataJSON().expectedVersion;if(state.rollbackExpected!==state.version)status=409;else{state.version++;state.inactive=false;}data=detail(key);}
  else throw new Error('Unexpected component route');
  await route.fulfill({status,contentType:'application/json',body:JSON.stringify(status<400?{code: 10000, data,requestId:'component-history'}:failureEnvelope({ code: 31503, message: 'stale version', requestId:'component-stale' }))}).catch(()=>{});
 });
 await page.goto(origin+'/__t18-t19/system-parameters');await row(page).waitFor();return{page,state};
}
async function rollback(page,state,expected){const pending=page.waitForResponse(r=>new URL(r.url()).pathname===root+'/'+key+'/rollback');pending.catch(()=>{});await history(page).getByRole('button',{name:'回滚',exact:true}).first().click();const response=await pending;assert.equal(response.status(),200);assert.equal(state.rollbackExpected,expected);}
for (const inactive of [false, true]) {
  test(`reopened history uses the current version after ${inactive ? 'enabling' : 'deactivating'}`, async () => {
    const { page, state } = await open({ inactive });
    try {
      const trigger = row(page).getByRole('button', { name: '版本历史', exact: true });
      const dialog = history(page);
      await trigger.click();
      await dialog.getByText('original', { exact: true }).waitFor();
      await dialog.getByRole('button', { name: '关闭', exact: true }).click();
      await dialog.waitFor({ state: 'hidden' });
      await row(page).getByRole('button', { name: inactive ? '启用' : '停用', exact: true }).click();
      await row(page).getByText(inactive ? '已启用' : '已停用', { exact: true }).waitFor();
      await trigger.click();
      await rollback(page, state, inactive ? 4 : 3);
      assert.ok(state.historyReads >= 2);
    } finally {
      await page.close();
    }
  });
}
test('closing a loading dialog returns focus and a late response cannot replace another parameter’s history', async () => {
  const { page, state } = await open({ racing: true });
  try {
    const trigger = row(page).getByRole('button', { name: '版本历史', exact: true });
    await trigger.click();
    await state.oldStarted.promise;
    await history(page).waitFor();
    assert.equal(await history(page).getByRole('button', { name: '回滚' }).count(), 0);
    await history(page).getByRole('button', { name: '关闭', exact: true }).press('Escape');
    await history(page).waitFor({ state: 'hidden' });
    await trigger.and(page.locator(':focus')).waitFor();
    await row(page, other).getByRole('button', { name: '版本历史', exact: true }).click();
    await history(page, other).getByText('original', { exact: true }).waitFor();
    const lateResponse = page.waitForResponse((response) => new URL(response.url()).pathname === root + '/' + key + '/versions');
    state.old.release();
    await lateResponse;
    assert.ok(await history(page, other).isVisible());
    assert.equal(await history(page).count(), 0);
    assert.equal(state.otherReads, 1);
  } finally {
    state.old.release();
    await page.close();
  }
});
