import React, { useEffect, useState } from 'react';
import { Alert, Button, Modal, Spin } from '@arco-design/web-react';
import {
  isDynamicProject,
  Project,
  ProjectRuntime,
  RepositoryMapping,
} from './ProjectDialog';
import { api } from './api';

type Source = { id: string; name: string; roots: string[]; runtimeId: string };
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
  const [filter, setFilter] = useState('');
  const runtimeIds = runtimes.map((item) => item.id).join(',');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [attempt, retry] = useState(0);
  const [completed, setCompleted] = useState<string[]>([]);
  const [failed, setFailed] = useState<string[]>([]);
  useEffect(() => {
    const request = new AbortController();
    setError('');
    setFailed([]);
    setSources(undefined);
    const ids = runtimeIds.split(',');
    Promise.all(
      ids.map(async (id) => {
        const url =
          base +
          '/projects/codex' +
          (id ? '?runtimeId=' + encodeURIComponent(id) : '');
        try {
          const rows = await api<Omit<Source, 'runtimeId'>[]>(
            url,
            'get',
            undefined,
            request.signal
          );
          return rows.map((row) => ({ ...row, runtimeId: id }));
        } catch {
          if (!request.signal.aborted) setFailed((prev) => [...prev, id]);
          return [];
        }
      })
    ).then((lists) => {
      if (!request.signal.aborted) setSources(lists.flat());
    });
    return () => request.abort();
  }, [base, runtimeIds, attempt]);

  const catalog = new Map<string, Source>();
  for (const source of sources || []) {
    if (filter && source.runtimeId !== filter) continue;
    const current = catalog.get(source.id);
    if (
      !current ||
      (source.roots.length &&
        (!current.roots.length || source.runtimeId === preferred?.id))
    ) {
      catalog.set(source.id, source);
    }
  }
  const importedIds = new Set([
    ...completed,
    ...projects
      .filter((project) => !isDynamicProject(project))
      .map((project) => project.codexProjectId),
  ]);
  const rank = (source: Source) =>
    importedIds.has(source.id) ? 1 : source.roots.length ? 0 : 2;
  const visible = Array.from(catalog.values()).sort(
    (a, b) => rank(a) - rank(b)
  );

  function toggle(source: Source) {
    const runtimeId = source.runtimeId;
    const runtime = runtimes.find((r) => r.id === runtimeId);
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
          (sources?.find((s) => s.id === id)?.name || '项目') +
            ' · ' +
            failure.message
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
      title="从 Codex 导入项目"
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
        <p>导入仅保存目录映射，不会传输文件。动态项目可直接从项目菜单访问文件。</p>
        {error && <Alert type="error" content={error} />}
        {!!failed.length && (
          <Alert
            type="error"
            content={
              '项目加载失败 · ' +
              failed
                .map(
                  (id) =>
                    runtimes.find((r) => r.id === id)?.name || '本机 Codex'
                )
                .join('、')
            }
            action={
              <Button
                htmlType="button"
                disabled={busy}
                onClick={() => retry((n) => n + 1)}
              >
                重试
              </Button>
            }
          />
        )}
        {!!runtimes.length && (
          <label>
            运行时
            <select
              value={filter}
              disabled={busy || !!Object.keys(selected).length}
              onChange={(event) => setFilter(event.target.value)}
            >
              <option value="">全部运行时</option>
              {runtimes.map((r) => (
                <option value={r.id} key={r.id}>
                  {r.name}
                </option>
              ))}
            </select>
          </label>
        )}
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
        {!sources && <Spin />}
        {sources && (
          <fieldset className="execution-import-list">
            <legend>本机项目（{catalog.size}）</legend>
            {!catalog.size && !failed.length && <p>本机 Codex 暂无项目</p>}
            {visible.map((source) => {
              const runtime = runtimes.find(
                (item) => item.id === source.runtimeId
              );
              const mapping = selected[source.id];
              const done = importedIds.has(source.id);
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
                    {runtime && runtimes.length > 1 && (
                      <small>{runtime.name}</small>
                    )}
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
                      {source.roots.join(' · ') ||
                        (done
                          ? '当前运行时无可访问的项目目录'
                          : '无可访问的项目目录，暂不可导入')}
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
              !sources ||
              !Object.keys(selected).length ||
              Object.entries(selected).some(
                ([id, m]) =>
                  !sources?.some(
                    (s) =>
                      s.id === id &&
                      s.runtimeId === m.runtimeId &&
                      s.roots.includes(m.localDirectory)
                  )
              ) ||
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
