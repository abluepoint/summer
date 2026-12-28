import React, { useState } from 'react';
import './project-manager.less';
import { Button, Empty, Input, Modal, Radio } from '@arco-design/web-react';
import { IconPlus, IconSearch } from '@arco-design/web-react/icon';
import {
  isDynamicProject,
  Project,
  ProjectAction,
  ProjectRuntime,
} from './ProjectDialog';

type Props = {
  visible: boolean;
  projects: Project[];
  runtimes: ProjectRuntime[];
  preferred?: string;
  sessions: { projectId?: string; serverRunning?: boolean }[];
  container: () => Element;
  close: () => void;
  create: (runtime?: ProjectRuntime) => void;
  importProjects?: (runtime?: ProjectRuntime) => void;
  open: (project: Project) => void;
  manage: (project: Project, action?: ProjectAction) => void;
};

export default function ProjectManager({
  visible,
  projects,
  runtimes,
  preferred,
  sessions,
  container,
  close,
  create,
  importProjects,
  open,
  manage,
}: Props) {
  const [filter, setFilter] = useState(preferred || '');
  const [query, setQuery] = useState('');
  const [tab, setTab] = useState('active');
  const names = new Map(runtimes.map((r) => [r.id, r.name]));
  const target = runtimes.find((r) => r.id === filter);
  const unavailable = !!filter && !target;
  const offline = projects.some((p) => !names.has(p.runtimeId));
  const search = query.trim().toLowerCase();
  const matching = projects.filter((p) => {
    if (
      filter === 'offline'
        ? names.has(p.runtimeId)
        : filter && p.runtimeId !== filter
    )
      return false;
    return [
      p.name,
      p.localDirectory,
      p.repositoryDirectory,
      names.get(p.runtimeId),
    ].some((value) => value?.toLowerCase().includes(search));
  });
  const archived = matching.filter((p) => p.archived).length;
  const rows = matching.filter((p) => !!p.archived === (tab === 'archived'));
  const counts = new Map<string, number>();
  const running = new Set<string>();
  for (const chat of sessions) {
    if (!chat.projectId) continue;
    counts.set(chat.projectId, (counts.get(chat.projectId) || 0) + 1);
    if (chat.serverRunning) running.add(chat.projectId);
  }

  return (
    <Modal
      title="项目管理"
      visible={visible}
      focusLock
      autoFocus
      getPopupContainer={container}
      style={{ width: 720, maxWidth: 'calc(100vw - 24px)' }}
      onCancel={close}
      footer={null}
    >
      <div className="execution-project-manager">
        <div className="project-manager-tools">
          <Radio.Group type="button" value={tab} onChange={setTab}>
            <Radio value="active">使用中 {matching.length - archived}</Radio>
            <Radio value="archived">已归档 {archived}</Radio>
          </Radio.Group>
          <div>
            {importProjects && (
              <Button
                disabled={unavailable}
                onClick={() => importProjects(target)}
              >
                导入项目
              </Button>
            )}
            <Button
              type="primary"
              icon={<IconPlus />}
              disabled={unavailable}
              onClick={() => create(target)}
            >
              创建项目
            </Button>
          </div>
        </div>
        <div className="project-manager-filters">
          <select
            aria-label="筛选运行时"
            value={filter}
            onChange={(e) => setFilter(e.target.value)}
          >
            <option value="">全部运行时</option>
            {runtimes.map((r) => (
              <option key={r.id} value={r.id}>
                {r.name}
              </option>
            ))}
            {filter && filter !== 'offline' && !names.has(filter) && (
              <option value={filter}>当前运行时已离线</option>
            )}
            {(offline || filter === 'offline') && (
              <option value="offline">离线运行时</option>
            )}
          </select>
          <Input
            allowClear
            prefix={<IconSearch />}
            value={query}
            onChange={setQuery}
            placeholder="搜索项目名称或目录"
            aria-label="搜索项目名称或目录"
          />
        </div>
        <ul>
          {rows.map((p) => {
            const dynamic = isDynamicProject(p);
            const active = running.has(p.id);
            return (
              <li key={p.id}>
                <div>
                  <strong>{p.name}</strong>
                  <span>
                    {names.get(p.runtimeId) || '运行时离线'} ·{' '}
                    {counts.get(p.id) || 0} 条会话
                    {active && ' · 执行中'}
                    {dynamic && ' · Codex 自动发现'}
                  </span>
                  <span>{p.localDirectory}</span>
                </div>
                <div className="project-manager-actions">
                  {p.archived ? (
                    <Button
                      size="small"
                      type="text"
                      onClick={() => manage(p, 'restore')}
                    >
                      恢复
                    </Button>
                  ) : (
                    <>
                      <Button
                        size="small"
                        type="text"
                        disabled={!names.has(p.runtimeId)}
                        onClick={() => open(p)}
                      >
                        新建会话
                      </Button>
                      <Button
                        size="small"
                        type="text"
                        onClick={() => manage(p)}
                      >
                        {dynamic ? '配置同步目录' : '编辑'}
                      </Button>
                      {!dynamic && (
                        <Button
                          size="small"
                          type="text"
                          disabled={active}
                          onClick={() => manage(p, 'archive')}
                        >
                          归档
                        </Button>
                      )}
                    </>
                  )}
                  {!dynamic && (
                    <Button
                      size="small"
                      type="text"
                      status="danger"
                      disabled={active}
                      onClick={() => manage(p, 'remove')}
                    >
                      移除
                    </Button>
                  )}
                </div>
              </li>
            );
          })}
        </ul>
        {!rows.length && (
          <Empty
            description={
              search
                ? '未找到匹配的项目'
                : tab === 'archived'
                ? '暂无已归档项目'
                : '暂无项目'
            }
          />
        )}
      </div>
    </Modal>
  );
}
