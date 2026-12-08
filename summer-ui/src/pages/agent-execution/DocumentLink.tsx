import React, { useState } from 'react';
import axios from 'axios';
import { Alert, Button, Card, Message } from '@arco-design/web-react';
import type { Components } from 'react-markdown';

type DocumentRef = {
  enterprise: string;
  chat: string;
  turn: string;
  offset: number;
};
type AnchorProps = React.ComponentProps<Exclude<Components['a'], string>>;

function isDocument(uri: string, roots: string[]) {
  if (!uri || uri.startsWith('//') || /^[?#]/.test(uri)) return false;
  if (/^file:\/|^[a-z]:[/\\]/i.test(uri)) return true;
  if (/^[\w+.-]+:/.test(uri.replace(/:\d+(?::\d+)?(?:#.*)?$/, '')))
    return false;
  if (!uri.startsWith('/')) return true;
  try {
    const path = decodeURIComponent(uri);
    return (
      roots.some(
        (root) => root && path.startsWith(root.replace(/\/$/, '') + '/')
      ) ||
      /^\/(?:Users|home|private|var|tmp|mnt|opt|srv|workspace|root)\//.test(
        path
      )
    );
  } catch {
    return false;
  }
}

async function download({ enterprise, chat, turn, offset }: DocumentRef) {
  const endpoint =
    '/api/v1/enterprises/' +
    encodeURIComponent(enterprise) +
    '/agent-executions/' +
    encodeURIComponent(chat) +
    '/turns/' +
    encodeURIComponent(turn) +
    '/document';
  try {
    const response = await axios.get<Blob>(endpoint, {
      params: { offset },
      responseType: 'blob',
    });
    const disposition = response.headers['content-disposition'] || '';
    if (!/^attachment\b/i.test(disposition))
      throw new Error('Missing document attachment');
    const encoded = /filename\*=UTF-8''([^;]+)/i.exec(disposition);
    const filename = encoded
      ? decodeURIComponent(encoded[1])
      : /filename="([^"]+)"/i.exec(disposition)?.[1];
    const url = URL.createObjectURL(response.data);
    try {
      const link = document.createElement('a');
      link.href = url;
      link.download = filename || '文档';
      link.click();
    } finally {
      window.setTimeout(() => URL.revokeObjectURL(url), 1000);
    }
  } catch (error) {
    let message = '文档下载失败，请稍后重试。';
    if (axios.isAxiosError(error)) {
      const body = error.response?.data;
      if (body instanceof Blob) {
        try {
          message = JSON.parse(await body.text())?.error?.message || message;
        } catch {
          /* Non-JSON transport error. */
        }
      }
    }
    Message.error(message);
  }
}

export function DocumentLink({
  node,
  href,
  children,
  title,
  roots,
  enterprise,
  chat,
  turn,
}: AnchorProps & Omit<DocumentRef, 'offset'> & { roots: string[] }) {
  const offset = node.position?.start.offset;
  if (offset == null || !isDocument(String(node.properties?.href || ''), roots))
    return (
      <a href={href} title={title}>
        {children}
      </a>
    );
  const doc = { enterprise, chat, turn, offset };
  const query = new URLSearchParams({
    enterprise,
    chat,
    turn,
    document: String(offset),
  });
  return (
    <a
      href={'?' + query}
      title={title}
      onClick={(event) => {
        if (event.ctrlKey || event.metaKey || event.shiftKey || event.altKey)
          return;
        event.preventDefault();
        void download(doc);
      }}
    >
      {children}
    </a>
  );
}

export function DocumentDownload({
  enterprise,
  query,
}: {
  enterprise: string;
  query: URLSearchParams;
}) {
  const [busy, setBusy] = useState(false);
  const chat = query.get('chat') || '';
  const turn = query.get('turn') || '';
  const position = query.get('document') || '';
  const uuid = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i;
  if (query.get('enterprise') !== enterprise)
    return <Alert type="warning" content="请切换到文档所属企业。" />;
  if (!uuid.test(chat) || !uuid.test(turn) || !/^\d{1,9}$/.test(position))
    return <Alert type="error" content="文档链接无效。" />;
  return (
    <Card title="会话文档">
      <Button
        type="primary"
        loading={busy}
        onClick={async () => {
          setBusy(true);
          try {
            await download({
              enterprise,
              chat,
              turn,
              offset: Number(position),
            });
          } finally {
            setBusy(false);
          }
        }}
      >
        下载文档
      </Button>
    </Card>
  );
}
