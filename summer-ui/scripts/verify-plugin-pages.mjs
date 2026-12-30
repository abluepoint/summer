// Isolated UI regressions, independent of the real tenant acceptance.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { build } from 'esbuild';
import { chromium } from 'playwright-core';

const root = fileURLToPath(new URL('../', import.meta.url));
const entry = `
import React from 'react';
import ReactDOM from 'react-dom';
import { MemoryRouter } from 'react-router-dom';
import axios from 'axios';
import PluginPageHost from './src/menu/PluginPageHost';
const code = "window.executions++;export function createPage({ React }){return function Page({api}){return React.createElement('button',{onClick:()=>api.call('echo')},'Echo')}}";
const css = '[data-plugin="demo"] button { color: rgb(1, 2, 3) }';
const bytes = text => new TextEncoder().encode(text).buffer;
async function digest(text) {
  const hash = await crypto.subtle.digest('SHA-256', bytes(text));
  return Array.from(new Uint8Array(hash), n => n.toString(16).padStart(2, '0')).join('');
}
window.executions = 0;
window.calls = [];
window.version = 1;
window.mount = async (mode, example) => {
  const script = example?.code || code, sheet = example?.css || css;
  const pluginPage = {domain:'TENANT',pluginId:example?.id || 'demo',pageId:example?.page || 'page',revision:3,installId:'test',
    moduleDigest:await digest(script),styleDigest:await digest(sheet),endpoints:example?.endpoints || {echo:{path:'/echo',method:'GET'}}};
  const path = '/plugins/' + pluginPage.pluginId + '/' + pluginPage.pageId;
  window.items = [{path, enabled:true,pageEligible:true,pluginPage}];
  let assets=[],linked=false;
  axios.defaults.adapter = async config => {
    window.calls.push([config.url,config.headers,config.method,config.params,config.data]);
    if (mode==='assets' && config.url.includes('/assets/')) {
      if (window.denied) return {status:403,config,headers:{},
        data:{code:20001,data:{error:{violations:window.denied==='scope'
          ? [{field:'scope',message:'enterprise.plugins.write'}] : []}}}};
      if (config.url.endsWith('/assets/settings')) return {status:200,config,headers:{},
        data:{code:10000,data:{categories:[{value:'desk',label:'桌椅'}],maxLength:window.limit || 8}}};
      if (config.url.endsWith('/detail'))
        return {status:200,config,headers:{},data:{code:10000,data:{...assets[0],owner_id:'alice',department_id:'sales'}}};
      if (config.url.includes('/attachments')) {
        const ref={id:'ref-1',name:'probe.txt',size:4};
        let data=ref;
        if (config.url.endsWith('/link')) linked=true;
        if (config.method==='delete') { linked=false; data={deleted:true}; }
        if (config.method==='get') data=config.url.endsWith('/attachments') ? (linked?[ref]:[]) :
          {reference:ref,content:'dGVzdA=='};
        return {status:200,config,headers:{},data:{code:10000,data}};
      }
      if (config.method==='post' && window.loseReply) {
        window.loseReply=false;
        throw Object.assign(new Error('Disconnected'),{ isAxiosError:true });
      }
      if(config.method==='post') assets=[{id:'item-1',version:1,...JSON.parse(config.data)}];
      if(config.method==='put') assets=[{...assets[0],name:JSON.parse(config.data).name,version:2}];
      if(config.method==='delete') assets=[];
      const result = example.scoped ? {items:assets,total:assets.length,page:0,size:10} : assets;
      return {status:200,data:{code:10000,data:config.method==='get'?result:{changed:true}},config,headers:{}};
    }
    if (example && config.url.includes('/greetings/')) {
      const message = config.method === 'get' ? '你好，Summer！' : 'Hello, Summer!';
      return {status:200,data:{code:10000,data:{message}},config,headers:{}};
    }
    if (config.url.endsWith('/echo')) return {status:200,data:{code:10000,data:{}},config,headers:{}};
    const style = config.url.endsWith('/style');
    if (mode==='delayed' && style) await new Promise(resolve => window.finish = resolve);
    const text = style ? sheet : script;
    return {status:200,data:bytes(mode===(style?'style':'module') ? text+' ' : text),
      headers:{'content-type':style?'text/css':'text/javascript'},config};
  };
  ReactDOM.render(<MemoryRouter initialEntries={[path]}><PluginPageHost/></MemoryRouter>,document.getElementById('root'));
};
window.stopPage = () => ReactDOM.unmountComponentAtNode(document.getElementById('root'));
`;
const compiled = await build({
  stdin: { contents: entry, resolveDir: root, loader: 'tsx' },
  bundle: true, write: false, format: 'iife', target: 'es2020',
  define: { 'process.env.NODE_ENV': '"test"' },
  plugins: [{
    name: 'fixture-context',
    setup(b) {
      b.onResolve({filter: /^(\.\/access|@\/hooks\/useActiveEnterprise)$/}, args =>
        ({path: args.path,namespace:'fixture'}));
      b.onLoad({filter: /.*/, namespace:'fixture'}, () => ({
        contents: `export function useMenuItems(){return window.items}
          export default function useActiveEnterprise(){return {tenantId:'selected',contextVersion:window.version}}
          export const activeEnterpriseSelection = {getSnapshot:useActiveEnterprise};`,
      }));
      b.onResolve({filter: /^@\/utils\/apiRequest$/}, () => ({path:root+'src/utils/apiRequest.ts'}));
    },
  }],
});

await test('plugin page host', async t => {
  const browser = await chromium.launch({headless:true,channel:'chrome'});
  try {
    await t.test('controlled details and attachments use host transfers, clear on denial and keep reference identities', async () => {
      const page = await browser.newPage();
      try {
        page.setDefaultTimeout(6500);
        const read = path => readFileSync(new URL('../../docs/guides/examples/plugin-data/src/'+path,import.meta.url),'utf8');
        await page.route('https://summer.test/', route =>
          route.fulfill({contentType:'text/html',body:'<div id="root"></div>'}));
        await page.goto('https://summer.test/');
        await page.addScriptTag({content:compiled.outputFiles[0].text});
        const files='/assets/{id}/attachments';
        await page.evaluate(example=>window.mount('assets',example),{
          id:'plugin-data',page:'inventory',scoped:true,code:read('extended/resources/ui/inventory.mjs'),
          css:read('main/resources/ui/inventory.css'),
          endpoints:{settings:{method:'GET',path:'/assets/settings'},list:{method:'GET',path:'/assets/list'},
            create:{method:'POST',path:'/assets/create',idempotent:true},
            detail:{method:'GET',path:'/assets/{id}/detail'},
            uploadAttachment:{method:'POST',path:files+'/upload',fileAction:'UPLOAD',idempotent:true},
            linkAttachment:{method:'POST',path:files+'/{reference}/link',fileAction:'LINK'},
            listAttachments:{method:'GET',path:files,fileAction:'LIST'},
            downloadAttachment:{method:'GET',path:files+'/{reference}',fileAction:'DOWNLOAD'},
            deleteAttachment:{method:'DELETE',path:files+'/{reference}',fileAction:'DELETE'}},
        });
        const btn=name=>page.getByRole('button',{name,exact:true});
        await page.getByLabel('资产名称').fill('chair');
        await page.getByLabel('资产分类').selectOption('desk');
        await btn('新增').click();
        await btn('详情').click();
        await page.getByText('资产 ID item-1').waitFor();
        await btn('附件').click();
        await page.getByLabel('选择附件').setInputFiles({name:'probe.txt',mimeType:'text/plain',buffer:Buffer.from('test')});
        await btn('上传附件').click();
        await btn('关联到资产').click();
        await page.getByText('probe.txt',{exact:true}).first().waitFor();
        const upload=await page.evaluate(()=>window.calls.find(x=>x[0].endsWith('/attachments/upload')));
        assert.ok(upload[1]['Idempotency-Key']);
        assert.deepEqual(JSON.parse(upload[4]),{name:'probe.txt',content:'dGVzdA=='});
        const [download] = await Promise.all([page.waitForEvent('download'),btn('下载').click()]);
        assert.equal(download.suggestedFilename(),'probe.txt');
        assert.deepEqual(readFileSync(await download.path()),Buffer.from('test'));
        await page.evaluate(()=>window.denied='role');
        await btn('下载').click();
        await page.getByText('附件操作未获授权。',{exact:true}).waitFor();
        assert.equal(await btn('下载').count(),0);
        await page.evaluate(()=>window.denied=false);
        await btn('刷新附件').click();
        page.once('dialog',d=>d.accept());
        await btn('删除附件').click();
        await page.getByText('暂无附件',{exact:true}).waitFor();
        await page.evaluate(()=>window.stopPage());
      } finally {await page.close();}
    });
    await t.test('scoped asset retries retain the key only until the first successful response', async () => {
      const page = await browser.newPage();
      try {
        page.setDefaultTimeout(7000);
        const read = path => readFileSync(new URL('../../docs/guides/examples/plugin-data/src/'+path,import.meta.url),'utf8');
        await page.route('https://summer.test/', route =>
          route.fulfill({contentType:'text/html',body:'<div id="root"></div>'}));
        await page.goto('https://summer.test/');
        await page.addScriptTag({content:compiled.outputFiles[0].text});
        await page.evaluate(example=>window.mount('assets',example),{
          id:'plugin-data',page:'inventory',scoped:true,code:read('scoped/resources/ui/inventory.mjs'),
          css:read('main/resources/ui/inventory.css'),
          endpoints:{settings:{method:'GET',path:'/assets/settings'},list:{method:'GET',path:'/assets/list'},
            create:{method:'POST',path:'/assets/create',idempotent:true}},
        });
        const name=page.getByLabel('资产名称'),add=page.getByRole('button',{name:'新增',exact:true});
        await name.fill('chair');
        await page.getByLabel('资产分类').selectOption('desk');
        await page.evaluate(()=>window.loseReply=true);
        await add.click();
        await page.getByText(/操作未完成/).waitFor();
        const keys=()=>page.evaluate(()=>window.calls.filter(c=>c[2]==='post').map(c=>c[1]['Idempotency-Key']));
        assert.equal((await keys()).length,1);
        await add.click();
        await page.getByText('chair',{exact:true}).waitFor();
        await name.fill('chair');await add.click();
        await page.waitForFunction(()=>window.calls.filter(c=>c[2]==='post').length===3);
        const [a,b,c]=await keys();
        assert.ok(a);assert.equal(a,b);assert.notEqual(b,c);
        const list=await page.evaluate(()=>window.calls.find(c=>c[0].endsWith('/assets/list')));
        assert.deepEqual(list[3],{page:0,size:10});
        assert.ok(!list[1]['Idempotency-Key']);
        await page.evaluate(()=>window.stopPage());
      } finally { await page.close(); }
    });
    await t.test('asset options track current publications and discard data on revocation', async () => {
      const page = await browser.newPage();
      try {
        page.setDefaultTimeout(6000);
        const read = path => readFileSync(new URL('../../docs/guides/examples/plugin-data/src/'+path,import.meta.url),'utf8');
        await page.route('https://summer.test/', route =>
          route.fulfill({contentType:'text/html',body:'<div id="root"></div>'}));
        await page.goto('https://summer.test/');
        await page.addScriptTag({content:compiled.outputFiles[0].text});
        await page.evaluate(example=>window.mount('assets', example),{
          id:'plugin-data',page:'inventory',code:read('configured/resources/ui/inventory.mjs'),
          css:read('main/resources/ui/inventory.css'),
          endpoints:{settings:{method:'GET',path:'/assets/settings'},list:{method:'GET',path:'/assets/list'},
            create:{method:'POST',path:'/assets/create'}},
        });
        const name=page.getByLabel('资产名称'),category=page.getByLabel('资产分类');
        const button=name=>page.getByRole('button',{name,exact:true});
        await name.fill('desk');
        assert.equal(await button('新增').isEnabled(),false);
        await category.selectOption({label:'桌椅'});
        assert.equal(await name.getAttribute('maxlength'),'8');
        await button('新增').click();
        await page.getByText('desk',{exact:true}).waitFor();
        const body = await page.evaluate(()=>window.calls.find(call=>call[2]==='post')[4]);
        assert.deepEqual(JSON.parse(body),{name:'desk',category:'desk'});
        await page.evaluate(()=>window.limit=5);
        await button('刷新').click();
        await page.getByPlaceholder('最多 5 个字符').waitFor();
        await name.fill('chair');await category.selectOption('desk');
        await page.evaluate(()=>window.denied='scope');
        await button('新增').click();
        await page.getByText(/当前登录令牌缺少授权范围 enterprise.plugins.write/).waitFor();
        await name.waitFor({state:'hidden'});
        assert.equal(await page.getByText('desk',{exact:true}).count(),0);
        await page.evaluate(()=>window.denied='role');
        await button('刷新').click();
        await page.getByText(/插件接口访问被拒绝/).waitFor();
        assert.equal(await category.count(),0);
        await page.evaluate(()=>window.stopPage());
      } finally { await page.close(); }
    });
    await t.test('data plugin uses the host for list, create, rename and versioned delete', async () => {
      const page = await browser.newPage();
      try {
        page.setDefaultTimeout(5000);
        const read = name => readFileSync(new URL('../../docs/guides/examples/plugin-data/src/main/resources/ui/' + name, import.meta.url),'utf8');
        await page.route('https://summer.test/', route =>
          route.fulfill({contentType:'text/html',body:'<div id="root"></div>'}));
        await page.goto('https://summer.test/');
        await page.addScriptTag({content:compiled.outputFiles[0].text});
        await page.evaluate(example=>window.mount('assets', example),{
          id:'plugin-data',page:'inventory',code:read('inventory.mjs'),css:read('inventory.css'),
          endpoints:{list:{method:'GET',path:'/assets/list'},create:{method:'POST',path:'/assets/create'},
            rename:{method:'PUT',path:'/assets/{id}'},remove:{method:'DELETE',path:'/assets/{id}'}},
        });
        const input=page.getByLabel('资产名称');
        const click=name=>page.getByRole('button',{name,exact:true}).click();
        await input.fill('desk');
        await click('新增');
        await page.getByText('desk',{exact:true}).waitFor();
        await click('改名');
        await input.fill('new desk');
        await click('保存');
        await page.getByText('new desk',{exact:true}).waitFor();
        page.once('dialog',d=>d.accept());
        await click('删除');
        await page.getByText('new desk',{exact:true}).waitFor({state:'hidden'});
        const calls=await page.evaluate(()=>window.calls.filter(c=>c[0].includes('/assets/')));
        assert.deepEqual(calls.map(c=>c[2]),['get','post','get','put','get','delete','get']);
        assert.equal(calls[3][0],'/api/v1/enterprises/selected/plugins/plugin-data/assets/item-1');
        assert.deepEqual(JSON.parse(calls[3][4]),{name:'new desk',version:1});
        assert.deepEqual(calls[5][3],{version:2});
        assert.equal(calls[5][1]['X-Tenant-Id'],'selected');
        await page.evaluate(()=>window.stopPage());
      } finally { await page.close(); }
    });
    await t.test('Spring example sends query, path and body using the declared operation IDs', async () => {
      const page = await browser.newPage();
      try {
        page.setDefaultTimeout(5000);
        const read = name => readFileSync(new URL('../../docs/guides/examples/hello-spring/src/main/resources/ui/' + name, import.meta.url), 'utf8');
        await page.route('https://summer.test/', route =>
          route.fulfill({contentType:'text/html',body:'<div id="root"></div>'}));
        await page.goto('https://summer.test/');
        await page.addScriptTag({content:compiled.outputFiles[0].text});
        await page.evaluate(example => window.mount('spring', example), {
          id:'hello-spring',page:'greeting',code:read('greeting.mjs'),css:read('greeting.css'),
          endpoints:{greet:{method:'GET',path:'/greetings/hello'},translate:{method:'POST',path:'/greetings/{language}'}},
        });
        await page.getByRole('button',{name:'中文问候'}).click();
        await page.getByText('你好，Summer！').waitFor();
        await page.getByRole('button',{name:'英文问候'}).click();
        await page.getByText('Hello, Summer!').waitFor();
        const [get,post] = await page.evaluate(() => window.calls.slice(2));
        assert.equal(get[0], '/api/v1/enterprises/selected/plugins/hello-spring/greetings/hello');
        assert.deepEqual(get[3], {name:'Summer'});
        assert.equal(post[0], '/api/v1/enterprises/selected/plugins/hello-spring/greetings/en');
        assert.equal(post[2], 'post');
        assert.deepEqual(JSON.parse(post[4]), {name:'Summer'});
        assert.equal(post[1]['X-Plugin-Install-Id'], 'test');
        await page.evaluate(() => window.stopPage());
        await page.waitForFunction(() => !document.querySelector('link[href^="blob:"]'));
      } finally { await page.close(); }
    });
    for (const mode of ['module', 'style', 'delayed', 'valid']) {
      await t.test(mode, async () => {
        const page = await browser.newPage();
        try {
          page.setDefaultTimeout(5000);
          await page.route('https://summer.test/', route =>
            route.fulfill({contentType:'text/html',body:'<div id="root"></div>'}));
          await page.goto('https://summer.test/');
          await page.addScriptTag({content:compiled.outputFiles[0].text});
          await page.evaluate(mode => window.mount(mode), mode);
          if (mode === 'valid') {
            const button = page.getByRole('button',{name:'Echo'});
            await button.click();
            const calls = await page.evaluate(() => window.calls);
            assert.equal(calls[2][0], '/api/v1/enterprises/selected/plugins/demo/echo');
            assert.equal(calls[2][1]['X-Plugin-Revision'], '3');
            assert.equal(calls[2][1]['X-Plugin-Install-Id'], 'test');
            assert.equal(await button.evaluate(el => getComputedStyle(el).color),'rgb(1, 2, 3)');
            await page.evaluate(() => window.stopPage());
          } else if (mode === 'delayed') {
            await page.waitForFunction(() => window.finish);
            await page.evaluate(() => { window.version++; window.finish(); });
            await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))));
          } else {
            await page.getByText(/插件页面加载失败/).waitFor();
          }
          await page.waitForFunction(() => !document.querySelector('link[href^="blob:"]'));
          assert.equal(await page.evaluate(() => window.executions), mode === 'valid' ? 1 : 0);
        } finally { await page.close(); }
      });
    }
  } finally { await browser.close(); }
});
