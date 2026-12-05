import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { createServer } from 'node:http';
import { once } from 'node:events';
import { fileURLToPath } from 'node:url';
import { dirname, resolve } from 'node:path';
import { attachWebSocketEcho, verifyWebSocketProxy } from './websocket-proxy-probe.mjs';

const ui = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const nginxImage = process.env.SUMMER_PROXY_TEST_NGINX_IMAGE;
const platform = process.env.SUMMER_PROXY_TEST_PLATFORM;
const serverName = nginxImage ? 'NGINX' : 'Caddy';
const backendRequests = [];
const backend = createServer(async (request, response) => {
  backendRequests.push(`${request.method} ${request.url}`);
  response.setHeader('Content-Type', 'application/json');
  if (request.url === '/api/image-proxy-probe') {
    let bytes = 0;
    for await (const chunk of request) bytes += chunk.length;
    response.end(JSON.stringify({
      bytes,
      host: request.headers['x-forwarded-host'],
      proto: request.headers['x-forwarded-proto'],
      forwarded: request.headers.forwarded,
    }));
    return;
  }
  response.end(JSON.stringify({ method: request.method, url: request.url }));
});
const echo = attachWebSocketEcho(backend);
backend.listen(0, '0.0.0.0');
await once(backend, 'listening');
const backendPort = backend.address().port;

async function availablePort() {
  const server = createServer();
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  const port = server.address().port;
  await new Promise((resolve) => server.close(resolve));
  return port;
}

const publicPort = await availablePort();
const origin = `http://127.0.0.1:${publicPort}`;
let containerId;
try {
  const target = `host.docker.internal:${backendPort}`;
  const imageArgs = nginxImage
    ? ['-p', `127.0.0.1:${publicPort}:80`,
       '-e', `SUMMER_BACKEND_UPSTREAM=${target}`, '-e', 'SUMMER_PUBLIC_SCHEME=https', nginxImage]
    : ['-p', `127.0.0.1:${publicPort}:8193`,
       '-v', `${resolve(ui, 'deploy', 'Caddyfile')}:/etc/caddy/Caddyfile:ro`,
       '-v', `${process.env.SUMMER_PROXY_TEST_DIST || resolve(ui, 'dist')}:/srv/summer-ui:ro`,
       '-e', 'SUMMER_PUBLIC_HOST=:8193', '-e', 'SUMMER_UI_DIST=/srv/summer-ui',
       '-e', `SUMMER_BACKEND_ORIGIN=http://${target}`, 'caddy:2'];
  containerId = execFileSync('docker', [
    'run', '-d',
    ...(platform ? ['--platform', platform] : []),
    ...(process.platform === 'linux' ? ['--add-host', 'host.docker.internal:host-gateway'] : []),
    ...imageArgs,
  ], { encoding: 'utf8' }).trim();

  let ready = false;
  for (let i = 0; i < 100; i++) {
    try {
      const response = await fetch(`${origin}/login`);
      if (response.ok) {
        ready = true;
        break;
      }
    } catch {
      await new Promise((resolve) => setTimeout(resolve, 100));
    }
  }
  assert.ok(ready, 'production proxy must start');

  for (const path of [
    '/login', '/login?twoStep=required', '/login-logs', '/oauth2/callback?code=probe', '/customer/page/create',
    '/customer/detail/probe', '/dashboard/workplace', '/apps-example',
  ]) {
    const response = await fetch(`${origin}${path}`);
    assert.equal(response.status, 200, path);
    assert.match(await response.text(), /<div id="root">/, path);
  }
  assert.deepEqual(backendRequests, []);
  for (const [method, path] of [
    ['POST', '/login'],
    ['GET', '/login/two-step'],
    ['POST', '/login/two-step/email'],
    ['POST', '/login/two-step/cancel'],
    ['GET', '/api/customers'],
    ['GET', '/apps'],
    ['GET', '/apps/inventory/orders?status=open'],
    ['GET', '/oauth2/authorize?client_id=probe'],
    ['POST', '/oauth2/token'],
    ['GET', '/.well-known/openid-configuration'],
    ['GET', '/connect/logout'],
    ['GET', '/csrf'],
    ['GET', '/internal/v1/diagnostics/redis'],
    ['GET', '/public/dictionaries/customer-segment'],
    ['GET', '/rathole-agent/v1/config'],
  ]) {
    const response = await fetch(`${origin}${path}`, { method });
    assert.equal(response.status, 200, `${method} ${path}`);
    assert.deepEqual(await response.json(), { method, url: path });
  }
  assert.equal(backendRequests.length, 15);
  if (nginxImage) {
    const index = await fetch(`${origin}/login`).then((response) => response.text());
    const script = index.match(/\bsrc="(\/assets\/[^" ]+\.js)"/);
    assert.ok(script, 'the packaged index must reference a built script');
    const asset = await fetch(`${origin}${script[1]}`);
    assert.equal(asset.status, 200);
    assert.match(asset.headers.get('content-type'), /javascript/);
    await asset.arrayBuffer();

    const body = 'a'.repeat(2 * 1024 * 1024);
    const response = await fetch(`${origin}/api/image-proxy-probe`, {
      method: 'POST',
      headers: { Forwarded: 'proto=http;host=wrong.example' },
      body,
    });
    assert.equal(response.status, 200);
    assert.deepEqual(await response.json(), { bytes: body.length, host: new URL(origin).host, proto: 'https' });
  }
  await verifyWebSocketProxy(origin, echo.upgrades);
  console.log(`Production ${serverName} proxy passed (HTTP routes, 1 WebSocket upgrade, 2 echoes)`);
} finally {
  if (containerId) execFileSync('docker', ['rm', '-f', containerId], { stdio: 'ignore' });
  await echo.close();
  backend.closeAllConnections();
  await new Promise((resolve) => backend.close(resolve));
  if (containerId) assert.equal(execFileSync('docker', ['ps', '-aq', '--filter', `id=${containerId}`], { encoding: 'utf8' }).trim(), '', 'temporary proxy container must be removed');
  console.log(`Production proxy cleanup: container removed=${Boolean(containerId)}, backend listening=${backend.listening}`);
}
