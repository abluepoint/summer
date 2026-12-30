import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';
import { webcrypto } from 'node:crypto';
import ts from 'typescript';

const api = fs.readFileSync(new URL('../src/pages/plugins/api.ts', import.meta.url), 'utf8');
const page = fs.readFileSync(new URL('../src/pages/plugins/index.tsx', import.meta.url), 'utf8');
const routes = fs.readFileSync(new URL('../src/routes.ts', import.meta.url), 'utf8');
assert.match(api, /platform\/plugins/);
assert.match(api, /:enable/);
assert.doesNotMatch(api + page, /:upgrade|:preflight|plugins\.(upgrade|preflight)|approved|trusted/);
assert.match(api, /:uninstall/);
assert.match(api, /source: 'OSGI'/);
assert.doesNotMatch(api + page + routes, /customer-insights|BUILTIN|readExample/);
assert.match(page, /compatible|INCOMPATIBLE|ENABLED/);
assert.match(page, /plugin.source === 'OSGI'/);
assert.match(routes, /key: 'plugins'/);
const calls = [];
const actions = {};
const compiled = ts.transpileModule(api, { compilerOptions: {
  module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2020,
} });
vm.runInNewContext(compiled.outputText, {
  exports: actions,
  crypto: webcrypto,
  require: (name) => {
    if (name === 'axios') return { default: { post: (...args) => calls.push(args) } };
    if (name === '@/utils/apiRequest') return { apiRequest: (action) => action() };
    throw new Error(name);
  },
});
const release = { version: '1.0.0', artifactDigest: 'sha256:fixture' };
actions.registerPlugin({ pluginId: 'echo-demo', ...release });
actions.enablePlugin('echo-demo', 7);
actions.disablePlugin('echo-demo', 8);
actions.uninstallPlugin('echo-demo', 10);
assert.deepEqual(calls.map(([url]) => url), [
  '/api/v1/platform/plugins',
  '/api/v1/platform/plugins/echo-demo:enable',
  '/api/v1/platform/plugins/echo-demo:disable',
  '/api/v1/platform/plugins/echo-demo:uninstall',
]);
assert.deepEqual(calls.map(([, , config]) => config.headers['If-Match']), ['"0"', '"7"', '"8"', '"10"']);
const keys = calls.map(([, , config]) => config.headers['Idempotency-Key']);
assert.equal(new Set(keys).size, calls.length);
assert.ok(keys.every(key => /^plugin-[a-f0-9]{32}$/.test(key)));
assert.deepEqual(calls[0][1], { pluginId: 'echo-demo', ...release });
actions.uninstallPlugin('echo-demo', 10, keys[3]);
assert.deepEqual(calls[4], calls[3]);
console.log('Plugin lifecycle URLs, revisions, idempotency keys and enterprise API contracts passed');
