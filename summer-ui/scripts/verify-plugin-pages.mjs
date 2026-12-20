// Isolated UI regressions, independent of the real tenant acceptance.
import assert from 'node:assert/strict';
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
window.mount = async mode => {
  const pluginPage = {domain:'TENANT',pluginId:'demo',pageId:'page',revision:3,installId:'test',
    moduleDigest:await digest(code),styleDigest:await digest(css),endpoints:{echo:{path:'/echo',method:'GET'}}};
  window.items = [{path:'/plugins/demo/page', enabled:true,pageEligible:true,pluginPage}];
  axios.defaults.adapter = async config => {
    window.calls.push([config.url,config.headers]);
    if (config.url.endsWith('/echo')) return {status:200,data:{code:10000,data:{}},config,headers:{}};
    const style = config.url.endsWith('/style');
    if (mode==='delayed' && style) await new Promise(resolve => window.finish = resolve);
    const text = style ? css : code;
    return {status:200,data:bytes(mode===(style?'style':'module') ? text+' ' : text),
      headers:{'content-type':style?'text/css':'text/javascript'},config};
  };
  ReactDOM.render(<MemoryRouter initialEntries={['/plugins/demo/page']}><PluginPageHost/></MemoryRouter>,document.getElementById('root'));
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
