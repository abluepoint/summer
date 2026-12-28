import React, { useState } from 'react';
import { Alert, Button, Modal } from '@arco-design/web-react';
import { useDirectory } from '../platform/directory';
import { FolderPicker, RepositoryDirectory } from '../platform/FolderPicker';

export type ProjectRuntime = {
  id: string;
  name: string;
  workspace: string;
  provider?: string;
  capabilities?: {
    desktopHistory: boolean;
    modelSelection: boolean;
    imageInput: boolean;
    permissionPolicies: string[];
  };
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
  archived?: boolean;
};

export type ProjectAction = 'archive' | 'restore' | 'remove';
const actions = { archive: '归档', restore: '恢复', remove: '移除' };

export function isDynamicProject(project?: Project) {
  return !!project?.codexProjectId && project.version === 0;
}

export default function ProjectDialog({
  initial,
  action,
  runtimes,
  preferred,
  base,
  container,
  save,
  remove,
  close,
}: {
  initial?: Project;
  action?: ProjectAction;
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
  const [confirm, setConfirm] = useState(action);
  const [error, setError] = useState('');
  // Native projects may have a separate, exact directory grant. The ordinary
  // folder browser is scoped to the default execution workspace.
  const externalProject =
    initial &&
    runtime?.capabilities?.desktopHistory === false &&
    runtime.id === initial.runtimeId &&
    local !== runtime.workspace &&
    !local.startsWith(runtime.workspace.replace(/\/$/, '') + '/');
  async function submit() {
    if (busy) return;
    setBusy(true);
    setError('');
    try {
      if (confirm === 'remove') await remove();
      else if (confirm) {
        const {
          name,
          runtimeId,
          localDirectory,
          repositoryId,
          repositoryDirectory,
          version,
        } = initial;
        await save({
          name,
          runtimeId,
          localDirectory,
          repositoryId,
          repositoryDirectory,
          version,
          archived: confirm === 'archive',
        });
      } else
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
      title={
        confirm
          ? actions[confirm] + '项目'
          : dynamic
          ? '配置同步目录'
          : initial
          ? '编辑项目'
          : '创建项目'
      }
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
        {confirm ? (
          <p>
            {actions[confirm]}「{initial.name}」？
            {confirm === 'archive'
              ? '项目将从侧栏收起，保留目录映射和历史会话。恢复后可继续执行。'
              : confirm === 'restore'
              ? '项目将按原目录映射重新显示在侧栏。'
              : '仅移除 Summer 目录映射，不删除本机文件、存储库文件或会话记录。' +
                (initial.codexProjectId
                  ? 'Codex 自动发现的项目仍可能显示。'
                  : '')}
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
              {initial?.codexProjectId || externalProject ? (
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
          {initial && !dynamic && !confirm && (
            <Button
              type="text"
              status="danger"
              disabled={busy}
              onClick={() => setConfirm('remove')}
            >
              移除项目
            </Button>
          )}
          <Button
            disabled={busy}
            onClick={() => {
              if (confirm && !action) {
                setConfirm(undefined);
                setError('');
              } else close();
            }}
          >
            取消
          </Button>
          <Button
            type="primary"
            htmlType="submit"
            loading={busy}
            status={confirm === 'remove' ? 'danger' : undefined}
            disabled={
              !confirm && (!name.trim() || !runtime || !repository || !local)
            }
          >
            {confirm
              ? '确认' + actions[confirm]
              : initial
              ? '保存'
              : '创建项目'}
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
