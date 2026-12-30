import React, { useEffect, useState } from 'react';
import axios from 'axios';
import { Alert, Button, Card, Input, Space, Spin, Table, Typography } from '@arco-design/web-react';
import { useLocation } from 'react-router-dom';
import useActiveEnterprise, { activeEnterpriseSelection } from '@/hooks/useActiveEnterprise';
import { apiRequest } from '@/utils/apiRequest';
import { mutationKey } from '../pages/plugins/api';
import { useMenuItems } from './access';
import type { PluginPage } from './api';

const ui = Object.freeze({ Button, Card, Input, Space, Table, Typography });
type CallOptions = { path?: Record<string, string>; query?: Record<string, unknown>; body?: unknown; file?: File };
type PageApi = { call: (id: string, options?: CallOptions) => Promise<unknown> };
type Page = React.ComponentType<{ api: PageApi }>;
type Factory = (options: { React: typeof React; ui: typeof ui }) => Page;
const factories = new Map<string, Factory>();
const failure = <Alert type="error" content="插件页面加载失败，请检查当前权限与插件版本。" />;

const fileLimit = 256 * 1024;
type FileTransfer = { reference: { id: string; name: string; size: number }; content: string };

async function uploadBody(file: File) {
  if (!(file instanceof File) || !file.size || file.size > fileLimit)
    throw new Error('请选择 256 KiB 以内的非空文件。');
  const bytes = new Uint8Array(await file.arrayBuffer());
  let text = '';
  for (let i = 0; i < bytes.length; i += 8192)
    text += String.fromCharCode(...Array.from(bytes.subarray(i, i + 8192)));
  return { name: file.name, content: btoa(text) };
}

function downloadFile(data: FileTransfer, reference: string) {
  const file = data?.reference;
  if (!file || file.id !== reference || typeof file.name !== 'string' || !file.name ||
      /[\\/:\u0000-\u001f]/.test(file.name) || !Number.isInteger(file.size) ||
      file.size < 1 || file.size > fileLimit || typeof data.content !== 'string' || data.content.length > 349528)
    throw new Error('无效的附件响应。');
  const decoded = atob(data.content);
  if (decoded.length !== file.size) throw new Error('附件长度不匹配。');
  const bytes = Uint8Array.from(decoded, character => character.charCodeAt(0));
  const url = URL.createObjectURL(new Blob([bytes], {type:'application/octet-stream'}));
  const anchor = document.createElement('a');
  try {
    anchor.href = url;
    anchor.download = file.name;
    document.body.appendChild(anchor);
    anchor.click();
  } finally {
    anchor.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  }
  return file;
}

class Boundary extends React.Component<React.PropsWithChildren<{}>, {failed: boolean}> {
  state = { failed: false };
  static getDerivedStateFromError() { return { failed: true }; }
  render() { return this.state.failed ? failure : this.props.children; }
}

async function verified(url: string, kind: 'module' | 'style', digest: string,
  headers: Record<string,string>, signal: AbortSignal) {
  const response = await axios.get<ArrayBuffer>(url + '/' + kind, {
    responseType: 'arraybuffer', headers, timeout: 15000, signal,
  });
  const type = kind === 'module' ? 'text/javascript' : 'text/css';
  const bytes = response.data;
  if (response.status !== 200 || response.headers['content-type']?.split(';')[0] !== type ||
      !(bytes instanceof ArrayBuffer) || !bytes.byteLength || bytes.byteLength > 8 * 1024 * 1024)
    throw new Error('Invalid plugin response');
  const hash = new Uint8Array(await crypto.subtle.digest('SHA-256', bytes));
  if (Array.from(hash, value => value.toString(16).padStart(2, '0')).join('') !== digest)
    throw new Error('Plugin digest mismatch');
  return new Blob([bytes], { type });
}

async function loadFactory(blob: Blob, digest: string) {
  const existing = factories.get(digest);
  if (existing) return existing;
  const url = URL.createObjectURL(blob);
  try {
    const module = await import(/* @vite-ignore */ url);
    if (typeof module.createPage !== 'function') throw new Error('Unsupported page');
    factories.set(digest, module.createPage);
    return module.createPage as Factory;
  } finally {
    URL.revokeObjectURL(url);
  }
}

function MountedPage({ page, tenantId, context }: {page: PluginPage; tenantId: string; context: number}) {
  const [content, setContent] = useState<React.ReactElement>(<Spin />);
  const [denial, setDenial] = useState('');
  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    const current = () => !signal.aborted && activeEnterpriseSelection.getSnapshot().contextVersion === context;
    const assertCurrent = () => { if (!current()) throw new Error('Expired plugin page'); };
    const tenant = page.domain === 'TENANT';
    const base = tenant ? '/api/v1/enterprises/' + encodeURIComponent(tenantId) : '/api/v1/platform';
    const headers: Record<string,string> = tenant ? { 'X-Tenant-Id': tenantId } : {};
    const url = [base, 'plugin-ui', page.pluginId, page.installId, page.revision, page.pageId].join('/');
    let sheet: HTMLLinkElement;
    let styleUrl: string;
    // Only explicit retries of the same unresolved mutation in this mounted revision share a key.
    const pendingWrites = new Map<string, string>();
    const release = () => {
      pendingWrites.clear();
      sheet?.remove();
      if (styleUrl) URL.revokeObjectURL(styleUrl);
    };
    const api: PageApi = Object.freeze({
      async call(id: string, options: CallOptions = {}) {
        assertCurrent();
        const op = Object.prototype.hasOwnProperty.call(page.endpoints, id) && page.endpoints[id];
        if (!op || !/^\/[a-zA-Z0-9_{}\/-]+$/.test(op.path) || !/^(GET|POST|PUT|PATCH|DELETE)$/.test(op.method))
          throw new Error('Undeclared plugin operation');
        const path = op.path.replace(/\{([a-zA-Z0-9_]+)\}/g, (_, key) => {
          const value = options.path?.[key];
          if (value == null || !/^[a-zA-Z0-9_-]+$/.test(value)) throw new Error('Invalid plugin path parameter');
          return encodeURIComponent(value);
        });
        setDenial('');
        const upload = op.fileAction === 'UPLOAD';
        const body = upload ? await uploadBody(options.file) : options.body;
        // A failed transfer may be retried without retaining its content in the pending key map.
        const signature = op.idempotent && op.method !== 'GET'
          ? Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256',
              new TextEncoder().encode(JSON.stringify([id, path, options.query, body]))))).join('-')
          : '';
        assertCurrent();
        const writeHeaders: Record<string,string> = {};
        if (signature) {
          const key = pendingWrites.get(signature) || mutationKey();
          pendingWrites.set(signature, key);
          writeHeaders['Idempotency-Key'] = key;
        }
        const data = await apiRequest(() => axios.request({
          url: base + '/plugins/' + page.pluginId + path, method: op.method, signal,
          params: options.query, data: body, timeout: 30000,
          headers: { ...headers, ...writeHeaders, 'X-Plugin-Install-Id': page.installId, 'X-Plugin-Revision': String(page.revision) },
        }), error => {
          if (signature && error.status >= 400 && error.status < 500 && error.status !== 408)
            pendingWrites.delete(signature);
          if (current() && error.status === 403) {
            const expected = (tenant ? 'enterprise' : 'platform') + '.plugins.' +
              (op.method === 'GET' ? 'read' : 'write');
            const missing = error.violations.some(v => v.field === 'scope' && v.message === expected);
            setDenial(missing
              ? '当前登录令牌缺少授权范围 ' + expected + '。请核对客户端授权后重新登录。'
              : '插件接口访问被拒绝，请检查当前角色、租户和插件版本。');
          }
          return error;
        });
        assertCurrent();
        if (signature) pendingWrites.delete(signature);
        if (op.fileAction === 'DOWNLOAD') return downloadFile(data as FileTransfer, options.path?.reference);
        return data;
      },
    });
    async function mount() {
      assertCurrent();
      if (tenant && !tenantId) throw new Error('Tenant required');
      const [module, style] = await Promise.all([
        verified(url, 'module', page.moduleDigest, headers, signal),
        page.styleDigest && verified(url, 'style', page.styleDigest, headers, signal),
      ]);
      assertCurrent();
      if (style) {
        sheet = document.createElement('link');
        sheet.rel = 'stylesheet';
        styleUrl = URL.createObjectURL(style);
        sheet.href = styleUrl;
        await new Promise<void>((resolve, reject) => {
          sheet.onload = () => resolve();
          sheet.onerror = () => reject(new Error('Stylesheet blocked'));
          document.head.appendChild(sheet);
        });
      }
      assertCurrent();
      const factory = await loadFactory(module, page.moduleDigest);
      assertCurrent();
      const Component = factory({ React, ui });
      setContent(<Component api={api} />);
    }
    mount().catch(() => {
      release();
      if (current()) setContent(failure);
    });
    return () => { controller.abort(); release(); };
  }, [context, tenantId, page]);
  return <div data-plugin={page.pluginId}>
    {denial && <div role="alert"><Alert type="warning" content={denial} /></div>}
    <Boundary>{content}</Boundary>
  </div>;
}

// New navigation objects for unrelated grants must not reset the open page's local state.
const CurrentPage = React.memo(MountedPage, (before, after) =>
  before.context === after.context && before.tenantId === after.tenantId &&
  JSON.stringify(before.page) === JSON.stringify(after.page));

export default function PluginPageHost() {
  const { pathname } = useLocation();
  const tenant = useActiveEnterprise();
  const item = useMenuItems().find(i => i.path === pathname && i.enabled && i.pageEligible && !i.navOnly);
  const page = item?.pluginPage;
  if (!page) return failure;
  return <CurrentPage key={[tenant.contextVersion, page.installId, page.revision, page.pageId].join(':')}
    context={tenant.contextVersion} tenantId={tenant.tenantId} page={page} />;
}
