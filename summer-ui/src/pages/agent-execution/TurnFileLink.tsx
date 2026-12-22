import React, { useCallback, useEffect, useRef, useState } from 'react';
import { Button, Image } from '@arco-design/web-react';
import { IconDownload, IconEye } from '@arco-design/web-react/icon';
import axios from 'axios';
import { readFailure } from '@/pages/customer/contract.mjs';
import { useObjectUrl } from '@/hooks/useObjectUrl';
import { saveBlob } from './saveBlob';

type Action = 'preview' | 'view' | 'download';
type Progress = { loaded: number; total?: number };
type Props = {
  url: string;
  name: string;
  image: boolean;
  preview: boolean;
  attachment?: boolean;
  children: React.ReactNode;
};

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

async function fetchOutput(
  url: string,
  image: boolean,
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
    const valid = image
      ? /^image\/(png|jpeg|webp|gif)$/.test(data.type)
      : data.type === 'application/octet-stream';
    if (valid && data.size && (!length || data.size === length)) return data;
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
  const [open, setOpen] = useState(false);
  const [failure, setFailure] = useState<{ action: Action; message: string }>();
  const src = useObjectUrl(file);

  const show = useCallback(
    (blob: Blob, action: Action) => {
      if (action === 'download') {
        const filename =
          image && !/\.(png|jpe?g|gif|webp)$/i.test(name)
            ? name + '.' + blob.type.slice(6)
            : name;
        saveBlob(filename, blob);
      } else {
        setFile(blob);
        if (action === 'view') setOpen(true);
      }
    },
    [image, name]
  );

  const load = useCallback(
    (action: Action) => {
      if (pending.current) return;
      setFailure(undefined);
      if (file) return show(file, action);
      const controller = new AbortController();
      pending.current = controller;
      setProgress({ loaded: 0 });
      fetchOutput(url, image && !attachment, controller.signal, setProgress)
        .then((blob) => (attachment && image ? raster(blob) : blob))
        .then((blob) => {
          if (!controller.signal.aborted) show(blob, action);
        })
        .catch((error) => {
          if (!controller.signal.aborted)
            setFailure({ action, message: error.message });
        })
        .finally(() => {
          if (pending.current === controller) {
            pending.current = undefined;
            setProgress(undefined);
          }
        });
    },
    [file, show, url, image, attachment]
  );

  useEffect(() => {
    if (!preview || file) return;
    const observer = new IntersectionObserver(([entry]) => {
      if (!entry.isIntersecting) return;
      observer.disconnect();
      load('preview');
    });
    observer.observe(container.current);
    return () => observer.disconnect();
  }, [preview, file, load]);

  useEffect(
    () => () => {
      pending.current?.abort();
      pending.current = undefined;
    },
    []
  );

  const downloadLabel =
    !attachment &&
    React.Children.toArray(children).some(
      (child) => typeof child === 'string' && child.trim().startsWith('下载')
    );
  return (
    <span
      className="execution-output"
      ref={container}
      title={name}
      onKeyDown={(event) => {
        if (open && event.key === 'Escape') event.preventDefault();
      }}
    >
      {preview && src && (
        <button
          type="button"
          className="execution-thumbnail"
          aria-label={'预览 ' + name}
          onClick={() => setOpen(true)}
        >
          <img src={src} alt={name} />
        </button>
      )}
      <span className="execution-output-row">
        {attachment && (
          <button
            type="button"
            className="attachment-open"
            disabled={!!progress}
            aria-label={'打开 ' + name}
            onClick={() => load(image ? 'view' : 'download')}
          >
            {children}
          </button>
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
          disabled={!!progress}
          onClick={() => load('download')}
        >
          {attachment ? null : downloadLabel ? children : '下载'}
        </Button>
      </span>
      {progress && (
        <span className="execution-transfer" role="status">
          {progress.total
            ? Math.floor((100 * progress.loaded) / progress.total) +
              '% · ' +
              size(progress.loaded) +
              ' / ' +
              size(progress.total)
            : attachment && !image && url.includes('/files/input-')
            ? '请在 Mac 上确认本次下载'
            : '正在加载…'}
          <Button
            type="text"
            size="mini"
            onClick={() => pending.current?.abort()}
          >
            取消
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
