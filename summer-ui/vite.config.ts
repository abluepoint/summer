import { forwardedDev } from './dev/forwarded-dev';
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import svgrPlugin from '@arco-plugins/vite-plugin-svgr';
import vitePluginForArco from '@arco-plugins/vite-react';
import setting from './src/settings.json';

var backendOrigin =
  process.env.SUMMER_BACKEND_ORIGIN || 'http://127.0.0.1:8080';
var summerUiPort = Number(process.env.SUMMER_UI_PORT || 5173);

if (
  !Number.isInteger(summerUiPort) ||
  summerUiPort < 1 ||
  summerUiPort > 65535
) {
  throw new Error('SUMMER_UI_PORT must be an integer between 1 and 65535');
}

// https://vitejs.dev/config/
export default defineConfig({
  server: {
    host: '127.0.0.1',
    port: summerUiPort,
    strictPort: true,
    proxy: {
      '/api': backendOrigin,
      '^/apps(?:/|[?]|$)': backendOrigin,
      '/rathole-agent/v1/config': backendOrigin,
      '/public': backendOrigin,
      '/ws': {
        target: backendOrigin,
        ws: true,
      },
      '/oauth2': {
        target: backendOrigin,
        bypass: (request) => {
          if (
            request.method === 'GET' &&
            request.url?.startsWith('/oauth2/callback')
          ) {
            return '/index.html';
          }
        },
      },
      '/.well-known': backendOrigin,
      '^/connect(?:/|$)': backendOrigin,
      '/csrf': backendOrigin,
      '/internal': backendOrigin,
      '^/login(?:/|[?]|$)': {
        target: backendOrigin,
        bypass: (request) => {
          if (
            request.method === 'GET' &&
            request.url?.split('?')[0] === '/login'
          )
            return '/index.html';
        },
      },
    },
  },
  resolve: {
    alias: [{ find: '@', replacement: '/src' }],
  },
  plugins: [
    forwardedDev(),
    react(),
    svgrPlugin({
      svgrOptions: {},
    }),
    vitePluginForArco({
      theme: '@arco-themes/react-arco-pro',
      modifyVars: {
        'arcoblue-6': setting.themeColor,
      },
    }),
  ],
  css: {
    preprocessorOptions: {
      less: {
        javascriptEnabled: true,
      },
    },
  },
});
