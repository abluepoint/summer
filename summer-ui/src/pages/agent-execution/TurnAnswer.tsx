import React, { useEffect, useRef, useState } from 'react';
import { Button, Image } from '@arco-design/web-react';
import { IconDownload, IconLoading } from '@arco-design/web-react/icon';
import axios from 'axios';
import { sha256 } from 'js-sha256';
import type { Element, Root } from 'hast';
import ReactMarkdown, { Components } from 'react-markdown';
import remarkGfm from 'remark-gfm';
import MarkdownBlock from './MarkdownBlock';
import type { Step } from './RecentSteps';
import { readFailure } from '@/pages/customer/contract.mjs';
import { useObjectUrl } from '@/hooks/useObjectUrl';

async function fetchImage(url: string, signal?: AbortSignal) {
  try {
    const { data } = await axios.get<Blob>(url, {
      responseType: 'blob',
      signal,
    });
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

function saveImage(file: Blob, name: string) {
  const link = document.createElement('a');
  link.download = name + '.' + file.type.slice(6);
  const url = URL.createObjectURL(file);
  link.href = url;
  try {
    link.click();
  } finally {
    window.setTimeout(() => URL.revokeObjectURL(url), 1000);
  }
}

type ImageProps = { url: string; name: string; children: React.ReactNode };

function DownloadImage({ url, name, children }: ImageProps) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  async function download() {
    setBusy(true);
    setError('');
    try {
      saveImage(await fetchImage(url), name);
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

function Screenshot({ url, name, children }: ImageProps) {
  const container = useRef<HTMLSpanElement>(null);
  const [file, setFile] = useState<Blob>();
  const [open, setOpen] = useState(false);
  const [error, setError] = useState('');
  const [retry, setRetry] = useState(0);
  const src = useObjectUrl(file);
  useEffect(() => {
    const controller = new AbortController();
    const observer = new IntersectionObserver(([entry]) => {
      if (!entry.isIntersecting) return;
      observer.disconnect();
      fetchImage(url, controller.signal)
        .then((image) => {
          if (!controller.signal.aborted) setFile(image);
        })
        .catch((e) => {
          if (!controller.signal.aborted) setError(e.message);
        });
    });
    observer.observe(container.current);
    return () => {
      observer.disconnect();
      controller.abort();
    };
  }, [url, retry]);
  return (
    <span
      className="execution-screenshot"
      ref={container}
      onKeyDown={(event) => {
        if (open && event.key === 'Escape') event.preventDefault();
      }}
    >
      {src ? (
        <button
          type="button"
          aria-label={'预览 ' + name}
          onClick={() => setOpen(true)}
        >
          <img src={src} alt={name} />
          <span title={name}>{children || name}</span>
        </button>
      ) : (
        <span role="status">
          {error || <IconLoading />}
          {!error && (children || name)}
        </span>
      )}
      {file && (
        <Button
          type="text"
          size="small"
          icon={<IconDownload />}
          aria-label={'下载 ' + name}
          onClick={() => saveImage(file, name)}
        >
          下载
        </Button>
      )}
      {error && (
        <Button
          type="text"
          size="small"
          onClick={() => {
            setError('');
            setRetry((n) => n + 1);
          }}
        >
          重试
        </Button>
      )}
      {src && open && (
        <Image.Preview
          src={src}
          visible
          imgAttributes={{ alt: name }}
          onVisibleChange={setOpen}
          actionsLayout={['zoomOut', 'zoomIn', 'originalSize']}
        />
      )}
    </span>
  );
}

// Never reuse a path as a download filename.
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

// Only the digest goes on the wire. The runtime independently checks the
// persisted answer, turn timestamps and file under the verified thread cwd.
function screenshotId(uri: string, workspace?: string) {
  const link = decodeURIComponent(uri.split(/[?#]/)[0]);
  let path = link.replace(/^(?:file:\/\/|sandbox:)/, '');
  if (path.startsWith('/')) {
    const root = workspace && workspace.replace(/\/$/, '') + '/';
    if (!root || !path.startsWith(root)) return;
    path = path.slice(root.length);
  }
  if (
    /[\\:]/.test(path) ||
    path.split('/').some((s) => s.startsWith('.') && s !== '.')
  )
    return;
  return 'shot-' + sha256(link);
}

function linkImages(
  roots: string[],
  images: Step[],
  base: string,
  completed: boolean
) {
  return () => (tree: Root) => {
    const links: Element[] = [];
    function scan(parent: Root | Element) {
      for (const node of parent.children) {
        if (node.type !== 'element') continue;
        if (node.tagName === 'a' || node.tagName === 'img') {
          const uri = String(
            node.properties?.href || node.properties?.src || ''
          );
          if (!isLocalFileLink(uri, roots)) continue;
          const name = imageName(uri);
          node.data = { ...node.data, local: true, name };
          if (name) links.push(node);
        } else scan(node);
      }
    }
    scan(tree);
    if (completed) {
      let count = 0;
      for (const link of links) {
        const uri = String(link.properties?.href || link.properties?.src);
        const id = screenshotId(uri, roots[0]);
        if (!id) continue;
        link.data = { ...link.data, url: base + id, screenshot: true };
        if (++count === 8) break;
      }
      for (const node of tree.children) {
        if (node.type !== 'element' || node.tagName !== 'p') continue;
        const shots = node.children.filter((child) => child.data?.screenshot);
        if (
          shots.length > 1 &&
          node.children.every(
            (child) =>
              child.data?.screenshot ||
              (child.type === 'text' && /^[\s·|、]*$/.test(child.value))
          )
        ) {
          node.properties.className = ['execution-screenshots'];
          node.children = shots;
        }
      }
    }
    if (
      images.length === 1 &&
      links.length === 1 &&
      !links[0].data.screenshot
    ) {
      links[0].data.url = base + encodeURIComponent(images[0].stepId);
      return;
    }
    images.forEach((image, i) => {
      tree.children.push({
        type: 'element',
        tagName: 'a',
        data: {
          url: base + encodeURIComponent(image.stepId),
          name: '生成图片-' + image.stepId,
        },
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

// Keep renderers stable across live session updates so a preview isn't
// unmounted (and re-downloaded) when another turn streams text.
function output(node: Element, label: React.ReactNode) {
  if (!node.data?.url) return <>{label}</>;
  const url = String(node.data.url);
  const Component = node.data.screenshot ? Screenshot : DownloadImage;
  return (
    <Component key={url} url={url} name={String(node.data.name)}>
      {label}
    </Component>
  );
}

const components: Components = {
  pre: MarkdownBlock,
  img: ({ node, alt }) => output(node, alt || '下载原图'),
  a: ({ node, href, title, children }) =>
    node.data?.local || node.data?.url ? (
      output(node, children)
    ) : (
      <a href={href} title={title}>
        {children}
      </a>
    ),
};

export default function TurnAnswer({
  turn,
  sessionUrl,
  images,
  roots,
}: {
  turn: { id: string; text: string; status: string };
  sessionUrl: string;
  images: Step[];
  roots: string[];
}) {
  if (!turn.text && !images.length) return null;
  const base =
    sessionUrl + '/turns/' + encodeURIComponent(turn.id) + '/images/';
  return (
    <div className="execution-answer">
      <ReactMarkdown
        skipHtml
        remarkPlugins={[remarkGfm]}
        rehypePlugins={[
          linkImages(roots, images, base, turn.status === 'SUCCEEDED'),
        ]}
        components={components}
      >
        {turn.text || ''}
      </ReactMarkdown>
    </div>
  );
}
