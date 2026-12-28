import React, { useEffect, useState } from 'react';
import { Alert, Button, Modal, Spin } from '@arco-design/web-react';
import {
  isDynamicProject,
  Project,
  ProjectRuntime,
  RepositoryMapping,
} from './ProjectDialog';
import {
  catalogKey,
  directoryId,
  initialMapping,
  Mapping,
  runtimeProjects,
  saveImportedProject,
  Source,
} from './runtimeProjects';

export default function RuntimeImportDialog({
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
  changed: (directories: Project[], refresh: boolean) => void;
}) {
  const [sources, setSources] = useState<Source[]>();
  const [selected, setSelected] = useState<Record<string, Mapping>>({});
  const [filter, setFilter] = useState(
    () => runtimes.find((item) => item.id === preferred?.id)?.id || ''
  );
  const runtimeKey = catalogKey(runtimes, filter);
  const current = runtimes.find((runtime) => runtime.id === filter);
  const [busy, setBusy] = useState(false);
  const canBrowse = !busy && !Object.keys(selected).length;
  const [error, setError] = useState('');
  const [attempt, retry] = useState(0);
  const [completed, setCompleted] = useState<string[]>([]);
  const [failed, setFailed] = useState<string[]>([]);
  useEffect(() => {
    const request = new AbortController();
    setError('');
    setFailed([]);
    setSources(undefined);
    const targets: { id: string; native?: boolean }[] = JSON.parse(runtimeKey);
    if (!targets.length && !filter) targets.push({ id: '' });
    Promise.all(
      targets.map(async (target) => {
        const { id } = target;
        try {
          return await runtimeProjects(base, target, request.signal);
        } catch {
          if (!request.signal.aborted) setFailed((prev) => [...prev, id]);
          return [];
        }
      })
    ).then((lists) => {
      if (!request.signal.aborted) setSources(lists.flat());
    });
    return () => request.abort();
  }, [base, runtimeKey, filter, attempt]);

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
  const saved = new Map(
    projects
      .filter((project) => !isDynamicProject(project))
      .map((project) => [
        project.codexProjectId ||
          directoryId(project.runtimeId, project.localDirectory),
        project,
      ])
  );
  const importedIds = new Set([...completed, ...Array.from(saved.keys())]);
  const rank = (source: Source) =>
    importedIds.has(source.id) ? 1 : source.roots.length ? 0 : 2;
  const visible = Array.from(catalog.values()).sort(
    (a, b) => rank(a) - rank(b)
  );

  function toggle(source: Source) {
    const runtime = runtimes.find((r) => r.id === source.runtimeId);
    if (!runtime) return;
    const mapping = initialMapping(source, runtime);
    setSelected((previous) => {
      const next = { ...previous };
      if (next[source.id]) delete next[source.id];
      else next[source.id] = mapping;
      return next;
    });
  }
  function update(id: string, patch: Partial<Mapping>) {
    setSelected((previous) => ({
      ...previous,
      [id]: { ...previous[id], ...patch },
    }));
  }
  const canSubmit =
    !busy &&
    !!sources &&
    !!Object.keys(selected).length &&
    Object.entries(selected).every(
      ([id, mapping]) =>
        !!mapping.repositoryId &&
        (!mapping.projectId || !!mapping.name.trim()) &&
        !importedIds.has(id) &&
        runtimes.some((r) => r.id === mapping.runtimeId) &&
        catalog.get(id)?.runtimeId === mapping.runtimeId &&
        catalog.get(id)?.roots.includes(mapping.localDirectory)
    );
  async function submit() {
    if (!canSubmit) return;
    setBusy(true);
    setError('');
    const imported: string[] = [];
    const directories: Project[] = [];
    const errors: string[] = [];
    for (const [id, mapping] of Object.entries(selected)) {
      try {
        const project = await saveImportedProject(base, id, mapping);
        if (mapping.projectId) directories.push(project);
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
      changed(directories, directories.length !== imported.length);
    }
    setBusy(false);
    if (errors.length) setError(errors.join('；'));
    else close();
  }
  return (
    <Modal
      title="从运行时导入项目"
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
        <p>仅列出运行时登记的项目。导入只保存目录映射，不会传输文件。</p>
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
              disabled={busy || (!canBrowse && (!filter || !!current))}
              onChange={(event) => {
                setFilter(event.target.value);
                setSelected({});
              }}
            >
              <option value="">全部运行时</option>
              {filter && !current && (
                <option value={filter} disabled>
                  所选运行时已离线
                </option>
              )}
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
              <Button size="mini" onClick={() => changed([], true)}>
                刷新运行时
              </Button>
            }
          />
        )}
        {!sources && <Spin />}
        {sources && (
          <fieldset key={filter} className="execution-import-list">
            <legend>运行时项目（{catalog.size}）</legend>
            {!catalog.size && !failed.length && <p>暂无可导入的项目</p>}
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
                    {!filter && runtime && runtimes.length > 1 && (
                      <small>{runtime.name}</small>
                    )}
                    {done && (
                      <small>
                        {saved.get(source.id)?.archived
                          ? '已归档，可在项目管理中恢复'
                          : '已导入'}
                      </small>
                    )}
                  </label>
                  {mapping ? (
                    <>
                      {source.directory ? (
                        <label>
                          项目名称
                          <input
                            required
                            maxLength={120}
                            value={mapping.name}
                            disabled={busy}
                            onChange={(event) =>
                              update(source.id, { name: event.target.value })
                            }
                          />
                          <small>{mapping.localDirectory}</small>
                        </label>
                      ) : (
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
                      )}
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
            disabled={!canSubmit}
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
