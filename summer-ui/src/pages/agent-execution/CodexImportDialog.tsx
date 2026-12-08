import React, { useEffect, useState } from 'react';
import { Alert, Button, Modal, Spin } from '@arco-design/web-react';
import { Project, ProjectRuntime, RepositoryMapping } from './ProjectDialog';
import { api } from './api';

type Source = { id: string; name: string; roots: string[] };
type Mapping = Pick<
  Project,
  'runtimeId' | 'localDirectory' | 'repositoryId' | 'repositoryDirectory'
>;

export default function CodexImportDialog({
  base,
  projects,
  runtimes,
  preferred,
  container,
  close,
  changed,
}: {
  base: string;
  projects: Project[];
  runtimes: ProjectRuntime[];
  preferred?: ProjectRuntime;
  container: () => Element;
  close: () => void;
  changed: () => void;
}) {
  const [sources, setSources] = useState<Source[]>();
  const [selected, setSelected] = useState<Record<string, Mapping>>({});
  const [runtimeId, setRuntime] = useState(preferred?.id || '');
  const runtime = runtimes.find((r) => r.id === runtimeId);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [attempt, retry] = useState(0);
  const [completed, setCompleted] = useState<string[]>([]);
  useEffect(() => {
    const request = new AbortController();
    setError('');
    api<Source[]>(base + '/projects/codex', 'get', undefined, request.signal)
      .then((rows) => {
        if (!request.signal.aborted) setSources(rows);
      })
      .catch((err) => {
        if (!request.signal.aborted) setError(err.message);
      });
    return () => request.abort();
  }, [base, attempt]);
  function toggle(source: Source) {
    setSelected((previous) => {
      const next = { ...previous };
      if (next[source.id]) delete next[source.id];
      else
        next[source.id] = {
          runtimeId,
          localDirectory: source.roots[0],
          repositoryId: runtime?.repositoryId || '',
          repositoryDirectory: runtime?.repositoryDirectory || '',
        };
      return next;
    });
  }
  function update(id: string, patch: Partial<Mapping>) {
    setSelected((previous) => ({
      ...previous,
      [id]: { ...previous[id], ...patch },
    }));
  }
  async function submit() {
    if (busy) return;
    setBusy(true);
    setError('');
    const imported: string[] = [];
    const errors: string[] = [];
    for (const [id, mapping] of Object.entries(selected)) {
      try {
        await api<Project>(base + '/projects/codex/' + id, 'put', mapping);
        imported.push(id);
      } catch (failure) {
        errors.push(
          sources.find((s) => s.id === id).name + ' · ' + failure.message
        );
      }
    }
    if (imported.length) {
      setCompleted((previous) => [...previous, ...imported]);
      setSelected((previous) =>
        Object.fromEntries(
          Object.entries(previous).filter(([id]) => !imported.includes(id))
        )
      );
      changed();
    }
    setBusy(false);
    if (errors.length) setError(errors.join('；'));
    else close();
  }
  return (
    <Modal
      title="从本机 Codex 导入"
      visible
      focusLock
      autoFocus
      getPopupContainer={container}
      style={{ maxWidth: 'calc(100vw - 24px)' }}
      maskClosable={false}
      onCancel={() => !busy && close()}
      footer={null}
    >
      <form
        className="execution-project-form execution-import-form"
        onSubmit={(event) => {
          event.preventDefault();
          void submit();
        }}
      >
        <p>勾选项目并配置存储库目录。导入后可查看原有会话，仅保存目录映射。</p>
        {error && (
          <Alert
            type="error"
            content={error}
            action={
              !sources && (
                <Button onClick={() => retry((n) => n + 1)}>重试</Button>
              )
            }
          />
        )}
        <label>
          运行时
          <select
            required
            value={runtimeId}
            disabled={busy || !!Object.keys(selected).length}
            onChange={(event) => setRuntime(event.target.value)}
          >
            {!runtime && <option value="">请选择可用运行时</option>}
            {runtimes.map((r) => (
              <option value={r.id} key={r.id}>
                {r.name}
              </option>
            ))}
          </select>
        </label>
        {!runtimes.length && (
          <Alert
            type="info"
            content="等待本机运行时上线后即可选择项目。"
            action={
              <Button size="mini" onClick={changed}>
                刷新运行时
              </Button>
            }
          />
        )}
        {!sources && !error && <Spin />}
        {sources && (
          <fieldset className="execution-import-list">
            <legend>本机项目</legend>
            {!sources.length && <p>本机 Codex 暂无项目</p>}
            {sources.map((source) => {
              const mapping = selected[source.id];
              const done =
                completed.includes(source.id) ||
                projects.some((p) => p.codexProjectId === source.id);
              return (
                <div key={source.id} className="execution-import-item">
                  <label className="execution-import-choice">
                    <input
                      type="checkbox"
                      checked={!!mapping || done}
                      disabled={
                        done || busy || !source.roots.length || !runtime
                      }
                      onChange={() => toggle(source)}
                    />
                    <span>{source.name}</span>
                    {done && <small>已导入</small>}
                  </label>
                  {mapping ? (
                    <>
                      <label>
                        运行时本机文件夹
                        <select
                          value={mapping.localDirectory}
                          disabled={busy}
                          onChange={(event) =>
                            update(source.id, {
                              localDirectory: event.target.value,
                            })
                          }
                        >
                          {source.roots.map((root) => (
                            <option key={root}>{root}</option>
                          ))}
                        </select>
                      </label>
                      <RepositoryMapping
                        runtime={runtime}
                        busy={busy}
                        repository={mapping.repositoryId}
                        folder={mapping.repositoryDirectory}
                        setRepository={(repositoryId) =>
                          update(source.id, { repositoryId })
                        }
                        setFolder={(repositoryDirectory) =>
                          update(source.id, { repositoryDirectory })
                        }
                      />
                    </>
                  ) : (
                    <small>
                      {source.roots.join(' · ') || '未配置本机文件夹'}
                    </small>
                  )}
                </div>
              );
            })}
          </fieldset>
        )}
        <div className="execution-project-actions">
          <Button disabled={busy} onClick={close}>
            取消
          </Button>
          <Button
            type="primary"
            htmlType="submit"
            loading={busy}
            disabled={
              !Object.keys(selected).length ||
              Object.values(selected).some((m) => !m.repositoryId)
            }
          >
            导入所选项目
            {Object.keys(selected).length
              ? '（' + Object.keys(selected).length + '）'
              : ''}
          </Button>
        </div>
      </form>
    </Modal>
  );
}
