import React, { useEffect, useRef, useState } from 'react';
import { Button } from '@arco-design/web-react';
import {
  IconExpand,
  IconLoading,
  IconShrink,
} from '@arco-design/web-react/icon';
import axios from 'axios';
import { queuePreview } from './TurnFileLink';
import shell from './visualization.html?raw';
import './turnVisualization.less';

async function loadDocument(url: string, signal: AbortSignal) {
  const { data, headers } = await axios.get<Blob>(url, {
    responseType: 'blob',
    signal,
    timeout: 60000,
  });
  const length = Number(headers['content-length']);
  if (
    data.type !== 'application/octet-stream' ||
    !data.size ||
    data.size > 1024 * 1024 ||
    (length && length !== data.size)
  )
    throw Error('无效的预览文件');
  const fragment = new TextDecoder('utf-8', { fatal: true }).decode(
    await data.arrayBuffer()
  );
  return shell.replace('<!--fragment-->', () => fragment);
}

function syncTheme(frame: HTMLIFrameElement) {
  frame?.contentWindow?.postMessage(
    {
      type: 'summer.visualization.theme',
      dark: document.body.getAttribute('arco-theme') === 'dark',
    },
    '*'
  );
}

export default function TurnVisualization({
  url,
  title,
  wide,
}: {
  url: string;
  title: string;
  wide: boolean;
}) {
  const host = useRef<HTMLSpanElement>(null);
  const frame = useRef<HTMLIFrameElement>(null);
  const [expanded, setExpanded] = useState(wide);
  const [source, setSource] = useState<string>();
  const [height, setHeight] = useState(200);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    if (failed || source) return;
    const controller = new AbortController();
    const { signal } = controller;
    let dequeue: () => void;
    const observer = new IntersectionObserver(([entry]) => {
      if (!entry.isIntersecting || signal.aborted) return;
      observer.disconnect();
      dequeue = queuePreview(async () => {
        try {
          const doc = await loadDocument(url, signal);
          if (!signal.aborted) setSource(doc);
        } catch {
          if (!signal.aborted) setFailed(true);
        }
      });
    });
    observer.observe(host.current);
    return () => {
      observer.disconnect();
      dequeue?.();
      controller.abort();
    };
  }, [url, failed, source]);

  useEffect(() => {
    if (!source) return;
    const element = frame.current;
    // Fragments may measure their root synchronously in the first script.
    // A newly inserted frame can still have a zero-width viewport.
    const layout = new ResizeObserver(([entry]) => {
      if (!entry.contentRect.width) return;
      layout.disconnect();
      element.srcdoc = source;
    });
    layout.observe(element);
    function resize(event: MessageEvent) {
      if (
        event.source !== element.contentWindow ||
        event.data?.type !== 'summer.visualization.resize'
      )
        return;
      const size = event.data.height;
      if (Number.isFinite(size) && size > 0)
        setHeight(Math.min(8192, Math.ceil(size)));
    }
    const observer = new MutationObserver(() => syncTheme(element));
    observer.observe(document.body, { attributeFilter: ['arco-theme'] });
    window.addEventListener('message', resize);
    return () => {
      layout.disconnect();
      observer.disconnect();
      window.removeEventListener('message', resize);
    };
  }, [source]);

  const label = expanded ? '收起宽屏' : '展开宽屏';
  return (
    <span className="execution-visualization" ref={host} data-wide={expanded}>
      {source ? (
        <>
          <iframe
            ref={frame}
            title={title}
            sandbox="allow-scripts"
            referrerPolicy="no-referrer"
            onLoad={(event) => syncTheme(event.currentTarget)}
            style={{ height }}
          />
          {wide && (
            <Button
              className="visualization-size"
              size="small"
              title={label}
              aria-label={label}
              aria-expanded={expanded}
              icon={expanded ? <IconShrink /> : <IconExpand />}
              onClick={() => setExpanded(!expanded)}
            />
          )}
        </>
      ) : (
        <span className="visualization-placeholder" role="status">
          {failed ? (
            <>
              交互预览暂不可用
              <Button size="small" onClick={() => setFailed(false)}>
                重试
              </Button>
            </>
          ) : (
            <>
              <IconLoading aria-hidden />
              正在加载预览
            </>
          )}
        </span>
      )}
    </span>
  );
}
