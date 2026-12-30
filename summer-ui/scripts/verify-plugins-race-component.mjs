// Causal component regression only: real React/Arco/page with deferred synthetic HTTP.
// This does not replace or count as the separate real-server Chrome acceptance.
import assert from 'node:assert/strict';
import {createServer} from 'node:http';
import {createRequire} from 'node:module';
import {fileURLToPath} from 'node:url';
import {readFileSync,mkdirSync,writeFileSync,copyFileSync} from 'node:fs';
import {resolve} from 'node:path';
import {createHash} from 'node:crypto';
import {launchBrowser,closeBrowser} from '../../scripts/acceptance/data-scopes/browser-lifecycle.mjs';
const root=fileURLToPath(new URL('../',import.meta.url));
const require=createRequire(root+'package.json');
const {build}=require('esbuild'),{chromium}=require('playwright-core');
const output=process.env.SUMMER_PLUGIN_RACE_EVIDENCE_DIR;
assert.ok(output,'SUMMER_PLUGIN_RACE_EVIDENCE_DIR is required');mkdirSync(output,{recursive:true});
mkdirSync(resolve(output,'executed-inputs'),{recursive:true});copyFileSync(fileURLToPath(import.meta.url),resolve(output,'executed-inputs/verify-plugins-race-component.mjs'));copyFileSync(root+'src/pages/plugins/index.tsx',resolve(output,'executed-inputs/plugins-index.tsx'));
const css = readFileSync(require.resolve('@arco-design/web-react/dist/css/arco.css'), 'utf8') +
  (await require('less').render(readFileSync(root+'src/pages/plugins/style.module.less','utf8'))).css.replaceAll(':global(.arco-card-body)', '.arco-card-body');
const entry=`
import React from 'react';import ReactDOM from 'react-dom';import axios from 'axios';
import Plugins from './src/pages/plugins';import {GlobalContext} from './src/context';
const controls=new Map();let sequence=0;
window.fixture={pending:[],unmountedWarnings:0};
const originalError=console.error;
console.error=(...args)=>{if(args.some(x=>String(x).includes('unmounted component')))window.fixture.unmountedWarnings++;originalError(...args);};
axios.defaults.adapter=config=>new Promise((resolve,reject)=>{
 const id=++sequence;window.fixture.pending.push({id,url:config.url,method:config.method,params:config.params,body:config.data,headers:config.headers,settled:false});
 controls.set(id,{config,resolve,reject});
});
window.fixture.settle=async(id,status,data)=>{
 const control=controls.get(id);if(!control)throw new Error('unknown response');controls.delete(id);
 window.fixture.pending.find(x=>x.id===id).settled=true;
 const requestId='component-'+id;
 const response={status,config:control.config,headers:{'x-request-id':requestId},data:status<400?{code: 10000, data,requestId}:{code:20001,data:{error:{message:'Synthetic denied response',recoveryAction:'CONTACT_ADMIN',violations:[]}},requestId}};
 if(status<400)control.resolve(response);else control.reject({isAxiosError:true,response});
 await new Promise(requestAnimationFrame);await new Promise(requestAnimationFrame);
};
window.fixture.unmount=()=>ReactDOM.unmountComponentAtNode(document.getElementById('root'));
ReactDOM.render(<GlobalContext.Provider value={{lang:'zh-CN'}}><Plugins/></GlobalContext.Provider>,document.getElementById('root'));
`;
const compiled=await build({
  stdin:{contents:entry,resolveDir:root,loader:'tsx'},bundle:true,write:false,target:'es2020',format:'iife',
  tsconfig:root+'tsconfig.json',
  define:{'process.env.NODE_ENV':'"development"', 'import.meta.env':'{}'},
  plugins:[{name:'source-alias',setup(b){
    b.onResolve({filter:/^@\/hooks\/useActiveEnterprise$/},()=>({path:'active',namespace:'tenant-fixture'}));
    b.onLoad({filter:/.*/,namespace:'tenant-fixture'},()=>({contents:"export default () => ({tenantId:'fixture-tenant'})"}));
    b.onLoad({filter:/style\.module\.less$/},()=>({contents:'export default new Proxy({}, { get: (_, name) => name })'}));
  }}]
});
const result={kind:'component-causal-deferred-http',realBackend:false,checks:[],pageErrors:0,counts:{tests:0,failures:0,errors:0,skipped:0},sourceSha256:createHash('sha256').update(readFileSync(root+'src/pages/plugins/index.tsx')).digest('hex')};
const platform='/api/v1/platform/plugins',diagnostic=platform+'/echo-demo/diagnostic';
const plugin=(status='ENABLED',version='1.0.0')=>({pluginId:'echo-demo',source:'OSGI',revision:1,version,status,trusted:true,menus:[],configuration:[]});
const catalog = {runtimeStatus:'READY',uploadMaxBytes:67108864,pendingCleanup:[],unavailable:[],approved:[
  {pluginId:'echo-demo',version:'2.0.0',artifactDigest:'sha256:2',publisher:'test',change:'UPGRADE'},
  {pluginId:'echo-demo',version:'0.9.0',artifactDigest:'sha256:0',publisher:'test',change:'ROLLBACK'},
  {pluginId:'test-plugin',version:'1.0.0',artifactDigest:'sha256:'+'a'.repeat(64),publisher:'test',change:'REGISTER'},
]};
const list=(status,version)=>({items:[plugin(status,version)],revision:1,catalog});
const preview={...catalog.approved[2],displayName:'测试插件',domain:'TENANT',symbolicName:'example.test',
  sha256:'c'.repeat(64),spiRange:'[1,2)',uiSdkRange:'[1,2)',
  menus:[{title:'测试页面',clientCode:'web-business',menuId:'plugins/test-plugin/home'}],
  endpoints:[{method:'GET',path:'/api/v1/enterprises/{enterpriseId}/plugins/test-plugin/hello'}]};
const upload=async (page,name='example.jar',count=1)=>{
  await dialog(page).locator('input[type=file]').setInputFiles({name,mimeType:'application/java-archive',buffer:Buffer.from('fixture')});
  const ids=await pending(page,platform+'/package','post',count);
  assert.equal(await page.evaluate(id=>window.fixture.pending.find(x=>x.id===id).body.get('file').name,ids.at(-1)),name);
  return ids.at(-1);
};
const submit=page=>dialog(page).getByRole('button',{name:'安装',exact:true});
const authorize = async (page, denied=[]) => {
  const [id] = await pending(page,'/api/v1/platform/authorization/operations');
  const actions = await page.evaluate(id=>window.fixture.pending.find(x=>x.id===id).params.actions.split(','),id);
  await settle(page,id,200,{actions:Object.fromEntries(actions.map(key=>[key,!denied.includes(key)]))});
};
const dialog=page=>page.getByRole('dialog');
const click=(parent,name)=>parent.getByRole('button',{name,exact:true}).click();
const inspect=async (page,count=1)=>{
  await click(row(page),'详情与诊断');
  await dialog(page).waitFor();
  const ids=await pending(page,diagnostic,'get',count);
  return ids.at(-1);
};
const dismiss=async page=>{
  await page.keyboard.press('Escape');
  await dialog(page).waitFor({state:'hidden'});
};
const diag={pluginId:'echo-demo',version:'9.0.0',status:'INCOMPATIBLE',trusted:true,compatible:false,diagnostic:'STALE-DIAGNOSTIC',problems:[]};
let owned,server;
function flush(){result.counts.tests=result.checks.length;result.counts.failures=result.checks.filter(x=>x.failure).length;result.counts.errors=result.checks.filter(x=>x.error).length;writeFileSync(resolve(output,'result.json'),JSON.stringify(result,null,2));}
async function pending(page,path,method='get',count=1){await page.waitForFunction(({path,method,count})=>window.fixture.pending.filter(x=>!x.settled&&x.url===path&&x.method===method).length>=count,{path,method,count});return page.evaluate(({path,method})=>window.fixture.pending.filter(x=>!x.settled&&x.url===path&&x.method===method).map(x=>x.id),{path,method});}
const settle=(page,id,status,data)=>page.evaluate(({id,status,data})=>window.fixture.settle(id,status,data),{id,status,data});
async function finishLoad(page,version='1.0.0',status='ENABLED'){const [a]=await pending(page,platform);await settle(page,a,200,list(status,version));}
const row=page=>page.getByRole('row').filter({hasText:'echo-demo'});
async function run(name,fn){let context;try{context=await owned.browser.newContext();const page=await context.newPage();page.setDefaultTimeout(5000);page.on('pageerror',()=>result.pageErrors++);await page.goto('http://127.0.0.1:21573');await finishLoad(page);await authorize(page);await row(page).getByText('已启用',{exact:true}).waitFor();await fn(page);result.checks.push({name,passed:true});}catch(error){result.checks.push({name,passed:false,[error.name==='AssertionError'?'failure':'error']:true,errorType:error.name,reason:error.message.slice(0,600)});}finally{await context?.close();flush();}}
try{
 server=createServer((req,res)=>{res.setHeader('Content-Type',req.url==='/bundle.js'?'text/javascript':'text/html');res.end(req.url==='/bundle.js'?compiled.outputFiles[0].text:'<meta charset="UTF-8"><style>'+css+'</style><div id="root"></div><script src="/bundle.js"></script>');});
 await new Promise((yes,no)=>{server.once('error',no);server.listen(21573,'127.0.0.1',yes);});owned=await launchBrowser(chromium);
 await run('other_sources_are_never_actionable',async page=>{
   await page.getByRole('button',{name:'刷新',exact:true}).click();
   const [a]=await pending(page,platform);
   await settle(page,a,200,{items:[plugin(),{...plugin(),source:'BUILTIN',pluginId:'old-plugin'},{...plugin(),source:undefined,pluginId:'unknown-source'}]});
   await row(page).waitFor();
   assert.equal(await page.getByText('old-plugin').count(),0);
   assert.equal(await page.getByText('unknown-source').count(),0);
   assert.equal(await page.getByRole('button',{name:'读取示例'}).count(),0);
 });
 await run('late_diagnostic_cannot_replace_newer_denial',async page=>{
   const a=await inspect(page);
   await dismiss(page);
   assert.equal(await row(page).getByRole('button',{name:'诊断'}).evaluate(b=>b===document.activeElement),true);
   const b=await inspect(page,2);
   assert.notEqual(a,b);
   await settle(page,b,403);
   await settle(page,a,200,diag);
   await dialog(page).getByText('component-'+b,{exact:false}).waitFor();
   assert.equal(await page.getByText('STALE-DIAGNOSTIC',{exact:true}).count(),0);
 });
 await run('refresh_invalidates_inflight_diagnostic',async page=>{
   const id=await inspect(page);
   await dismiss(page);
   await click(page,'刷新');
   await finishLoad(page);
   await settle(page,id,200,diag);
   assert.equal(await dialog(page).count(),0);
 });
 await run('late_list_load_cannot_clear_newer_refresh_denial',async page=>{
   await click(page,'刷新');
   await click(page,'刷新');
   const [a,b]=await pending(page,platform,'get',2);
   await settle(page,b,403);
   await page.locator('.arco-alert-error').filter({hasText:'component-'+b}).waitFor();
   await settle(page,a,200,list('ENABLED','9.9.9'));
   assert.equal(await row(page).count(),0);
   assert.equal(await page.locator('.arco-alert-error').count(),1);
 });
 await run('lifecycle_start_invalidates_pending_diagnostic',async page=>{
   const id=await inspect(page);
   await dismiss(page);
   await click(row(page),'停用');
   assert.equal(await dialog(page).getByRole('button',{name:'取消'}).evaluate(b=>b===document.activeElement),true);
   await click(dialog(page),'停用');
   const [mutation]=await pending(page,platform+'/echo-demo:disable','post');
   await settle(page,id,200,diag);
   assert.equal(await page.getByText('STALE-DIAGNOSTIC',{exact:true}).count(),0);
   await settle(page,mutation,200,plugin('DISABLED'));
   await finishLoad(page,'1.0.0','DISABLED');
   await row(page).getByText('已停用',{exact:true}).waitFor();
 });
 await run('unmount_invalidates_pending_load_and_diagnostic',async page=>{
   await inspect(page);
   await dismiss(page);
   await click(page,'刷新');
   const ids=await page.evaluate(()=>window.fixture.pending.filter(x=>!x.settled).map(x=>({id:x.id,url:x.url})));
   await page.evaluate(()=>window.fixture.unmount());
   for(const p of ids)await settle(page,p.id,200,p.url===diagnostic?diag:list());
   assert.equal(await page.evaluate(()=>window.fixture.unmountedWarnings),0);
 });
 await run('data_resource_preview_requires_a_bound_application',async page=>{
   await click(page,'安装插件');
   for (const [mode,label] of [['UNBOUND','未配置数据源'],['TABLE_PREFIX','应用表前缀'],['SCHEMA','独立 Schema']]) {
     const database={mode,resources:[{id:'asset',read:['list','detail'],write:['create','update']}]};
     await settle(page,await upload(page),200,{...preview,database});
     await dialog(page).getByText(label,{exact:true}).waitFor();
     await dialog(page).getByText('list, detail',{exact:true}).waitFor();
     await dialog(page).getByText('create, update',{exact:true}).waitFor();
     assert.equal(await submit(page).isDisabled(),mode==='UNBOUND');
   }
   await dismiss(page);
   const diagnostic=await inspect(page);
   await settle(page,diagnostic,200,{...plugin(),domain:'TENANT',problems:[],database:{
     mode:'SCHEMA',resources:[{id:'asset',read:['list'],write:[]}]}});
   await dialog(page).getByText('独立 Schema',{exact:true}).waitFor();
   await page.setViewportSize({width:320,height:710});
   assert.equal(await dialog(page).evaluate(el=>el.scrollWidth<=el.clientWidth),true);
 });
 await run('configure_binding_from_review_keeps_file_and_rechecks_mode',async page=>{
   const sourceUrl=platform+'/data-sources';
   const resources=[{id:'asset',read:['list'],write:['create'],scope:{owner:'owner_id',department:'department_id'}}];
   await click(page,'安装插件');
   await settle(page,await upload(page),200,{...preview,database:{mode:'UNBOUND',resources},
     configurationReads:[{operation:'settings',dictionaries:['asset-category'],parameters:['asset.name.max-length']}]});
   await dialog(page).getByText('asset-category',{exact:true}).waitFor();
   await dialog(page).getByText('asset.name.max-length',{exact:true}).waitFor();
   await dialog(page).getByText('owner_id',{exact:true}).waitFor();
   await dialog(page).getByText('department_id',{exact:true}).waitFor();
   await dialog(page).getByText(/写入需要幂等键/).waitFor();
   await dialog(page).getByText(/插件管理 → 数据源管理/).waitFor();
   await authorize(page);
   await click(dialog(page),'配置数据源');
   const [index]=await pending(page,sourceUrl);
   await settle(page,index,200,{items:[],locked:[],pluginIds:[],sources:['main','ddl'],defaultSource:'main'});
   const form=page.getByRole('dialog',{name:'配置数据源',exact:true});
   await form.waitFor();
   assert.equal(await form.getByLabel('插件 ID').inputValue(),'test-plugin');
   assert.equal(await form.getByLabel('插件 ID').isEditable(),false);
   await form.getByRole('textbox',{name:'表前缀',exact:true}).fill('asset_');
   await form.getByRole('checkbox').check();
   await form.getByLabel('建表数据源').selectOption('ddl');
   await click(form,'测试连接');
   const [check]=await pending(page,sourceUrl+':check','post');
   await settle(page,check,200,{product:'MySQL'});
   await form.getByText(/连接正常/).waitFor();
   await click(form,'保存');
   const [save]=await pending(page,sourceUrl,'put');
   const call=await page.evaluate(id=>window.fixture.pending.find(x=>x.id===id),save);
   assert.deepEqual(JSON.parse(call.body),{pluginId:'test-plugin',sourceBean:'main',migrationBean:'ddl',
     mode:'TABLE_PREFIX',tablePrefix:'asset_',initialize:true});
   assert.equal(call.headers['If-Match'],'"0"');
   await settle(page,save,200,{binding:JSON.parse(call.body),revision:1});
   await form.waitFor({state:'hidden'});
   const [reload]=await pending(page,platform+'/package','post');
   assert.equal(await submit(page).isDisabled(),true);
   await settle(page,reload,200,{...preview,database:{mode:'TABLE_PREFIX',resources}});
   await dialog(page).getByText('应用表前缀',{exact:true}).waitFor();
   assert.equal(await submit(page).isEnabled(),true);
 });
 await run('approved_release_retry_and_cancellation',async page=>{
   await click(page,'安装插件');
   assert.equal(await submit(page).isDisabled(),true);
   assert.equal(await dialog(page).locator('select').count(),0);
   await settle(page,await upload(page),200,preview);
   await dialog(page).getByText('测试插件',{exact:true}).waitFor();
   await dialog(page).getByText('/plugins/test-plugin/home',{exact:true}).waitFor();
   await dialog(page).getByText('GET '+preview.endpoints[0].path,{exact:true}).waitFor();
   await click(dialog(page),'安装');
   const [a]=await pending(page,platform,'post');
   await settle(page,a,503);
   await click(dialog(page),'安装');
   const [b]=await pending(page,platform,'post');
   const [first,second]=await page.evaluate(ids=>window.fixture.pending.filter(x=>ids.includes(x.id)),[a,b]);
   assert.equal(first.headers['Idempotency-Key'],second.headers['Idempotency-Key']);
   assert.equal(second.headers['If-Match'],'"0"');
   assert.deepEqual(JSON.parse(second.body),{pluginId:'test-plugin',version:'1.0.0',artifactDigest:'sha256:'+'a'.repeat(64)});
   await settle(page,b,201,plugin('REGISTERED'));
   await finishLoad(page,'1.0.0','REGISTERED');
   await click(row(page),'卸载');
   await dismiss(page);
   assert.equal(await page.evaluate(()=>window.fixture.pending.some(x=>x.url.endsWith(':uninstall'))),false);
 });
 await run('late_package_preview_never_replaces_another_file_or_closed_dialog',async page=>{
   await click(page,'安装插件');
   const first=await upload(page,'first.jar');
   const second=await upload(page,'next.jar',2);
   await settle(page,second,200,{...preview,displayName:'待审核',publisher:null,artifactDigest:null});
   await settle(page,first,200,preview);
   await dialog(page).getByText('待审核',{exact:true}).waitFor();
   assert.equal(await submit(page).isDisabled(),true);
   assert.equal(await dialog(page).getByText('测试插件',{exact:true}).count(),0);
   await settle(page,await upload(page),200,preview);
   assert.equal(await submit(page).isEnabled(),true);
   const last=await upload(page,'old.jar');
   assert.equal(await submit(page).isDisabled(),true);
   await dismiss(page);
   await click(page,'安装插件');
   await settle(page,last,200,preview);
   assert.equal(await submit(page).isDisabled(),true);
   assert.equal(await dialog(page).getByText('测试插件',{exact:true}).count(),0);
   assert.equal(await page.evaluate(()=>window.fixture.pending.some(x=>x.method==='post'&&x.url==='/api/v1/platform/plugins')),false);
 });
 await run('package_validation_reselection_and_mobile_layout',async page=>{
   await page.setViewportSize({width:320,height:680});
   await click(page,'安装插件');
   await dialog(page).locator('input[type=file]').setInputFiles({name:'invalid.zip',mimeType:'application/zip',buffer:Buffer.from('bad')});
   await dialog(page).getByRole('alert').first().waitFor();
   assert.equal(await submit(page).isDisabled(),true);
   await settle(page,await upload(page),400);
   await dialog(page).getByText(/无法解析插件包/).waitFor();
   assert.equal(await submit(page).isDisabled(),true);
   await settle(page,await upload(page),200,{...preview,installedVersion:'2.0.0'});
   await dialog(page).getByText(/已安装 2.0.0/).waitFor();
   assert.equal(await submit(page).isDisabled(),true);
   await settle(page,await upload(page,'long'.repeat(40)+'.jar'),200,{...preview,displayName:'a'.repeat(200)});
   await dialog(page).locator('summary').click();
   assert.equal(await dialog(page).evaluate(el=>el.scrollWidth<=el.clientWidth&&el.scrollHeight<=el.clientHeight+1),true);
   assert.equal(await submit(page).isEnabled(),true);
 });
 await run('upload_revoked_keeps_independent_operations',async page=>{
   await page.evaluate(()=>window.dispatchEvent(new Event('focus')));
   await authorize(page,['plugins.inspect']);
   await finishLoad(page);
   assert.equal(await page.getByRole('button',{name:'安装插件'}).count(),0);
   await row(page).getByRole('button',{name:'停用'}).waitFor();
 });
 await run('diagnostic_redelivers_committed_audit_with_current_revision',async page=>{
   const summary={...plugin(),problems:[],publisher:'Publisher',domain:'TENANT',menus:[],endpoints:[]};
   const id=await inspect(page);
   await settle(page,id,200,{...summary,businessAudit:{status:'PENDING',committed:2,pending:1}});
   await dialog(page).getByText('待投递审计').waitFor();
   await click(dialog(page),'重试投递');
   const [retry]=await pending(page,platform+'/echo-demo:retry-audit','post');
   assert.equal(await page.evaluate(id=>window.fixture.pending.find(x=>x.id===id).headers['If-Match'],retry),'"1"');
   const done={status:'READY',committed:2,pending:0};
   await settle(page,retry,200,done);
   const [again]=await pending(page,diagnostic);
   await settle(page,again,200,{...summary,businessAudit:done});
   await dialog(page).getByText('重试投递').waitFor({state:'hidden'});
 });
 await run('upgrade_uses_current_preflight_and_ignores_old_response_after_switch',async page=>{
   await click(page,'刷新');
   const [refresh]=await pending(page,platform);
   await settle(page,refresh,200,{...list('DISABLED'),items:[{...plugin('DISABLED'),dataResources:['asset']}]});
   await click(row(page),'切换版本');
   const url=platform+'/echo-demo:preflight';
   const [first]=await pending(page,url,'post');
   assert.ok(await dialog(page).getByRole('button',{name:'升级',exact:true}).isDisabled());
   const select=dialog(page).getByLabel('目标版本');
   await select.selectOption('sha256:0');
   await settle(page,first,200,{version:'2.0.0',revision:1,planDigest:'stale',tables:['wrong.asset'],steps:[]});
   assert.equal(await page.getByText('wrong.asset',{exact:true}).count(),0);
   await select.selectOption('sha256:2');
   const [next]=await pending(page,url,'post');
   await settle(page,next,200,{version:'2.0.0',revision:1,bindingRevision:3,mode:'TABLE_PREFIX',
     planDigest:'a'.repeat(64),tables:['main.demo_asset'],steps:[
       {kind:'ADD_COLUMN',table:'main.demo_asset',column:'category',type:'VARCHAR(40)',rows:0},
       {kind:'BACKFILL',table:'main.demo_asset',column:'category',type:'VARCHAR(40)',rows:2}]});
   await dialog(page).getByText('main.demo_asset',{exact:true}).waitFor();
   await dialog(page).getByText(/回填空值行数/).waitFor();
   await click(dialog(page),'升级');
   const [id]=await pending(page,platform+'/echo-demo:upgrade','post');
   const call=await page.evaluate(id=>window.fixture.pending.find(x=>x.id===id),id);
   assert.deepEqual(JSON.parse(call.body),{version:'2.0.0',artifactDigest:'sha256:2',planDigest:'a'.repeat(64)});
   await settle(page,id,200,plugin('DISABLED','2.0.0'));
   await finishLoad(page,'2.0.0','DISABLED');
 });
 await run('rollback_and_uninstall_with_revision',async page=>{
   assert.equal(await row(page).getByRole('button',{name:'卸载'}).isDisabled(),true);
   await click(page,'刷新');
   await finishLoad(page,'1.0.0','DISABLED');
   await click(row(page),'切换版本');
   await dialog(page).getByLabel('目标版本').selectOption('sha256:0');
   await click(dialog(page),'回退');
   const [id]=await pending(page,platform+'/echo-demo:upgrade','post');
   const call=await page.evaluate(id=>window.fixture.pending.find(x=>x.id===id),id);
   assert.deepEqual(JSON.parse(call.body),{version:'0.9.0',artifactDigest:'sha256:0'});
   await settle(page,id,200,plugin('DISABLED','0.9.0'));
   await finishLoad(page,'0.9.0','DISABLED');
   await click(row(page),'卸载');
   await click(dialog(page),'卸载');
   const [removal]=await pending(page,platform+'/echo-demo:uninstall','post');
   assert.equal(await page.evaluate(id=>window.fixture.pending.find(x=>x.id===id).headers['If-Match'],removal),'"1"');
   await settle(page,removal,200,plugin('UNINSTALLED'));
   const [last]=await pending(page,platform);
   await settle(page,last,200,{items:[],catalog,revision:0});
   await page.getByText('暂无已安装的插件').waitFor();
 });
 await run('readonly_actions_after_refocus',async page=>{
   await page.evaluate(()=>window.dispatchEvent(new Event('focus')));
   await authorize(page,['plugins.register','plugins.enable','plugins.disable','plugins.upgrade','plugins.uninstall']);
   await finishLoad(page,'1.2.0','DISABLED');
   await row(page).getByText('1.2.0',{exact:true}).waitFor();
   assert.equal(await row(page).getByRole('button').count(),1);
   assert.equal(await page.getByRole('button',{name:'安装插件'}).count(),0);
   await click(page,'操作记录');
   const [history]=await pending(page,platform+'/operations');
   await settle(page,history,200,{items:[{pluginId:'demo',action:'ROLLBACK',version:'1.0.0',revision:8,actor:'test',createdAt:'2026-12-28T00:00:00Z',requestId:'test'}],total:1});
   await dialog(page).getByText('回退',{exact:true}).waitFor();
 });
 await run('runtime_disabled_and_long_names_fit_on_mobile',async page=>{
   await page.setViewportSize({width:320,height:690});
   await click(page,'刷新');
   const [id]=await pending(page,platform);
   await settle(page,id,200,{items:[{...plugin('DISABLED'),displayName:'长名称'.repeat(60),version:'1.0.0.'+'Q'.repeat(30)}],
     catalog:{...catalog,runtimeStatus:'DISABLED',approved:[]}});
   await page.getByText('插件运行时未开启').waitFor();
   assert.equal(await page.getByRole('button',{name:'安装插件'}).isDisabled(),true);
   assert.equal(await row(page).getByRole('button',{name:'启用'}).isDisabled(),true);
   assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true);
   const controls=await page.locator('header button').evaluateAll(buttons=>buttons.map(button=>button.getBoundingClientRect().y));
   assert.equal(new Set(controls).size,1);
 });
 await run('release_properties_survive_stop_and_history_never_borrows_live_state',async page=>{
   const digest='sha256:'+'c'.repeat(64);
   const release={
     publisher:'Publisher',domain:'TENANT',featureName:'summer-plugin-echo-demo',
     mainBundle:{symbolicName:'example.echo',version:'1.0.0'},spiRange:'[1,2)',uiSdkRange:'[1,2)',
     dependencies:[{symbolicName:'shared.library',version:'1.5.0',sharedFeature:'summer-shared-lib'}],
     menuCount:1,endpointCount:1,
   };
   const releases={[digest]:release};
   await click(page,'刷新');
   const [id]=await pending(page,platform);
   await settle(page,id,200,{items:[{...plugin('DISABLED'),artifactDigest:digest}],catalog:{...catalog,releases}});
   await page.getByPlaceholder(/搜索插件/).fill('EXAMPLE.ECHO');
   await row(page).getByText('Publisher').waitFor();
   const info=await inspect(page);
   await settle(page,info,200,{...plugin('DISABLED'),problems:[],publisher:'Publisher',domain:'TENANT',
     diagnostic:'Plugin disabled',menus:['plugins/echo-demo/demo'],endpoints:[]});
   await dialog(page).getByText('当前节点未装载').waitFor();
   await dialog(page).getByText('shared.library',{exact:false}).waitFor();
   assert.equal(await dialog(page).getByText('Bundle ID',{exact:true}).count(),0);
   await dismiss(page);
   await click(page,'操作记录');
   const [history]=await pending(page,platform+'/operations');
   await settle(page,history,200,{items:[{pluginId:'echo-demo',action:'UNINSTALL',status:'UNINSTALLED',
     version:'1.0.0',revision:2,actor:'test',createdAt:'2026-12-28T00:00:00Z',requestId:'check',artifactDigest:digest}],total:1,releases});
   await dialog(page).getByRole('button',{name:/版本详情.*echo-demo/}).click();
   await dialog(page).getByText('已卸载',{exact:true}).waitFor();
   await dialog(page).getByText('example.echo',{exact:true}).waitFor();
   await dialog(page).getByText('check',{exact:true}).waitFor();
   assert.equal(await dialog(page).getByText('Bundle ID',{exact:true}).count(),0);
   await page.setViewportSize({width:320,height:720});
   assert.equal(await dialog(page).evaluate(el=>el.scrollWidth<=el.clientWidth),true);
 });
}catch(error){result.setupErrorType=error.name;result.counts.errors++;}
finally{if(owned)result.shutdown=await closeBrowser(owned);if(server){server.closeAllConnections();await new Promise(done=>server.close(done));}flush();if(result.setupErrorType)result.counts.errors++;writeFileSync(resolve(output,'result.json'),JSON.stringify(result,null,2));}
process.exitCode=result.counts.failures||result.counts.errors||result.pageErrors?1:0;
