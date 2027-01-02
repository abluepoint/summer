import React from 'react';
import TurnFileLink, { ImagePlaceholder } from './TurnFileLink';
import { sha256 } from 'js-sha256';
import type { Element, Root } from 'hast';
import ReactMarkdown, { Components } from 'react-markdown';
import remarkGfm from 'remark-gfm';
import MarkdownBlock from './MarkdownBlock';
import TurnVisualization from './TurnVisualization';
import type { Step } from './RecentSteps';

const imageSuffix = /\.(png|jpe?g|webp|gif)$/i;
const documentSuffix =
  /\.(zip|txt|svg|drawio|docx?|xlsx?|pptx?|pdf|md|markdown|html?)$/i;

function isLocalFileLink(uri: string, roots: string[]) {
  if (!uri || uri.startsWith('//') || /^[?#]/.test(uri)) return false;
  if (/^(?:file|sandbox):\/|^[a-z]:[/\\]/i.test(uri)) return true;
  if (/^[\w+.-]+:/.test(uri.replace(/:\d+(?::\d+)?(?:#.*)?$/, '')))
    return false;
  if (!uri.startsWith('/')) return true;
  try {
    const path = decodeURIComponent(uri);
    return (
      imageSuffix.test(path.split(/[?#]/)[0]) ||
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

// Use the decoded Markdown target only for matching the published output.
function localOutput(uri: string, workspace?: string) {
  let link: string;
  try {
    link = decodeURIComponent(uri.split(/[?#]/)[0]);
  } catch {
    return;
  }
  const name = link.split(/[/\\]/).pop();
  if (!name || /[\x00-\x1f<>:"|?*]/.test(name)) return;
  const image = imageSuffix.test(name);
  if (!image && !documentSuffix.test(name)) return;
  const path = link.replace(/^(?:file:\/\/|sandbox:)/, '');
  const root = workspace && workspace.replace(/\/$/, '') + '/';
  const relative =
    root && path.startsWith(root) ? path.slice(root.length) : path;
  const external = relative.startsWith('/');
  const allowed =
    (image || !external) &&
    !path.startsWith('//') &&
    !/[\\:]/.test(relative) &&
    !relative.split('/').some((part) => part.startsWith('.') && part !== '.');
  return { name, image, link, relative, external, allowed };
}

// Codex Desktop writes literal paths here. Convert only output citations into
// local targets and keep source references as plain filenames.
function expandCitations(parent: Element) {
  const pattern =
    /:codex-file-citation\{path="([^"\r\n]+)"[ \t]+purpose="(source|output)"\}/g;
  parent.children = parent.children.flatMap((child) => {
    if (child.type !== 'text' || !child.value.includes(':codex-file-citation'))
      return [child];
    const parts: Element['children'] = [];
    let offset = 0;
    let match: RegExpExecArray;
    while ((match = pattern.exec(child.value))) {
      const [, path, purpose] = match;
      const name = path.split(/[/\\]/).pop();
      parts.push({
        type: 'text',
        value: child.value.slice(offset, match.index),
      });
      if (purpose === 'output' && name) {
        parts.push({
          type: 'element',
          tagName: 'a',
          properties: { href: encodeURIComponent(path) },
          data: { local: true },
          children: [{ type: 'text', value: name }],
        });
      } else {
        parts.push({ type: 'text', value: name });
      }
      offset = pattern.lastIndex;
    }
    parts.push({ type: 'text', value: child.value.slice(offset) });
    return parts;
  });
}

function visualizationReference(raw: string) {
  try {
    const { path, mode, title } = JSON.parse(raw);
    if (
      typeof path !== 'string' ||
      !/^\/[^\\:\x00-\x1f]+\.html$/i.test(path) ||
      path
        .slice(1)
        .split('/')
        .some((part) => !part || part === '.' || part === '..') ||
      (mode !== undefined && mode !== 'wide')
    )
      return;
    return {
      path,
      wide: mode === 'wide',
      title:
        typeof title === 'string' && title.trim() ? title.trim() : '交互预览',
    };
  } catch {
    return;
  }
}

// Only ordinary answer paragraphs can contain a standalone reference.
// Do not interpret examples in code or targets inside other links.
function expandVisualizations(paragraph: Element, base: string) {
  paragraph.children = paragraph.children.flatMap((child) => {
    if (child.type !== 'text' || !child.value.includes('visualize\ue202'))
      return [child];
    const parts: Element['children'] = [];
    let offset = 0;
    const pattern =
      /^ {0,3}\ue200?visualize\ue202([^\r\n\ue201]+)\ue201[ \t]*$/gm;
    let match: RegExpExecArray;
    while ((match = pattern.exec(child.value))) {
      const ref = visualizationReference(match[1]);
      if (!ref) continue;
      parts.push(
        { type: 'text', value: child.value.slice(offset, match.index) },
        {
          type: 'element',
          tagName: 'span',
          data: {
            visualization: ref,
            url: base + 'files/file-' + sha256('visualize:' + ref.path),
          },
          children: [],
        }
      );
      offset = match.index + match[0].length;
    }
    parts.push({ type: 'text', value: child.value.slice(offset) });
    return parts;
  });
}

// Suppress a second download link for an embedded picture, including its list marker.
function removeDuplicates(parent: Root | Element, duplicates: Set<Element>) {
  let removed = false;
  const kept = [];
  for (const child of parent.children) {
    if (
      child.type === 'element' &&
      (duplicates.has(child) || removeDuplicates(child, duplicates))
    ) {
      removed = true;
      continue;
    }
    if (removed && child.type === 'text' && !kept.length)
      child.value = child.value.replace(/^\s*[·|、]\s*/, '');
    kept.push(child);
  }
  if (!removed) return false;
  const last = kept[kept.length - 1];
  if (last?.type === 'text')
    last.value = last.value.replace(/\s*[·|、]\s*$/, '');
  parent.children = kept;
  return kept.every((child) => child.type === 'text' && !child.value.trim());
}

function linkOutputs(
  roots: string[],
  images: Step[],
  base: string,
  completed: boolean,
  resolvingImages: boolean
) {
  return () => (tree: Root) => {
    const pictures = new Map<string, Element>();
    const duplicates = new Set<Element>();
    const externalImages = new Map<string, Element>();
    function scan(parent: Root | Element) {
      if (parent.type === 'element') {
        if (parent.tagName === 'code' || parent.tagName === 'pre') return;
        expandCitations(parent);
      }
      for (const node of parent.children) {
        if (node.type !== 'element') continue;
        if (node.tagName !== 'a' && node.tagName !== 'img') {
          if (completed && parent.type === 'root' && node.tagName === 'p')
            expandVisualizations(node, base);
          scan(node);
          continue;
        }
        const uri = String(node.properties?.href || node.properties?.src || '');
        if (!isLocalFileLink(uri, roots)) continue;
        node.data = { ...node.data, local: true, resolvingImages };
        if (!completed) continue;
        const file = localOutput(uri, roots[0]);
        if (!file) continue;
        const { name, image, link, relative, external, allowed } = file;
        const embedded = node.tagName === 'img';
        if (image) {
          const targets = external ? externalImages : pictures;
          const previous = targets.get(relative);
          if (previous) {
            if (!embedded || previous.tagName === 'img') {
              duplicates.add(node);
              continue;
            }
            duplicates.add(previous);
          }
          targets.set(relative, node);
        }
        if (!allowed && !image) continue;
        node.data = { ...node.data, name, image };
        if (allowed)
          node.data.url =
            base + (image ? 'images/shot-' : 'files/file-') + sha256(link);
      }
    }
    scan(tree);
    // A single generated image can also have a sandbox link. Prefer its
    // native ID and avoid fetching a second copy while steps are loading.
    if (
      externalImages.size === 1 &&
      !pictures.size &&
      (resolvingImages || images.length === 1)
    ) {
      const node = Array.from(externalImages.values())[0];
      node.data.url = resolvingImages
        ? undefined
        : base + 'images/' + encodeURIComponent(images[0].stepId);
    } else {
      images.forEach((image, i) => {
        tree.children.push({
          type: 'element',
          tagName: 'a',
          data: {
            image: true,
            url: base + 'images/' + encodeURIComponent(image.stepId),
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
    }
    if (duplicates.size) removeDuplicates(tree, duplicates);
  };
}

function output(node: Element, label: React.ReactNode) {
  if (node.tagName === 'img' && node.data?.local && !node.data.url) {
    if (node.data.resolvingImages) {
      return (
        <span className="execution-output execution-inline-image">
          <span className="execution-thumbnail">
            <span className="execution-image-slot">
              <ImagePlaceholder />
            </span>
          </span>
          <span className="execution-output-row">{label}</span>
        </span>
      );
    }
    return (
      <span className="execution-missing-image">
        <ImagePlaceholder unavailable />
        {label}
      </span>
    );
  }
  if (!node.data?.url) return <>{label}</>;
  const url = String(node.data.url);
  return (
    <TurnFileLink
      key={url}
      url={url}
      name={String(node.data.name)}
      image={!!node.data.image}
      preview={node.tagName === 'img'}
    >
      {label}
    </TurnFileLink>
  );
}

const components: Components = {
  pre: MarkdownBlock,
  span: ({ node, children }) => {
    const ref = node.data?.visualization as ReturnType<
      typeof visualizationReference
    >;
    if (!ref) return <span>{children}</span>;
    const url = node.data.url as string;
    return (
      <TurnVisualization
        key={url}
        url={url}
        title={ref.title}
        wide={ref.wide}
      />
    );
  },
  img: ({ node, alt }) => output(node, alt || '图片'),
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
  resolvingImages,
  roots,
}: {
  turn: { id: string; text: string; status: string };
  sessionUrl: string;
  images: Step[];
  resolvingImages: boolean;
  roots: string[];
}) {
  if (!turn.text && !images.length) return null;
  const base = sessionUrl + '/turns/' + encodeURIComponent(turn.id) + '/';
  return (
    <div className="execution-answer">
      <ReactMarkdown
        skipHtml
        remarkPlugins={[remarkGfm]}
        rehypePlugins={[
          linkOutputs(
            roots,
            images,
            base,
            turn.status === 'SUCCEEDED',
            resolvingImages
          ),
        ]}
        components={components}
      >
        {turn.text || ''}
      </ReactMarkdown>
    </div>
  );
}
