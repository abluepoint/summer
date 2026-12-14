import React, { useEffect, useRef, useState } from 'react';
import { Button, Image } from '@arco-design/web-react';
import type { Components } from 'react-markdown';

type Diagram = { svg: string; width: number; height: number; title?: string };

// Mermaid measures labels in a live DOM. Keep that DOM, diagram directives
// and any embedded resources out of the application, even during layout.
function renderDiagram(
  source: string,
  done: (diagram: Diagram | null) => void
) {
  const frame = document.createElement('iframe');
  const channel = new MessageChannel();
  const nonce = crypto.getRandomValues(new Uint32Array(4)).join('-');
  frame.sandbox.add('allow-scripts');
  frame.title = 'Mermaid 渲染器';
  frame.className = 'execution-diagram-renderer';
  frame.srcdoc = `<!doctype html>
    <meta http-equiv="Content-Security-Policy"
      content="default-src 'none'; script-src 'nonce-${nonce}'; style-src 'unsafe-inline'">
    <script nonce="${nonce}">
      const nonce = document.currentScript.nonce;
      window.onmessage = async ({ source, data, ports }) => {
        if (source !== parent || !ports[0]) return;
        window.onmessage = null;
        try {
          const script = document.createElement('script');
          script.nonce = nonce;
          script.textContent = data.library;
          document.head.appendChild(script);
          mermaid.initialize({
            startOnLoad: false, securityLevel: 'strict', suppressErrorRendering: true, htmlLabels: false
          });
          const { svg } = await mermaid.render('chart', data.source);
          const root = new DOMParser().parseFromString(svg, 'image/svg+xml').documentElement;
          const { width, height } = root.viewBox.baseVal;
          ports[0].postMessage({ svg, width, height, title: root.querySelector(':scope > title')?.textContent });
        } catch {
          ports[0].postMessage(null);
        }
      };
    </script>`;
  // Load the pinned bundle once from the app origin. The sandbox needs no
  // network access and only the private port can return a result.
  frame.onload = async () => {
    try {
      const { default: library } = await import(
        '@mermaid-js/tiny/dist/mermaid.tiny.js?raw'
      );
      frame.contentWindow?.postMessage({ library, source }, '*', [
        channel.port2,
      ]);
    } catch {
      if (frame.isConnected) finish(null);
    }
  };
  const timer = window.setTimeout(() => finish(null), 15000);
  function dispose() {
    window.clearTimeout(timer);
    frame.onload = null;
    channel.port1.close();
    channel.port2.close();
    frame.remove();
  }
  function finish(result: Diagram | null) {
    dispose();
    done(result);
  }
  channel.port1.onmessage = ({ data }) =>
    finish(data?.width > 0 && data?.height > 0 ? data : null);
  document.body.appendChild(frame);
  return dispose;
}

const MermaidDiagram = React.memo(function MermaidDiagram({
  source,
}: {
  source: string;
}) {
  const [showSource, setShowSource] = useState(false);
  const [diagram, setDiagram] = useState<Diagram | null>();
  const previewOpen = useRef(false);
  useEffect(() => {
    // Mermaid replaces over-limit input with an error diagram.
    if (!source.trim() || source.length > 50000) {
      setDiagram(null);
      return;
    }
    setDiagram(undefined);
    // Avoid rendering every token of a streamed code block.
    let cancel: () => void;
    const timer = window.setTimeout(() => {
      cancel = renderDiagram(source, setDiagram);
    }, 200);
    return () => {
      window.clearTimeout(timer);
      cancel?.();
    };
  }, [source]);

  return (
    <figure className="execution-diagram">
      <figcaption>
        Mermaid
        {diagram === null ? (
          <span role="status">图表无法渲染，已显示源码</span>
        ) : (
          <Button
            type="text"
            size="small"
            onClick={() => setShowSource(!showSource)}
          >
            {showSource ? '查看图表' : '查看源码'}
          </Button>
        )}
      </figcaption>
      {showSource || diagram === null ? (
        <pre role="region" aria-label="Mermaid 源码" tabIndex={0}>
          <code className="language-mermaid">{source}</code>
        </pre>
      ) : diagram ? (
        <div
          className="execution-diagram-preview"
          onKeyDown={(event) => {
            // Let Image handle Escape before the maximized execution panel.
            if (previewOpen.current && event.key === 'Escape')
              event.preventDefault();
          }}
        >
          <Image
            src={
              'data:image/svg+xml;charset=utf-8,' +
              encodeURIComponent(diagram.svg)
            }
            width={diagram.width}
            style={{ aspectRatio: `${diagram.width} / ${diagram.height}` }}
            alt={diagram.title || 'Mermaid 图表'}
            onError={() => setDiagram(null)}
            previewProps={{
              actionsLayout: ['zoomOut', 'zoomIn', 'originalSize'],
              imgAttributes: {
                alt: diagram.title || 'Mermaid 图表',
                className: 'execution-diagram-enlarged',
                width: diagram.width,
              },
              onVisibleChange: (visible) => {
                previewOpen.current = visible;
              },
            }}
          />
        </div>
      ) : (
        <div className="execution-diagram-loading">正在渲染图表…</div>
      )}
    </figure>
  );
});

const MarkdownBlock: Components['pre'] = ({ node, children }) => {
  const code = node.children[0];
  if (
    code?.type === 'element' &&
    code.tagName === 'code' &&
    String(code.properties?.className).toLowerCase() === 'language-mermaid'
  ) {
    const text = code.children[0];
    if (text?.type === 'text') return <MermaidDiagram source={text.value} />;
  }
  return <pre>{children}</pre>;
};

export default MarkdownBlock;
