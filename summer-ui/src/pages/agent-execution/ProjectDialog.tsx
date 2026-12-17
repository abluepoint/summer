import React, { useState } from 'react';
import { Alert, Button, Modal } from '@arco-design/web-react';
import { useDirectory } from '../platform/directory';
import { FolderPicker, RepositoryDirectory } from '../platform/FolderPicker';

export type ProjectRuntime = {
  id: string;
  name: string;
  workspace: string;
  repositoryId?: string;
  repositoryDirectory?: string;
};
export type Project = {
  id: string;
  name: string;
  runtimeId: string;
  localDirectory: string;
  repositoryId: string;
  repositoryDirectory: string;
  version: number;
  codexProjectId?: string;
};

export function isDynamicProject(project?: Project) {
  return !!project?.codexProjectId && project.version === 0;
}

export default function ProjectDialog({
  initial,
  runtimes,
  preferred,
  base,
  container,
  save,
  remove,
  close,
}: {
  initial?: Project;
  runtimes: ProjectRuntime[];
  preferred?: ProjectRuntime;
  base: string;
  container: () => Element;
  save: (values: Omit<Project, 'id'>) => Promise<void>;
  remove: () => Promise<void>;
  close: () => void;
}) {
  const dynamic = isDynamicProject(initial);
  const [runtimeId, setRuntime] = useState(
    initial?.runtimeId || preferred?.id || ''
  );
  const runtime = runtimes.find((item) => item.id === runtimeId);
  const [local, setLocal] = useState(
    initial?.localDirectory || runtime?.workspace || ''
  );
  const [repository, setRepository] = useState(
    initial?.repositoryId || runtime?.repositoryId || ''
  );
  const [folder, setFolder] = useState(
    initial?.repositoryDirectory ?? runtime?.repositoryDirectory ?? ''
  );
  const [name, setName] = useState(initial?.name || '');
  const [busy, setBusy] = useState(false);
  const [deleting, setDeleting] = useState(false);
  const [error, setError] = useState('');
  async function submit() {
    if (busy) return;
    setBusy(true);
    setError('');
    try {
      if (deleting) await remove();
      else
        await save({
          name: name.trim(),
          runtimeId,
          localDirectory: local,
          repositoryId: repository,
          repositoryDirectory: folder,
          version: initial?.version || 0,
        });
      close();
    } catch (err) {
      setError(err.message || '保存失败，请重试');
      setBusy(false);
    }
  }

  return (
    <Modal
      title={deleting ? '移除项目' : dynamic ? '配置同步目录' : initial ? '编辑项目' : '创建项目'}
      visible
      focusLock
      autoFocus
      getPopupContainer={container}
      style={{ maxWidth: 'calc(100vw - 24px)' }}
      maskClosable={false}
      onCancel={() => !busy && close()}
      footer={null}
    >
      {error && <Alert type="error" content={error} />}
      <form
        className="execution-project-form"
        onSubmit={(event) => {
          event.preventDefault();
          void submit();
        }}
      >
        {deleting ? (
          <p>
            移除「{initial.name}」的目录映射？
            {initial.codexProjectId
              ? '原始会话保留在本机 Codex。'
              : '已有会话仍可在最近会话中打开。'}
          </p>
        ) : (
          <>
            <label>
              项目名称
              <input
                autoFocus
                required
                maxLength={120}
                value={name}
                disabled={busy || dynamic}
                onChange={(event) => setName(event.target.value)}
              />
            </label>
            <label>
              运行时
              <select
                required
                value={runtimeId}
                disabled={busy || !!initial?.codexProjectId}
                onChange={(event) => {
                  const next = runtimes.find(
                    (item) => item.id === event.target.value
                  );
                  setRuntime(next.id);
                  setLocal(next.workspace);
                  setRepository(next.repositoryId || '');
                  setFolder(next.repositoryDirectory || '');
                }}
              >
                {!runtime && (
                  <option value={runtimeId}>
                    {runtimeId ? '原运行时不可用' : '暂无可用运行时'}
                  </option>
                )}
                {runtimes.map((item) => (
                  <option key={item.id} value={item.id}>
                    {item.name}
                  </option>
                ))}
              </select>
            </label>
            <fieldset>
              <legend>运行时本机文件夹</legend>
              {initial?.codexProjectId ? (
                local
              ) : runtime ? (
                <FolderPicker
                  key={runtimeId}
                  folder={local}
                  root={runtime.workspace}
                  apiBase={base}
                  requestPath={
                    '/projects/folders?' +
                    new URLSearchParams({ runtimeId, localDirectory: local })
                  }
                  disabled={busy}
                  onChange={setLocal}
                  label="进入本机子目录"
                />
              ) : (
                local || '请先选择运行时'
              )}
            </fieldset>
            <RepositoryMapping
              runtime={runtime}
              repository={repository}
              folder={folder}
              busy={busy}
              setRepository={setRepository}
              setFolder={setFolder}
            />
          </>
        )}
        <div className="execution-project-actions">
          {initial && !dynamic && !deleting && (
            <Button
              type="text"
              status="danger"
              disabled={busy}
              onClick={() => setDeleting(true)}
            >
              移除项目
            </Button>
          )}
          <Button
            disabled={busy}
            onClick={() => (deleting ? setDeleting(false) : close())}
          >
            取消
          </Button>
          <Button
            type="primary"
            htmlType="submit"
            loading={busy}
            status={deleting ? 'danger' : undefined}
            disabled={
              !deleting && (!name.trim() || !runtime || !repository || !local)
            }
          >
            {deleting ? '确认移除' : initial ? '保存' : '创建项目'}
          </Button>
        </div>
      </form>
    </Modal>
  );
}

export function RepositoryMapping({
  runtime,
  repository,
  folder,
  busy,
  setRepository,
  setFolder,
}: {
  runtime?: ProjectRuntime;
  repository: string;
  folder: string;
  busy: boolean;
  setRepository: (value: string) => void;
  setFolder: (value: string) => void;
}) {
  const repositories =
    useDirectory<{ id: string; name: string }[]>('/file-repositories');
  const choices = [...(repositories.data || [])];
  if (repository && !choices.some((item) => item.id === repository))
    choices.push({
      id: repository,
      name:
        runtime?.repositoryId === repository
          ? '运行时绑定的存储库'
          : '已保存的存储库',
    });

  return (
    <>
      <label>
        文件存储库
        <select
          required
          value={repository}
          disabled={busy}
          onChange={(event) => {
            setRepository(event.target.value);
            setFolder(
              event.target.value === runtime?.repositoryId
                ? runtime.repositoryDirectory || ''
                : ''
            );
          }}
        >
          <option value="" disabled>
            选择存储库
          </option>
          {choices.map((item) => (
            <option key={item.id} value={item.id}>
              {item.name}
            </option>
          ))}
        </select>
      </label>
      {repositories.error && !runtime?.repositoryId && (
        <Alert type="warning" content={repositories.error} />
      )}
      {repository && (
        <fieldset>
          <legend>存储库同步目录</legend>
          {repositories.data ? (
            <RepositoryDirectory
              key={repository}
              repositoryId={repository}
              folder={folder}
              disabled={busy}
              onChange={setFolder}
            />
          ) : (
            '/' + folder
          )}
        </fieldset>
      )}
    </>
  );
}
