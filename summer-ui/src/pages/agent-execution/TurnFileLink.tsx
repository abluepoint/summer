import React, { useCallback, useEffect, useRef, useState } from 'react';
import { Button, Image, Message } from '@arco-design/web-react';
import {
  IconClose,
  IconDownload,
  IconEye,
  IconFileImage,
} from '@arco-design/web-react/icon';
import axios from 'axios';
import { readFailure } from '@/pages/customer/contract.mjs';
import { useObjectUrl } from '@/hooks/useObjectUrl';

type Action = 'preview' | 'view';
type Progress = { loaded: number; total?: number };
type Props = {
  url: string;
  name: string;
  image: boolean;
  preview: boolean;
  attachment?: boolean;
  children: React.ReactNode;
};

export function ImagePlaceholder({ unavailable = false }) {
  return (
    <span
      className="execution-image-placeholder"
      role="img"
      aria-label={unavailable ? '图片不可用' : '正在加载图片'}
    >
      <IconFileImage aria-hidden />
      {unavailable && <span>图片不可用</span>}
    </span>
  );
}

// Leave connections available for the conversation and explicit downloads.
const waiting = new Set<() => void>();
let active = 0;
export function queuePreview(load: () => Promise<void>) {
  const start = () => {
    waiting.delete(start);
    active++;
    void load().finally(() => {
      active--;
      const next = waiting.values().next();
      if (!next.done) next.value();
    });
  };
  if (active < 3) start();
  else waiting.add(start);
  return () => waiting.delete(start);
}

// Input images use the same octet-stream endpoint as documents. Only display
// known raster formats, never HTML or SVG supplied under an image filename.
async function raster(blob: Blob) {
  const bytes = new Uint8Array(await blob.slice(0, 12).arrayBuffer());
  const header = String.fromCharCode(...Array.from(bytes));
  const format = header.startsWith('\x89PNG\r\n\x1a\n')
    ? 'png'
    : header.startsWith('\xff\xd8\xff')
    ? 'jpeg'
    : /^GIF8[79]a/.test(header)
    ? 'gif'
    : /^RIFF[\s\S]{4}WEBP/.test(header)
    ? 'webp'
    : null;
  if (!format) throw Error('附件不是可预览的图片');
  return blob.slice(0, blob.size, 'image/' + format);
}

function size(bytes: number) {
  return bytes < 1048576
    ? Math.ceil(bytes / 1024) + ' KiB'
    : (bytes / 1048576).toFixed(1) + ' MiB';
}

async function fetchPreview(
  url: string,
  attachment: boolean,
  signal: AbortSignal,
  onProgress: (progress: Progress) => void
) {
  try {
    const { data, headers } = await axios.get<Blob>(url, {
      responseType: 'blob',
      signal,
      timeout: 600000,
      onDownloadProgress: ({ loaded, total }: ProgressEvent) => {
        if (!signal.aborted) onProgress({ loaded, total });
      },
    });
    const length = Number(headers['content-length']);
    const valid = attachment
      ? data.type === 'application/octet-stream'
      : /^image\/(png|jpeg|webp|gif)$/.test(data.type);
    if (valid && data.size && (!length || data.size === length))
      return attachment ? raster(data) : data;
    throw Error('文件内容不完整，请重试');
  } catch (error) {
    if (axios.isAxiosError(error) && error.response?.data instanceof Blob) {
      const response = await new Response(error.response.data)
        .json()
        .catch(() => null);
      const failure = readFailure(response, error.response.status);
      if (failure.message) throw Error(failure.message);
    }
    throw Error('文件加载失败，请重试');
  }
}

export default function TurnFileLink({
  url,
  name,
  image,
  preview,
  attachment,
  children,
}: Props) {
  const container = useRef<HTMLSpanElement>(null);
  const pending = useRef<AbortController>();
  const [progress, setProgress] = useState<Progress>();
  const [file, setFile] = useState<Blob>();
  const [decoded, setDecoded] = useState(false);
  const [open, setOpen] = useState(false);
  const [failure, setFailure] = useState<{ action: Action; message: string }>();
  const src = useObjectUrl(file);

  // Same-origin downloads use the browser session. Only previews need a Blob.
  const download = {
    href: url,
    download: name,
    onClick: () => {
      if (attachment && !image && url.includes('/files/input-'))
        Message.info('请在 Mac 上确认本次下载');
    },
  };

  const load = useCallback(
    async (action: Action) => {
      if (pending.current) return;
      setFailure(undefined);
      if (file) {
        if (action === 'view') setOpen(true);
        return;
      }
      const controller = new AbortController();
      pending.current = controller;
      setProgress({ loaded: 0 });
      try {
        const blob = await fetchPreview(
          url,
          !!attachment,
          controller.signal,
          setProgress
        );
        if (controller.signal.aborted) return;
        setFile(blob);
        if (action === 'view') setOpen(true);
      } catch (error) {
        if (!controller.signal.aborted)
          setFailure({ action, message: error.message });
      } finally {
        if (pending.current === controller) {
          pending.current = undefined;
          setProgress(undefined);
        }
      }
    },
    [file, url, attachment]
  );

  useEffect(() => {
    if (!preview || file || failure || pending.current) return;
    let dequeue: () => void;
    const observer = new IntersectionObserver(([entry]) => {
      if (!entry.isIntersecting) return;
      observer.disconnect();
      dequeue = queuePreview(() => load('preview'));
    });
    observer.observe(container.current);
    return () => {
      observer.disconnect();
      dequeue?.();
    };
  }, [preview, file, failure, load]);

  useEffect(
    () => () => {
      pending.current?.abort();
      pending.current = undefined;
    },
    []
  );

  const thumbnail = preview && (
    <span className="execution-image-slot">
      {!decoded && <ImagePlaceholder unavailable={!!failure} />}
      {src && (
        <img
          src={src}
          alt={name}
          decoding="async"
          hidden={!decoded}
          onLoad={() => setDecoded(true)}
          onError={() => {
            setOpen(false);
            setDecoded(false);
            setFailure({ action: 'preview', message: '图片解码失败' });
            setFile(undefined);
          }}
        />
      )}
    </span>
  );
  const downloadLabel =
    !attachment &&
    React.Children.toArray(children).some(
      (child) => typeof child === 'string' && child.trim().startsWith('下载')
    );
  return (
    <span
      className={
        preview && !attachment
          ? 'execution-output execution-inline-image'
          : 'execution-output'
      }
      ref={container}
      title={name}
      onKeyDown={(event) => {
        if (open && event.key === 'Escape') event.preventDefault();
      }}
    >
      {preview && !attachment && (
        <button
          type="button"
          className="execution-thumbnail"
          disabled={!decoded}
          aria-label={'预览 ' + name}
          onClick={() => setOpen(true)}
        >
          {thumbnail}
        </button>
      )}
      <span className="execution-output-row">
        {attachment && image && (
          <button
            type="button"
            className="attachment-open"
            disabled={!!progress}
            aria-label={'打开 ' + name}
            onClick={() => load('view')}
          >
            {thumbnail}
            {children}
          </button>
        )}
        {attachment && !image && (
          <a
            className="attachment-open"
            aria-label={'打开 ' + name}
            {...download}
          >
            {children}
          </a>
        )}
        {!attachment && !downloadLabel && (
          <span className="execution-output-label">{children || name}</span>
        )}
        {image && !attachment && (
          <Button
            type="text"
            size="small"
            icon={<IconEye />}
            aria-label={'查看 ' + name}
            disabled={!!progress}
            onClick={() => load('view')}
          >
            查看
          </Button>
        )}
        <Button
          type="text"
          size="small"
          icon={<IconDownload />}
          aria-label={downloadLabel ? undefined : '下载 ' + name}
          {...download}
        >
          {attachment ? null : downloadLabel ? children : '下载'}
        </Button>
      </span>
      {progress && (
        <span
          className={
            preview ? 'execution-preview-progress' : 'execution-transfer'
          }
          role="status"
        >
          {!(preview && attachment) &&
            (progress.total
              ? Math.floor((100 * progress.loaded) / progress.total) +
                '% · ' +
                size(progress.loaded) +
                ' / ' +
                size(progress.total)
              : '正在加载…')}
          <Button
            type="text"
            size="mini"
            aria-label={'取消加载 ' + name}
            onClick={() => {
              pending.current?.abort();
              if (preview)
                setFailure({ action: 'preview', message: '已取消加载' });
            }}
          >
            {preview ? <IconClose /> : '取消'}
          </Button>
        </span>
      )}
      {failure && (
        <span className="execution-transfer" role="status">
          {failure.message}
          <Button type="text" size="mini" onClick={() => load(failure.action)}>
            重试
          </Button>
        </span>
      )}
      {src && open && (!preview || decoded) && (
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
