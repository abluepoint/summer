import { readFile } from 'fs/promises';
import { resolve } from 'path';

// The login proxy strips the mount before forwarding. Keep direct development
// and the production build at /, including the shared Summer API and OAuth URLs.
export function forwardedDev(): import('vite').Plugin {
  return {
    name: 'summer-forwarded-dev',
    apply: 'serve',
    configureServer(server) {
      server.middlewares.use(async (req, res, next) => {
        const mount = req.headers['x-forwarded-prefix'];
        if (
          typeof mount !== 'string' ||
          !/^\/apps\/[a-z0-9][a-z0-9-]{0,63}$/.test(mount) ||
          req.method !== 'GET'
        )
          return next();

        const path = req.url?.split('?')[0];
        try {
          if (path === '/@vite/client') {
            // The HTTP proxy does not tunnel HMR. Keep Vite's CSS helpers
            // without opening a socket to the private development port.
            const client = await server.transformRequest('/@vite/client');
            if (!client) return next();
            res.setHeader('Content-Type', 'application/javascript');
            res.end('const WebSocket = EventTarget;\n' + client.code);
            return;
          }
          if (!req.headers.accept?.includes('text/html')) return next();

          const source = await readFile(
            resolve(server.config.root, 'index.html'),
            'utf8'
          );
          const html = await server.transformIndexHtml('/index.html', source);
          const imports = {};
          for (const key of [
            '/@vite/',
            '/@react-refresh',
            '/@id/',
            '/@fs/',
            '/src/',
            '/node_modules/',
          ]) {
            imports[key] = mount + key;
          }
          // Install the map before the React refresh preamble and module scripts.
          const map = JSON.stringify({ imports });
          res.setHeader('Content-Type', 'text/html; charset=utf-8');
          res.setHeader('Cache-Control', 'no-store');
          res.end(
            html
              .replace(/(src|href)="\/(?!\/)/g, `$1="${mount}/`)
              .replace(
                '<head>',
                `<head><meta name="summer-mount" content="${mount}"><script type="importmap">${map}</script>`
              )
          );
        } catch (error) {
          next(error);
        }
      });
    },
  };
}
