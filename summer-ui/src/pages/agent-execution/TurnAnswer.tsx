import React, { useState } from 'react';
import { Button } from '@arco-design/web-react';
import { IconDownload } from '@arco-design/web-react/icon';
import axios from 'axios';
import type { Element, Root } from 'hast';
import ReactMarkdown from 'react-markdown';
import remarkGfm from 'remark-gfm';
import MarkdownBlock from './MarkdownBlock';
import type { Step } from './RecentSteps';
import { readFailure } from '@/pages/customer/contract.mjs';

async function fetchImage(url: string) {
  try {
    const { data } = await axios.get<Blob>(url, { responseType: 'blob' });
    if (data.size && /^image\/(png|jpeg|webp|gif)$/.test(data.type))
      return data;
    throw Error();
  } catch (error) {
    if (axios.isAxiosError(error) && error.response?.data instanceof Blob) {
      const json = await new Response(error.response.data)
        .json()
        .catch(() => null);
      const failure = readFailure(json, error.response.status);
      if (failure.message) throw Error(failure.message);
    }
    throw Error('图片下载失败，请重试');
  }
}

function DownloadImage({
  sessionUrl,
  turnId,
  imageId,
  name,
  children,
}: {
  sessionUrl: string;
  turnId: string;
  imageId: string;
  name?: string;
  children: React.ReactNode;
}) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  async function download() {
    setBusy(true);
    setError('');
    try {
      const file = await fetchImage(
        sessionUrl +
          '/turns/' +
          encodeURIComponent(turnId) +
          '/images/' +
          encodeURIComponent(imageId)
      );
      const link = document.createElement('a');
      link.download =
        (name || '生成图片-' + imageId) + '.' + file.type.slice(6);
      const url = URL.createObjectURL(file);
      link.href = url;
      try {
        link.click();
      } finally {
        window.setTimeout(() => URL.revokeObjectURL(url), 1000);
      }
    } catch (e) {
      setError(e.message);
    } finally {
      setBusy(false);
    }
  }
  return (
    <>
      <Button
        type="text"
        size="small"
        icon={<IconDownload />}
        loading={busy}
        onClick={download}
      >
        {children}
      </Button>
      {error && <span role="status">{error}</span>}
    </>
  );
}

// A local link supplies only a suggested display name. Its path never leaves the page.
function imageName(uri: string) {
  try {
    const file = decodeURIComponent(uri.split(/[?#]/)[0]).split(/[/\\]/).pop();
    return /^([^\x00-\x1f<>:"|?*]{1,150})\.(?:png|jpe?g|gif|webp)$/i.exec(
      file
    )?.[1];
  } catch {
    return undefined;
  }
}

function isLocalFileLink(uri: string, roots: string[]) {
  if (!uri || uri.startsWith('//') || /^[?#]/.test(uri)) return false;
  if (/^(?:file|sandbox):\/|^[a-z]:[/\\]/i.test(uri)) return true;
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

// Match the parsed Markdown, so code examples and escaped links cannot hide a download.
// If the mapping is ambiguous, present the verified outputs in generation order.
function linkImages(roots: string[], images: Step[]) {
  return () => (tree: Root) => {
    const links: Element[] = [];
    function scan(parent: Root | Element) {
      for (const node of parent.children) {
        if (node.type !== 'element') continue;
        if (node.tagName === 'a' || node.tagName === 'img') {
          const uri = String(
            node.properties?.href || node.properties?.src || ''
          );
          if (isLocalFileLink(uri, roots) && imageName(uri)) links.push(node);
        } else scan(node);
      }
    }
    if (images.length === 1) {
      scan(tree);
      if (links.length === 1) {
        links[0].data = { ...links[0].data, imageId: images[0].stepId };
        return;
      }
    }
    images.forEach((image, i) => {
      tree.children.push({
        type: 'element',
        tagName: 'a',
        data: { imageId: image.stepId },
        children: [
          {
            type: 'text',
            value: images.length === 1 ? '下载原图' : '下载原图 ' + (i + 1),
          },
        ],
      });
    });
  };
}

export default function TurnAnswer({
  turn,
  sessionUrl,
  images,
  roots,
}: {
  turn: { id: string; text: string };
  sessionUrl: string;
  images: Step[];
  roots: string[];
}) {
  if (!turn.text && !images.length) return null;

  function download(node: Element, uri: string, label: React.ReactNode) {
    return (
      <DownloadImage
        sessionUrl={sessionUrl}
        turnId={turn.id}
        imageId={String(node.data.imageId)}
        name={imageName(uri)}
      >
        {label}
      </DownloadImage>
    );
  }

  return (
    <div className="execution-answer">
      <ReactMarkdown
        skipHtml
        remarkPlugins={[remarkGfm]}
        rehypePlugins={images.length ? [linkImages(roots, images)] : []}
        components={{
          pre: MarkdownBlock,
          img: ({ node, alt }) =>
            node.data?.imageId ? (
              download(
                node,
                String(node.properties?.src || ''),
                alt || '下载原图'
              )
            ) : (
              <>{alt}</>
            ),
          a: ({ node, href, title, children }) => {
            const uri = String(node.properties?.href || '');
            if (node.data?.imageId) return download(node, uri, children);
            return isLocalFileLink(uri, roots) ? (
              <>{children}</>
            ) : (
              <a href={href} title={title}>
                {children}
              </a>
            );
          },
        }}
      >
        {turn.text || ''}
      </ReactMarkdown>
    </div>
  );
}
