import React, { useEffect, useRef, useState } from 'react';
import { Alert, Button, Empty, Modal, Spin } from '@arco-design/web-react';
import {
  IconFile,
  IconFolder,
  IconRefresh,
  IconUpload,
} from '@arco-design/web-react/icon';
import { api } from './api';
import type { Project } from './ProjectDialog';
import './projectFiles.less';

type Entry = {
  name: string;
  directory: boolean;
  size: number;
  modifiedAtMillis: number;
};
type Preview = { entry: Entry; text?: string; truncated: boolean };
type Chunk = { entry: Entry; content: string; offset: number; more: boolean };

async function download(url: string, entry: Entry, signal: AbortSignal) {
  // Keep browser memory bounded, and never assemble ranges from different revisions.
  if (entry.size > 64 * 1024 * 1024)
    throw new Error('超过 64 MiB，请使用客户端同步');
  const chunks: BlobPart[] = [];
  let offset = 0;
  do {
    const part = await api<Chunk>(
      url + '&offset=' + offset,
      'get',
      undefined,
      signal
    );
    const bytes = Uint8Array.from(atob(part.content), (c) => c.charCodeAt(0));
    if (
      part.offset !== offset ||
      entry.size !== part.entry.size ||
      part.entry.name !== entry.name ||
      entry.modifiedAtMillis !== part.entry.modifiedAtMillis ||
      (part.more && !bytes.length) ||
      offset + bytes.length > entry.size ||
      part.more !== offset + bytes.length < entry.size
    ) {
      throw new Error('文件已变化，请刷新后重试');
    }
    chunks.push(bytes);
    offset += bytes.length;
  } while (offset < entry.size);
  saveBlob(entry.name, new Blob(chunks, { type: 'application/octet-stream' }));
}

function saveBlob(name: string, blob: Blob) {
  const link = document.createElement('a');
  link.href = URL.createObjectURL(blob);
  link.download = name;
  link.click();
  window.setTimeout(() => URL.revokeObjectURL(link.href), 1000);
}

export default function ProjectFilesDialog({
  base,
  project,
  enterprise,
  close,
  container,
}: {
  base: string;
  project: Project;
  enterprise: string;
  close: () => void;
  container: () => HTMLElement;
}) {
  const root = base + '/projects/' + project.id + '/files';
  const [folder, setFolder] = useState('');
  const [rows, setRows] = useState<Entry[]>([]);
  const [error, setError] = useState('');
  const [preview, setPreview] = useState<Preview>();
  const [busy, setBusy] = useState(true);
  const [waiting, setWaiting] = useState(false);
  useEffect(() => {
    if (!busy) {
      setWaiting(false);
      return;
    }
    const timer = window.setTimeout(() => setWaiting(true), 3000);
    return () => window.clearTimeout(timer);
  }, [busy]);
  const [reload, setReload] = useState(0);
  const upload = useRef<HTMLInputElement>(null);
  const pending = useRef<AbortController>();
  const entries = root + '?' + new URLSearchParams({ folder });
  const child = (name: string) => (folder ? folder + '/' + name : name);

  function exportConfig() {
    const template = {
      server: window.location.origin,
      tenantId: enterprise,
      projectId: project.id,
      runtimeId: project.runtimeId,
      localDirectory: project.localDirectory,
      repositoryId: project.repositoryId,
      repositoryDirectory: project.repositoryDirectory,
      mode: 'upload',
      exclude: [],
    };
    saveBlob(
      'summer-sync.json',
      new Blob([JSON.stringify(template, null, 2)], {
        type: 'application/json',
      })
    );
  }

  async function run(action: (signal: AbortSignal) => Promise<void>) {
    const task = new AbortController();
    pending.current?.abort();
    pending.current = task;
    setError('');
    setBusy(true);
    try {
      await action(task.signal);
    } catch (e) {
      if (!task.signal.aborted) {
        setError(
          e.code === 30000
            ? '当前运行时找不到该项目，请刷新项目列表'
            : e.message || '无法访问项目文件'
        );
      }
    } finally {
      if (!task.signal.aborted) setBusy(false);
    }
  }
  useEffect(() => {
    setRows([]);
    void run(async (signal) => {
      const data = await api<Entry[]>(entries, 'get', undefined, signal);
      if (!signal.aborted) setRows(data);
    });
    return () => pending.current?.abort();
  }, [entries, reload]);

  return (
    <Modal
      title={'项目文件 · ' + project.name}
      visible
      focusLock
      autoFocus
      getPopupContainer={container}
      style={{ width: 680, maxWidth: 'calc(100vw - 24px)' }}
      maskClosable={false}
      onCancel={close}
      footer={null}
    >
      <div className="execution-project-files">
        <div className="file-tools">
          <Button
            size="small"
            disabled={busy || (!folder && !preview)}
            onClick={() =>
              preview
                ? setPreview(undefined)
                : setFolder(folder.split('/').slice(0, -1).join('/'))
            }
          >
            返回
          </Button>
          <strong>
            {'/' + (preview ? child(preview.entry.name) : folder)}
          </strong>
          {!preview && (
            <>
              <Button
                size="small"
                disabled={busy}
                icon={<IconRefresh />}
                aria-label="刷新项目文件"
                onClick={() => setReload((n) => n + 1)}
              />
              <Button
                size="small"
                disabled={busy}
                icon={<IconUpload />}
                onClick={() => upload.current?.click()}
              >
                上传
              </Button>
              {project.repositoryId && (
                <Button
                  size="small"
                  onClick={exportConfig}
                  disabled={!project.repositoryDirectory}
                  title={
                    project.repositoryDirectory
                      ? '下载不含凭据的客户端配置模板'
                      : '请先在编辑项目中选择存储库子目录'
                  }
                >
                  同步配置
                </Button>
              )}
              <input
                type="file"
                hidden
                ref={upload}
                onChange={(event) => {
                  const file = event.target.files?.[0];
                  event.target.value = '';
                  if (!file) return;
                  void run(async (signal) => {
                    if (file.size > 8 * 1024 * 1024)
                      throw new Error('单次上传不能超过 8 MiB');
                    const data = new FormData();
                    data.append('file', file);
                    await api(entries, 'post', data, signal);
                    if (!signal.aborted) setReload((n) => n + 1);
                  });
                }}
              />
            </>
          )}
        </div>
        {error && <Alert type="error" content={error} />}
        {busy && (
          <Spin
            tip={
              waiting
                ? '等待文件代理响应，请确认客户端已启动'
                : '正在访问项目文件'
            }
          />
        )}
        {preview ? (
          <>
            {preview.truncated && <Alert content="仅显示前 64 KiB" />}
            <pre>{preview.text ?? '该文件不支持文本预览，请返回后下载。'}</pre>
          </>
        ) : (
          <>
            {!busy && !error && !rows.length && (
              <Empty description="此目录为空" />
            )}
            {rows.map((entry) => {
              const query =
                '?' + new URLSearchParams({ key: child(entry.name) });
              return (
                <div className="file-entry" key={entry.name}>
                  {entry.directory ? <IconFolder /> : <IconFile />}
                  <button
                    type="button"
                    disabled={busy}
                    title={entry.name}
                    onClick={() => {
                      if (entry.directory) setFolder(child(entry.name));
                      else
                        void run(async (signal) => {
                          const data = await api<Preview>(
                            root + '/preview' + query,
                            'get',
                            undefined,
                            signal
                          );
                          if (!signal.aborted) setPreview(data);
                        });
                    }}
                  >
                    {entry.name}
                  </button>
                  {!entry.directory && (
                    <>
                      <small>{entry.size.toLocaleString()} B</small>
                      <Button
                        size="small"
                        type="text"
                        disabled={busy}
                        onClick={() =>
                          run((signal) =>
                            download(root + '/read' + query, entry, signal)
                          )
                        }
                      >
                        下载
                      </Button>
                    </>
                  )}
                </div>
              );
            })}
          </>
        )}
      </div>
    </Modal>
  );
}
