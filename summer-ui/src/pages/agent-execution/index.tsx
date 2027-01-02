import React, {
  useCallback,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import WidthResizeHandle from '@/components/WidthResizeHandle';
import { usePanelAlignment } from '@/components/NavBar/panelAlignment';
import useMobileViewport from '@/hooks/useMobileViewport';
import { useObjectUrl } from '@/hooks/useObjectUrl';
import { useExecutionSocket } from './executionSocket';
import { api } from './api';
import newId from './newId';
import RecentSteps, { Step } from './RecentSteps';
import TurnAnswer from './TurnAnswer';
import TurnFileLink from './TurnFileLink';
import RuntimeImportDialog from './RuntimeImportDialog';
import RuntimePicker from './RuntimePicker';
import RuntimeLimits from './RuntimeLimits';
import { usesNativeDirectories } from './runtimeProjects';
import { useSelector } from 'react-redux';
import { useHistory, useLocation } from 'react-router-dom';
import type { GlobalState } from '@/store';
import {
  Alert,
  Button,
  Drawer,
  Dropdown,
  Empty,
  Menu,
  Message,
  Modal,
  Progress,
  Switch,
  Spin,
  Tag,
  Tooltip,
} from '@arco-design/web-react';
import {
  IconArchive,
  IconDelete,
  IconList,
  IconDown,
  IconEdit,
  IconFile,
  IconFileImage,
  IconFilePdf,
  IconFolder,
  IconFullscreen,
  IconFullscreenExit,
  IconMenu,
  IconMessage,
  IconMore,
  IconPlus,
  IconPushpin,
  IconRefresh,
  IconRight,
  IconSend,
  IconTool,
  IconStop,
} from '@arco-design/web-react/icon';
import ActiveEnterprisePage, {
  EnterprisePageProps,
} from '../enterprise/ActiveEnterprisePage';
import ModelPicker from './ModelPicker';
import useNativeModels, { ModelCatalog } from './useNativeModels';
import PermissionPicker, { PermissionPolicy } from './PermissionPicker';
import ProjectFilesDialog from './ProjectFilesDialog';
import ProjectDialog, {
  isDynamicProject,
  Project,
  ProjectAction,
  ProjectRuntime,
} from './ProjectDialog';
import ProjectManager from './ProjectManager';
import './style.less';

function executionPopupContainer(trigger: HTMLElement) {
  return trigger.closest('.agent-execution') || document.body;
}

type Attachment = {
  name: string;
  thumbnail?: string;
  fileId?: string;
  image?: boolean;
};

function SentAttachment({
  name, thumbnail, fileId, image, base,
}: Attachment & { base: string }) {
  const extension = name.split('.').pop().toLowerCase();
  const Icon =
    extension === 'pdf'
      ? IconFilePdf
      : /^(png|jpe?g|gif|webp|svg|heic)$/.test(extension)
      ? IconFileImage
      : IconFile;
  const preview = !!fileId && !!image && !thumbnail;
  const label = (
    <>
      {thumbnail && <img src={thumbnail} alt={name} />}
      {!thumbnail && !preview && (
        <Icon className="attachment-kind" aria-hidden="true" />
      )}
      <span title={name}>{name}</span>
    </>
  );
  return (
    <li data-extension={extension}>
      {fileId ? (
        <TurnFileLink
          key={base + fileId}
          url={base + fileId}
          name={name}
          image={!!image}
          preview={preview}
          attachment
        >
          {label}
        </TurnFileLink>
      ) : label}
    </li>
  );
}

function AttachmentPreview({
  file,
  remove,
  disabled,
}: {
  file: File;
  remove: () => void;
  disabled: boolean;
}) {
  const image = ['image/png', 'image/jpeg', 'image/webp', 'image/gif'].includes(
    file.type
  );
  const url = useObjectUrl(image ? file : undefined);
  return (
    <li>
      {url && <img src={url} alt={file.name} />}
      <span title={file.name}>{file.name}</span>
      <button
        type="button"
        aria-label={'移除 ' + file.name}
        disabled={disabled}
        onClick={remove}
      >
        ×
      </button>
    </li>
  );
}

type Summary = {
  id: string;
  title: string;
  updatedAt: string;
  workspace?: string;
  runtimeId?: string | null;
  projectId?: string | null;
  projectHistory?: boolean;
  readOnly?: boolean;
  desktopRunning?: boolean | null;
  writerBusy?: boolean;
  serverRunning?: boolean;
  readState?: { unread: boolean; revision: string } | null;
};
type ExecutionRuntime = ProjectRuntime;
type Selection = { model?: string; effort?: string };
type Index = {
  models?: ModelCatalog;
  runtimeModels?: Record<string, ModelCatalog>;
  permissionPolicies?: PermissionPolicy[];
  writable: boolean;
  available: boolean;
  workspace: string;
  sessions: Summary[];
  projects?: Project[];
  pinnedProjectIds?: string[];
  codexImportAvailable?: boolean;
  chatBranchAvailable?: boolean;
  runtimes?: ExecutionRuntime[] | null;
  suggestedPromptsAvailable?: boolean;
};
type Turn = Selection & {
  attachments?: Attachment[];
  approvals: { id: string; action: string; summary: string }[];
  id: string;
  prompt: string;
  promptSource?: 'dot';
  hasInlineMessages?: boolean;
  text: string;
  step: string;
  steps?: Step[];
  stepsDeferred?: boolean;
  error: string;
  status: string;
  seconds: number;
};
type Detail = {
  liveRevision?: number | null;
  session: Summary;
  turns: Turn[];
  permissionPolicy?: PermissionPolicy;
  contextUsage?: { usedTokens: number; windowTokens: number } | null;
};
function ContextWindowUsage({
  usage,
  mobile,
}: {
  usage: Detail['contextUsage'];
  mobile: boolean;
}) {
  const percent =
    usage && usage.usedTokens >= 0 && usage.windowTokens > 0
      ? Math.min(100, Math.round((usage.usedTokens / usage.windowTokens) * 100))
      : null;
  const formatTokens = (tokens: number) =>
    tokens >= 1000 ? Math.round(tokens / 1000) + 'k' : String(tokens);
  const summary = percent === null
    ? '暂无用量数据'
    : `${percent}% 已用（剩余 ${100 - percent}%）`;
  const counts = percent !== null && usage
    ? `已用 ${formatTokens(usage.usedTokens)} 标记，共 ${formatTokens(usage.windowTokens)}`
    : '';
  return (
    <Tooltip
      getPopupContainer={executionPopupContainer}
      className="execution-context-popup"
      escToClose
      color="#1b1d1f"
      content={
        <div className="execution-context-tooltip">
          <div>上下文窗口</div>
          <div>{summary}</div>
          {counts && <div>{counts}</div>}
        </div>
      }
      trigger={mobile ? 'click' : ['hover', 'focus']}
    >
      <button
        type="button"
        className="execution-context-usage"
        aria-label={['上下文窗口', summary, counts].filter(Boolean).join('，')}
      >
        <span aria-hidden="true">
          <Progress
            type="circle"
            width={16}
            strokeWidth={3}
            color="var(--color-text-3)"
            trailColor="var(--color-fill-3)"
            percent={percent ?? 0}
            showText={false}
          />
        </span>
      </button>
    </Tooltip>
  );
}

const labels = {
  RUNNING: '执行中',
  DESKTOP_RUNNING: '客户端执行中',
  SUCCEEDED: '已完成',
  FAILED: '执行失败',
  INTERRUPTED: '已停止',
  TIMED_OUT: '已超时',
  UNKNOWN: '结果未知',
};

const serverRunningLabel = '服务端执行中';

// Desktop writers normally send a new duration every two seconds. A socket
// heartbeat alone doesn't confirm that the client can still read this turn.
const desktopProgressTimeout = 8000;

function LiveDuration({ seconds, desktop, paused }: {
  seconds: number;
  desktop: boolean;
  paused: boolean;
}) {
  const startedAt = useRef<number>();
  const [elapsed, setElapsed] = useState(seconds);
  useEffect(() => {
    if (paused) {
      startedAt.current = undefined;
      return;
    }
    const receivedAt = performance.now();
    // Snapshots report whole seconds. Ignore rounding and late updates so ticks stay in phase.
    const estimate = receivedAt - seconds * 1000;
    if (startedAt.current == null || estimate < startedAt.current - 1000)
      startedAt.current = estimate;

    let timer: ReturnType<typeof setTimeout>;
    function tick() {
      const now = performance.now();
      if (desktop && now - receivedAt >= desktopProgressTimeout) {
        startedAt.current = undefined;
        return;
      }
      const ms = now - startedAt.current;
      setElapsed(Math.floor(ms / 1000));
      timer = setTimeout(tick, Math.ceil(1000 - (ms % 1000)));
    }
    tick();
    return () => clearTimeout(timer);
  }, [seconds, desktop, paused]);
  return <>{formatDuration(elapsed)}</>;
}

function formatDuration(seconds: number) {
  const hours = Math.floor(seconds / 3600);
  const minutes = Math.floor((seconds % 3600) / 60);
  const remainder = seconds % 60;
  return [
    hours ? hours + ' 小时' : '',
    minutes ? minutes + ' 分钟' : '',
    remainder || (!hours && !minutes) ? remainder + ' 秒' : '',
  ]
    .filter(Boolean)
    .join(' ');
}

type Concurrency = {
  runtimeId: string | null;
  currentConcurrency: number;
  maxConcurrency: number;
};

function useConcurrency(base?: string, usage?: Concurrency[]) {
  const [polled, setSnapshot] = useState<Concurrency[]>([]);
  useEffect(() => {
    if (!base || usage) return;
    let timer: ReturnType<typeof setTimeout>;
    let request: AbortController;
    async function poll() {
      const controller = new AbortController();
      request = controller;
      let delay = 1000;
      try {
        const result = await api<Concurrency[]>(
          base + '/concurrency',
          'get',
          undefined,
          controller.signal
        );
        if (!controller.signal.aborted) setSnapshot(result);
      } catch (failure) {
        if (!controller.signal.aborted) setSnapshot([]);
        delay = failure.status === 403 ? 0 : 5000;
      } finally {
        if (delay && !controller.signal.aborted) timer = setTimeout(poll, delay);
      }
    }
    function stop() {
      clearTimeout(timer);
      request?.abort();
    }
    function onVisibility() {
      stop();
      if (!document.hidden) void poll();
    }
    onVisibility();
    document.addEventListener('visibilitychange', onVisibility);
    return () => {
      stop();
      document.removeEventListener('visibilitychange', onVisibility);
    };
  }, [base, usage]);
  return usage ?? polled;
}

function useRuntimeActivity(
  base: string,
  index: Index | undefined,
  runtimeId: string | null,
  session: Summary | undefined,
  liveUsage?: Concurrency[]
) {
  const usage = useConcurrency(index?.available ? base : undefined, liveUsage);
  const runtimes = index?.runtimes;
  const selectedId = runtimes ? runtimeId : null;
  const selectedUsage = index?.available
    ? usage.find((row) => row.runtimeId === selectedId)
    : undefined;
  const sessionRuntime =
    index?.available && session && runtimes && selectedId === null
      ? '默认工作区'
      : undefined;
  return { selectedUsage, sessionRuntime };
}

function executionActivity(count?: number, limit?: number) {
  return '运行中 ' + (count ?? '—') + (limit == null ? '' : '/' + limit);
}

function RuntimePermission({
  index, readOnly, permissionPolicy,
}: {
  index: Index;
  readOnly: boolean;
  permissionPolicy: PermissionPolicy;
}) {
  if (!index?.available) return null;
  return (
    <Tag className="execution-permission">
      {readOnly
        ? '历史会话'
        : permissionPolicy === 'FULL_ACCESS'
        ? '完全访问'
        : index.writable
        ? <><span className="execution-permission-scope">工作区</span>可写</>
        : '只读'}
    </Tag>
  );
}

function ExecutionHeader({
  loading,
  session,
  status,
  sessionRuntime,
  sessionUsage,
  fullscreenControl,
  children,
}: {
  loading: boolean;
  session?: Summary;
  status?: string;
  sessionRuntime?: string;
  sessionUsage?: Concurrency;
  fullscreenControl: React.ReactNode;
  children: React.ReactNode;
}) {
  const [expanded, setExpanded] = useState(false);
  const details = [
    sessionRuntime && 'execution-session-concurrency',
    children && 'execution-session-tools',
  ].filter(Boolean);
  return (
    <header className="execution-header" data-expanded={expanded || undefined}>
      <div className="execution-session-heading">
        <div className="execution-session-title">
          {loading ? (
            <h2 className="execution-title-placeholder" aria-busy="true" aria-label="正在加载会话标题" />
          ) : (
            <h2>{session?.title || '新会话'}</h2>
          )}
          {status && (
            <span className="execution-session-status" role="status">
              <Tag size="small">{status}</Tag>
            </span>
          )}
        </div>
        {details.length > 0 && (
          <Button
            className="execution-details-toggle"
            type="text"
            size="small"
            aria-expanded={expanded}
            aria-controls={details.join(' ')}
            onClick={() => setExpanded((previous) => !previous)}
          >
            {expanded ? '收起' : '详情'} <IconDown aria-hidden />
          </Button>
        )}
        {sessionRuntime && (
          <span
            id="execution-session-concurrency"
            className="execution-concurrency"
            aria-live="polite"
            aria-atomic="true"
          >
            此会话 · {sessionRuntime} ·{' '}
            {executionActivity(
              sessionUsage?.currentConcurrency,
              sessionUsage?.maxConcurrency
            )}
          </span>
        )}
      </div>
      {children && (
        <div id="execution-session-tools" className="execution-session-tools">
          {children}
        </div>
      )}
      {fullscreenControl}
    </header>
  );
}

function errorText(error: { message?: string }) {
  return error.message || '请求失败，请检查连接后重试。';
}

function useExecutionPreference(
  scope: string | undefined,
  setting: string,
  storage: 'localStorage' | 'sessionStorage' = 'localStorage'
) {
  const key = scope && scope + '/' + setting;
  const [choices, setChoices] = useState<Record<string, string>>({});
  const stored = useMemo(() => {
    try {
      return key && window[storage].getItem(key);
    } catch {
      return undefined;
    }
  }, [key, storage]);

  const save = useCallback(
    (next: string) => {
      setChoices((previous) => ({ ...previous, [setting]: next }));
      try {
        if (key) window[storage].setItem(key, next);
      } catch {
        // Keep the preference for this visit when persistent storage is unavailable.
      }
    },
    [key, setting, storage]
  );
  return [choices[setting] ?? stored, save] as const;
}

const chatPreviewLimit = 5;

function ChatList({
  listId,
  chats,
  renderChat,
  expanded,
  toggle,
}: {
  listId: string;
  chats: Summary[];
  renderChat: (chat: Summary) => React.ReactNode;
  expanded: boolean;
  toggle: () => void;
}) {
  return (
    <>
      <div id={listId}>
        {(expanded ? chats : chats.slice(0, chatPreviewLimit)).map(renderChat)}
      </div>
      {chats.length > chatPreviewLimit && (
        <button
          type="button"
          className="execution-chat-list-more"
          aria-expanded={expanded}
          aria-controls={listId}
          onClick={toggle}
        >
          {expanded ? '收起' : '展开显示'}
        </button>
      )}
    </>
  );
}

function SessionPanel({
  mobile,
  children,
  ...drawerProps
}: React.ComponentProps<typeof Drawer> & { mobile: boolean }) {
  const sidebar = useRef<HTMLElement>(null);
  usePanelAlignment(sidebar, !mobile);
  const [panelWidth, setPanelWidth] = useState(0);
  const [savedWidth, saveWidth] = useExecutionPreference(
    'summer.ui',
    'execution-sidebar-width'
  );

  useLayoutEffect(() => {
    const panel = sidebar.current?.parentElement;
    if (!panel) return;
    // The main navigation can also resize, without a window resize event.
    setPanelWidth(panel.clientWidth);
    const observer = new ResizeObserver(([entry]) =>
      setPanelWidth(entry.contentRect.width)
    );
    observer.observe(panel);
    return () => observer.disconnect();
  }, [mobile]);

  if (!mobile) {
    const minWidth = 200;
    const maxWidth = Math.max(
      minWidth,
      Math.min(480, Math.floor(panelWidth / 2))
    );
    const preferred = Number(savedWidth);
    const width = Math.min(
      maxWidth,
      Number.isSafeInteger(preferred) && preferred >= minWidth
        ? preferred
        : Math.min(288, Math.max(240, Math.round(panelWidth * 0.22)))
    );
    return (
      <>
        <aside
          ref={sidebar}
          id="execution-session-list"
          aria-label="会话"
          style={{ width }}
        >
          {children}
        </aside>
        <WidthResizeHandle
          controls="execution-session-list"
          label="调整会话栏宽度"
          className="execution-session-resizer"
          width={width}
          minWidth={minWidth}
          maxWidth={maxWidth}
          onChange={(next) => {
            if (next !== width) saveWidth(String(next));
          }}
        />
      </>
    );
  }
  return (
    <Drawer
      title="会话"
      placement="left"
      width="min(340px, 90%)"
      zIndex={10}
      footer={null}
      focusLock
      autoFocus
      {...drawerProps}
    >
      <div id="execution-session-list" role="dialog" aria-label="会话">
        {children}
      </div>
    </Drawer>
  );
}

function useSidebarSection(id: string, label: string) {
  const [expanded, setExpanded] = useState(true);
  return { id, label, expanded, setExpanded };
}

function SidebarSection({
  section,
  className,
  status,
  action,
  children,
}: {
  section: ReturnType<typeof useSidebarSection>;
  className: string;
  status?: React.ReactNode;
  action?: React.ReactNode;
  children: React.ReactNode;
}) {
  const { id, label, expanded, setExpanded } = section;
  return (
    <>
      <h2 className="execution-history-heading">
        <span className="execution-history-label">
          <button
            type="button"
            className="execution-history-toggle"
            aria-expanded={expanded}
            aria-controls={id}
            onClick={() => setExpanded((open) => !open)}
          >
            {label}
            {expanded ? <IconDown aria-hidden /> : <IconRight aria-hidden />}
          </button>
          {status}
        </span>
        {action}
      </h2>
      <nav id={id} className={className} aria-label={label} hidden={!expanded}>
        {children}
      </nav>
    </>
  );
}

function useProjectPins(
  base: string,
  index: Pick<Index, 'projects' | 'pinnedProjectIds'>,
  changed: (pinned: boolean) => void
) {
  const [saving, setSaving] = useState(false);
  const restoreFocus = useRef<{ id: string; pin: boolean }>();
  const { pinned, regular } = useMemo(() => {
    const projects = (index?.projects || []).filter((p) => !p.archived);
    const ranks = new Map(index?.pinnedProjectIds?.map((id, i) => [id, i]));
    const pinned = projects.filter((item) => ranks.has(item.id));
    pinned.sort((a, b) => ranks.get(a.id) - ranks.get(b.id));
    return { pinned, regular: projects.filter((item) => !ranks.has(item.id)) };
  }, [index?.projects, index?.pinnedProjectIds]);

  useEffect(() => {
    const pending = restoreFocus.current;
    if (!pending) return;
    const destination = pending.pin ? pinned : regular;
    if (!destination.some((item) => item.id === pending.id)) return;
    restoreFocus.current = undefined;
    document.getElementById('execution-project-menu-' + pending.id + '-trigger')?.focus();
  }, [pinned, regular]);

  async function togglePin(project: Project, pin: boolean) {
    if (saving) return;
    setSaving(true);
    try {
      const confirmed = await api<boolean>(base + '/projects/' + project.id + '/pin', 'put', { pinned: pin });
      if (confirmed !== pin) throw new Error('无法确认 Codex 置顶状态');
      restoreFocus.current = { id: project.id, pin };
      changed(pin);
    } catch (e) {
      Message.error(errorText(e));
    } finally {
      setSaving(false);
    }
  }
  return { pinned, regular, togglePin, saving };
}

function detailRefreshKey(chat: Summary | undefined, streaming: boolean) {
  if (!chat) return undefined;
  const updated = streaming && (chat.desktopRunning || chat.serverRunning) ? '' : chat.updatedAt;
  return JSON.stringify([updated, chat.desktopRunning, chat.serverRunning, chat.readState?.revision]);
}

function useVisibleReceipt(
  base: string,
  selected: string,
  historyProject: string | null | undefined,
  session: Summary | undefined,
  current: Detail | undefined,
  obscured: boolean,
  setIndex: React.Dispatch<React.SetStateAction<Index | undefined>>
) {
  const receipt = current?.session.readState;
  const visibleRevision =
    !obscured && current?.turns.length && !session?.serverRunning &&
    receipt?.unread && session?.readState?.unread &&
    receipt.revision === session.readState.revision ? receipt.revision : undefined;

  useEffect(() => {
    if (!visibleRevision) return;
    let sent = false;
    function markVisible() {
      if (sent || document.hidden || !document.hasFocus()) return;
      sent = true;
      api<boolean>(base + '/' + selected + '/read-state', 'put', {
        projectId: historyProject,
        expectedRevision: visibleRevision,
      }).then((confirmed) => {
        if (!confirmed) return;
        setIndex((previous) => previous && ({
          ...previous,
          sessions: previous.sessions.map((row) =>
            row.id === selected && row.readState?.revision === visibleRevision
              ? { ...row, readState: { unread: false, revision: visibleRevision } }
              : row
          ),
        }));
      }).catch(() => {
        // Keep the dot until a fresh view confirms the same revision.
      });
    }
    const frame = requestAnimationFrame(markVisible);
    window.addEventListener('focus', markVisible);
    document.addEventListener('visibilitychange', markVisible);
    return () => {
      cancelAnimationFrame(frame);
      window.removeEventListener('focus', markVisible);
      document.removeEventListener('visibilitychange', markVisible);
    };
  }, [base, selected, historyProject, visibleRevision, setIndex]);
}

function ProjectMenu({
  project,
  running,
  pinned,
  togglePin,
  busy,
  edit,
  startChat,
  files,
}: {
  project: Project;
  running: boolean;
  pinned: boolean;
  togglePin?: () => void;
  busy: boolean;
  edit: (action?: ProjectAction) => void;
  startChat: () => void;
  files: () => void;
}) {
  const [open, setOpen] = useState(false);
  const trigger = useRef<HTMLButtonElement>(null);
  const menu = useRef<HTMLDivElement>(null);
  const id = 'execution-project-menu-' + project.id;

  useEffect(() => {
    if (!open) return;
    const frame = requestAnimationFrame(() => {
      menu.current
        ?.querySelector<HTMLElement>('[role="menuitem"]')
        ?.focus({ preventScroll: true });
    });
    return () => cancelAnimationFrame(frame);
  }, [open]);

  function handleKey(event: React.KeyboardEvent) {
    if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
      event.preventDefault();
      setOpen(true);
    } else if (open && (event.key === 'Escape' || event.key === 'Tab')) {
      if (event.key === 'Escape') {
        event.preventDefault();
        event.stopPropagation();
      }
      setOpen(false);
      trigger.current?.focus({ preventScroll: true });
    } else if (
      event.key === ' ' &&
      event.target instanceof HTMLElement &&
      event.target.getAttribute('role') === 'menuitem'
    ) {
      event.preventDefault();
      event.target.click();
    }
  }

  return (
    <Dropdown
      trigger="click"
      position="br"
      getPopupContainer={(button) =>
        button.closest('.arco-drawer-content') || executionPopupContainer(button)
      }
      triggerProps={{ updateOnScroll: true }}
      disabled={busy}
      popupVisible={open}
      onVisibleChange={setOpen}
      droplist={
        <Menu
          ref={menu}
          id={id}
          className="execution-project-menu"
          aria-labelledby={id + '-trigger'}
          onKeyDown={handleKey}
        >
          <Menu.Item key="edit" tabIndex={-1} disabled={busy} onClick={() => edit()}>
            <IconEdit aria-hidden />
            {isDynamicProject(project) ? '配置同步目录' : '编辑项目'}
          </Menu.Item>
          <Menu.Item key="chat" tabIndex={-1} disabled={busy} onClick={startChat}>
            <IconPlus aria-hidden />
            新建会话
          </Menu.Item>
          <Menu.Item key="files" tabIndex={-1} disabled={busy} onClick={files}>
            <IconFolder aria-hidden />
            项目文件
          </Menu.Item>
          {togglePin && (
            <Menu.Item key="pin" tabIndex={-1} disabled={busy} onClick={togglePin}>
              <IconPushpin aria-hidden />
              {pinned ? '取消置顶' : '置顶项目'}
            </Menu.Item>
          )}
          {!isDynamicProject(project) && (
            <Menu.Item key="archive" tabIndex={-1} disabled={busy || running} onClick={() => edit('archive')}>
              <IconArchive aria-hidden />
              归档项目
            </Menu.Item>
          )}
          {!isDynamicProject(project) && (
            <Menu.Item key="remove" tabIndex={-1} disabled={busy || running} onClick={() => edit('remove')}>
              <IconDelete aria-hidden />
              移除项目
            </Menu.Item>
          )}
        </Menu>
      }
    >
      <button
        type="button"
        id={id + '-trigger'}
        ref={trigger}
        aria-label={'更多操作 ' + project.name}
        aria-haspopup="menu"
        aria-expanded={open}
        aria-controls={open ? id : undefined}
        onKeyDown={handleKey}
      >
        <IconMore />
      </button>
    </Dropdown>
  );
}

function ProjectGroup({
  project,
  pinned,
  togglePin,
  chosen,
  choose,
  busy,
  edit,
  startChat,
  files,
  chats,
  renderChat,
  children,
}: {
  project: Project;
  pinned: boolean;
  togglePin?: () => void;
  chosen: boolean;
  choose: (id: string) => void;
  busy: boolean;
  edit: (action?: ProjectAction) => void;
  startChat: () => void;
  files: () => void;
  chats: Summary[];
  renderChat: (chat: Summary) => React.ReactNode;
  children: React.ReactNode;
}) {
  const disclosure = useRef<HTMLDetailsElement>(null);
  const [showAll, setShowAll] = useState(false);
  useEffect(() => {
    if (chosen && disclosure.current) disclosure.current.open = true;
  }, [chosen]);
  return (
    <div className="execution-project-row">
      <details
        ref={disclosure}
        open={pinned}
        onToggle={(event) => {
          if (!event.currentTarget.hasAttribute('open')) setShowAll(false);
        }}
      >
        <summary
          title={project.name}
          aria-current={chosen || undefined}
          onClick={(event) => {
            // Selection opens the folder above. Only let the browser toggle it closed.
            if (!chosen) event.preventDefault();
            choose(chosen ? '' : project.id);
          }}
        >
          <svg className="execution-project-icon" aria-hidden="true" viewBox="0 0 24 24">
            <path
              className="execution-folder-closed"
              d="M2 18V6a2 2 0 0 1 2-2h4l3 3h9a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2Z"
            />
            <g className="execution-folder-open">
              <path d="M2 18V6a2 2 0 0 1 2-2h4l3 3h7a2 2 0 0 1 2 2v2" />
              <path d="M4 20a2 2 0 0 1-1.8-2.9l2.5-5A2 2 0 0 1 6.5 11H21a1.5 1.5 0 0 1 1.35 2.17l-2.85 5.7A2 2 0 0 1 17.7 20Z" />
            </g>
          </svg>
          <span>{project.name}</span>
        </summary>
        <div className="execution-project-chats">
          {children}
          <ChatList
            listId={'execution-project-chats-' + project.id}
            chats={chats}
            renderChat={renderChat}
            expanded={showAll}
            toggle={() => setShowAll((previous) => !previous)}
          />
          {!children && !chats.length && (
            <span className="execution-project-empty">暂无会话</span>
          )}
        </div>
      </details>
      <div className="execution-project-tools">
        <ProjectMenu
          project={project}
          running={chats.some((chat) => chat.serverRunning)}
          pinned={pinned}
          togglePin={togglePin}
          busy={busy}
          edit={edit}
          startChat={startChat}
          files={files}
        />
      </div>
    </div>
  );
}

function workingDirectory(
  project?: Project,
  session?: Summary,
  runtime?: ProjectRuntime,
  index?: Index
) {
  return (
    project?.localDirectory ||
    session?.workspace ||
    runtime?.workspace ||
    index?.workspace
  );
}

function codexCatalog(index: Index | undefined, runtimeId?: string) {
  const catalogs = index?.runtimeModels;
  return runtimeId && catalogs && Object.keys(catalogs).length
    ? catalogs[runtimeId]
    : index?.models;
}

function modelSelection(
  catalog: Index['models'],
  choice: Selection | undefined,
  last: Turn | undefined,
  savedSpeed: string | undefined,
  native: boolean
) {
  const options = catalog?.options || [];
  const requestedModel = choice?.model ?? last?.model;
  const option =
    options.find((item) => item.model === requestedModel) ||
    options.find((item) => item.model === catalog?.defaultModel);
  const model = option?.model;
  const efforts = option?.efforts || [];
  const tiers = option?.serviceTiers;
  const hasTier = (id: string) =>
    id === 'default' || tiers?.some((tier) => tier.id === id);
  const serviceTier = tiers?.length
    ? [savedSpeed, option.defaultServiceTier, 'default'].find((id) => id && hasTier(id))
    : option?.supportsFast
    ? savedSpeed === 'priority' ? 'priority' : 'default'
    : undefined;
  const preferredEffort =
    choice?.model === model && choice
      ? choice.effort
      : last?.model === model && last
      ? last.effort
      : undefined;
  const effort = [
    preferredEffort,
    model === catalog?.defaultModel ? catalog?.defaultEffort : undefined,
    option?.defaultEffort,
    native ? undefined : efforts[0],
  ].find((level) => level && efforts.includes(level));
  return { options, option, model, serviceTier, efforts, effort };
}

function useWorkspaceRuntime(
  scope: string | undefined,
  runtimes: Index['runtimes']
) {
  const [preferredId, remember] = useExecutionPreference(scope, 'runtime');
  const [activeId, setActiveId] = useState<string>();
  // Fall back on entry, but never redirect an open draft when its runtime goes offline.
  const runtime =
    runtimes?.find((item) => item.id === (activeId || preferredId)) ||
    (activeId ? undefined : runtimes?.[0]);
  const id = runtime?.id;
  useEffect(() => {
    if (!activeId && id) setActiveId(id);
  }, [activeId, id]);

  function chooseRuntime(next: string) {
    setActiveId(next);
    remember(next);
  }
  return { runtime, chooseRuntime, activeId: activeId || id, preferredId };
}

function chatRuntime(chat: Summary, projects: Project[] = []) {
  if (chat.runtimeId) return chat.runtimeId;
  if (!chat.projectId) return null;
  return projects.find((project) => project.id === chat.projectId)?.runtimeId ?? null;
}

// Keep the complete index for notifications, imports and subscription updates.
// Only the sidebar and its counts follow the currently displayed runtime.
function runtimeSidebar(index: Index | undefined, runtimeId: string | null) {
  const projects = index?.projects || [];
  const sessions = index?.sessions || [];
  if (!index?.runtimes)
    return { projects, sessions, pinnedProjectIds: index?.pinnedProjectIds };
  return {
    projects: projects.filter((project) => project.runtimeId === runtimeId),
    sessions: sessions.filter((chat) => chatRuntime(chat, projects) === runtimeId),
    pinnedProjectIds: index.pinnedProjectIds,
    defaultChat: sessions.find((chat) => chatRuntime(chat, projects) === null),
  };
}

function projectSelection(
  index: Index | undefined,
  selected: string,
  current: Detail | undefined,
  defaultRuntimeId: string | undefined,
  draftProjectId: string
) {
  const runtimes = index?.runtimes;
  const projects = index?.projects || [];
  const draftProject = selected
    ? undefined
    : projects.find((project) => project.id === draftProjectId);
  const sidebarSession = index?.sessions.find((item) => item.id === selected);
  const session = sidebarSession || current?.session;
  const historyProject = sidebarSession?.readOnly || sidebarSession?.projectHistory
    ? sidebarSession.projectId
    : undefined;
  const readOnly = !!session?.readOnly;
  const boundRuntimeId = session
    ? chatRuntime(session, projects)
    : draftProject?.runtimeId;
  const sidebarRuntimeId =
    session || draftProject ? boundRuntimeId : defaultRuntimeId;
  const chosenRuntime = runtimes?.find((item) => item.id === sidebarRuntimeId);
  const runtimeUnavailable =
    !chosenRuntime && (!!boundRuntimeId || (!!runtimes && !session));
  const capabilities = chosenRuntime?.capabilities;
  const canChooseModel =
    !runtimeUnavailable && capabilities?.modelSelection !== false;
  const importRuntimes = runtimes?.filter((item) =>
    usesNativeDirectories(item) || index.codexImportAvailable
  );
  const canImport =
    !!index?.projects && (!!index.codexImportAvailable || !!importRuntimes?.length);
  const missingDraftProject = !selected && !!draftProjectId && !draftProject;
  const runtimeId = selected ? undefined : chosenRuntime?.id;
  const defaultDirectory = workingDirectory(
    draftProject,
    session,
    chosenRuntime,
    runtimeUnavailable ? undefined : index
  );
  return {
    inProject: !!(draftProject || session?.projectId),
    runtimeUnavailable,
    sidebarRuntimeId,
    policies: index?.permissionPolicies?.filter(
      (policy) =>
        !runtimeUnavailable &&
        (!capabilities || capabilities.permissionPolicies.includes(policy))
    ),
    canChooseModel,
    canReadLimits: !!index?.available && !runtimeUnavailable && (!runtimes || !!chosenRuntime),
    nativeModelRuntime: canChooseModel && capabilities?.desktopHistory === false ? chosenRuntime.id : undefined,
    hasHistory: !runtimeUnavailable && capabilities?.desktopHistory !== false,
    acceptsFiles: !runtimeUnavailable && capabilities?.imageInput !== false,
    importRuntimes,
    canImport,
    hasSettings: index?.suggestedPromptsAvailable || canImport,
    runtimes,
    projects,
    draftProject,
    sidebarSession,
    session,
    historyProject,
    readOnly,
    chosenRuntime,
    missingDraftProject,
    runtimeId,
    defaultDirectory,
  };
}

function sessionState(
  index: Index | undefined,
  sidebarSession: Summary | undefined,
  current: Detail | undefined,
  readOnly: boolean,
  stopping: boolean
) {
  const last = current?.turns[current.turns.length - 1];
  const desktopRunning =
    sidebarSession?.desktopRunning ||
    current?.session.desktopRunning ||
    last?.status === 'DESKTOP_RUNNING';
  const writerBusy =
    !desktopRunning &&
    last?.status !== 'RUNNING' &&
    (sidebarSession?.writerBusy ?? current?.session.writerBusy);
  const running = last?.status === 'RUNNING';
  const serverRunning =
    running || (current?.session.serverRunning ?? sidebarSession?.serverRunning);
  const sessionStatus = stopping
    ? '正在停止'
    : serverRunning
    ? serverRunningLabel
    : desktopRunning
    ? labels.DESKTOP_RUNNING
    : last
    ? labels[last.status] || last.status
    : current
    ? '未运行'
    : undefined;
  const canBranch =
    index?.chatBranchAvailable &&
    !readOnly &&
    !serverRunning &&
    current?.turns.some((turn) =>
      ['SUCCEEDED', 'INTERRUPTED', 'FAILED'].includes(turn.status)
    );

  return { last, desktopRunning, writerBusy, running, sessionStatus, canBranch };
}

function unavailableMessage(index: Index) {
  return index.runtimes
    ? '暂无可用运行时，请联系管理员确认使用授权和连接状态。'
    : '当前租户尚未配置 Codex 执行工作区。请联系部署管理员。';
}

function Execution({
  enterprise,
  onDirty,
  onBusy,
  preferenceKey,
}: EnterprisePageProps & { preferenceKey?: string }) {
  const base =
    '/api/v1/enterprises/' +
    encodeURIComponent(enterprise) +
    '/agent-executions';
  const history = useHistory();
  const location = useLocation();
  const notice = useMemo(() => {
    const params = new URLSearchParams(location.search);
    return params.has('sessionId') ? params : undefined;
  }, [location]);
  const { stream, connecting } = useExecutionSocket<Index, Concurrency>(enterprise);
  const socket = stream?.socket;
  const [index, setIndex] = useState<Index>();
  const mobile = useMobileViewport();
  const focusComposer = useRef(false);
  const sessionsButton = useRef<HTMLButtonElement>(null);
  const [showSessions, setShowSessions] = useState(false);
  useEffect(() => {
    if (!mobile) {
      setShowSessions(false);
      focusComposer.current = false;
    }
  }, [mobile]);
  const [showAllRecent, setShowAllRecent] = useState(false);
  const latestIndex = useRef(index);
  latestIndex.current = index;
  const [lastChat, select] = useExecutionPreference(
    preferenceKey,
    'active-chat',
    'sessionStorage'
  );
  const [draftProjectId, selectDraftProject] = useExecutionPreference(
    preferenceKey,
    'draft-project',
    'sessionStorage'
  );
  // An explicit folder selection overrides the displayed chat until we switch chats.
  // Collapsing that folder clears the selection for a workspace-only draft.
  const [pickedProjectId, pickProject] = useState<string>();
  const [settingsView, setSettingsView] = useState<'settings' | 'import' | 'projects'>();
  const [importRuntime, setImportRuntime] = useState<ProjectRuntime>();
  const settingsButton = useRef<HTMLButtonElement>(null);
  const [filesProject, setFilesProject] = useState<Project>();
  const [projectDialog, setProjectDialog] =
    useState<{ id: string; initial?: Project; action?: ProjectAction; preferred?: ProjectRuntime }>();
  // A notification must never open the remembered chat or the newest chat first.
  const initialChat = useRef(notice ? '' : lastChat);
  const initialized = useRef(false);
  const selected = (index && lastChat) || '';
  const latestSelection = useRef(selected);
  latestSelection.current = selected;
  const {
    runtime: defaultRuntime,
    activeId: defaultRuntimeId,
    preferredId,
    chooseRuntime,
  } = useWorkspaceRuntime(preferenceKey, index?.runtimes);
  const initialRuntime = useRef(preferredId);
  const [savedSpeed, saveSpeed] = useExecutionPreference(
    preferenceKey,
    'model-speed'
  );
  const [savedPolicy, savePolicy] = useExecutionPreference(
    preferenceKey,
    selected ? 'sessions/' + selected + '/policy' : 'policy'
  );
  const [detail, setDetail] = useState<Detail>();
  // undefined identifies a successful HTTP fallback, null means no live detail.
  const [detailSource, setDetailSource] = useState<typeof socket | null>(null);
  const detailRequest = useRef<AbortController>();
  const [draft, setDraft] = useState('');
  const input = useRef<HTMLTextAreaElement>(null);
  const [suggestionsPreference, saveSuggestions] = useExecutionPreference(
    preferenceKey,
    'suggested-prompts'
  );
  const [prediction, setPrediction] = useState<{ url: string; text: string }>();
  const dismissed = useRef(new Set<string>());
  const [files, setFiles] = useState<File[]>([]);
  const fileInput = useRef<HTMLInputElement>(null);
  const fileDrafts = useRef<Record<string, File[]>>({});
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [indexError, setIndexError] = useState('');
  const [loadError, setLoadError] = useState('');
  const [refresh, setRefresh] = useState(0);
  const [version, reload] = useState(0);
  const [stopping, setStopping] = useState(false);
  const [branching, setBranching] = useState(false);
  const branchRequest = useRef<{ source: string; id: string }>();
  const focusBranch = useRef<string>();
  const [choice, setChoice] = useState<Selection>();
  const pending = useRef<
    Selection & {
      permissionPolicy: PermissionPolicy;
      serviceTier?: string;
      runtimeId?: string;
      projectId?: string;
      chatId: string;
      runId: string;
      prompt: string;
      files: File[];
    }
  >();
  const drafts = useRef<Record<string, string>>({});
  const locked = useRef(false);
  const panel = useRef<HTMLElement>(null);
  const [maximized, setMaximized] = useState(false);
  const conversationPane = useRef<HTMLDivElement>(null);
  const follow = useRef(true);
  const current = detail?.session.id === selected ? detail : undefined;
  const {
    inProject,
    runtimeUnavailable,
    sidebarRuntimeId,
    policies,
    canChooseModel,
    canReadLimits,
    nativeModelRuntime,
    hasHistory,
    acceptsFiles,
    canImport,
    hasSettings,
    importRuntimes,
    runtimes,
    projects,
    draftProject,
    sidebarSession,
    session,
    historyProject,
    readOnly,
    chosenRuntime,
    missingDraftProject,
    runtimeId,
    defaultDirectory,
  } = projectSelection(index, selected, current, defaultRuntimeId, draftProjectId);
  const sidebar = useMemo(
    () => runtimeSidebar(index, sidebarRuntimeId),
    [index, sidebarRuntimeId]
  );
  const pinnedSection = useSidebarSection('execution-pinned-projects', '置顶');
  const projectsSection = useSidebarSection('execution-projects', '项目');
  const deepSeek = chosenRuntime?.provider === 'DEEPSEEK_HARNESS';
  const recentSection = useSidebarSection(
    'execution-recent-chats',
    deepSeek ? '未分组' : '最近会话'
  );
  const pins = useProjectPins(base, sidebar, (pinned) => {
    const destination = pinned ? pinnedSection : projectsSection;
    destination.setExpanded(true);
    setRefresh((n) => n + 1);
  });
  const archivedProject = projects.find(
    (p) => p.archived && p.id === (session?.projectId || draftProject?.id)
  );
  const newChatProject = sidebar.projects.find(
    (project) =>
      !project.archived && project.id === (pickedProjectId ?? draftProject?.id ?? session?.projectId)
  );
  const { selectedUsage, sessionRuntime } = useRuntimeActivity(
    base,
    index,
    sidebarRuntimeId,
    session,
    stream?.usage
  );
  const { last, desktopRunning, writerBusy, running, sessionStatus, canBranch: branchAvailable } =
    sessionState(index, sidebarSession, current, readOnly, stopping);
  const canBranch = !archivedProject && !historyProject && hasHistory && branchAvailable;
  const inputDisabled =
    !index?.available || !!archivedProject || busy || (!!selected && !current) || desktopRunning;
  const suggestionsEnabled = suggestionsPreference !== 'off';
  function suggestionEndpoint() {
    if (!hasHistory || !index?.suggestedPromptsAvailable || !suggestionsEnabled) return '';
    if (archivedProject || historyProject || readOnly || desktopRunning || writerBusy || last?.status !== 'SUCCEEDED') return '';
    return base + '/' + selected + '/turns/' + last.id + '/suggestion';
  }
  const predictionUrl = suggestionEndpoint();
  const suggestion =
    !draft &&
    !files.length &&
    !busy &&
    predictionUrl &&
    prediction?.url === predictionUrl &&
    !dismissed.current.has(predictionUrl)
      ? prediction.text
      : '';

  useEffect(() => {
    if (!predictionUrl || dismissed.current.has(predictionUrl)) return;
    let active = true;
    api<{ text?: string }>(predictionUrl, 'post')
      .then((result) => {
        if (active)
          setPrediction({ url: predictionUrl, text: result.text || '' });
      })
      .catch(() => {
        if (active) setPrediction(undefined);
      });
    return () => {
      active = false;
    };
  }, [predictionUrl]);

  function dismissSuggestion() {
    dismissed.current.add(predictionUrl);
    setPrediction(undefined);
  }

  function acceptSuggestion() {
    setDraft(suggestion);
    dismissSuggestion();
    input.current?.focus();
  }

  const selectedPolicy = savedPolicy ?? current?.permissionPolicy;
  const permissionPolicy =
    policies?.find((policy) => policy === selectedPolicy) ?? 'ASK';
  const nativeModels = useNativeModels(base, nativeModelRuntime);
  const catalog = nativeModelRuntime
    ? nativeModels.catalog
    : canChooseModel
    ? codexCatalog(index, sidebarRuntimeId)
    : undefined;
  const { options, option, model, serviceTier, efforts, effort } =
    modelSelection(catalog, choice, last, savedSpeed, !!nativeModelRuntime);

  const acceptIndex = useCallback((result: Index) => {
    if (!initialized.current) {
      initialized.current = true;
      const saved = initialChat.current;
      const preferred = initialRuntime.current;
      const recent = result.runtimes?.some((item) => item.id === preferred)
        ? result.sessions.find((chat) => chatRuntime(chat, result.projects) === preferred)
        : result.sessions[0];
      select(saved === '' || (saved && result.sessions.some((chat) => chat.id === saved))
        ? saved : recent?.id || '');
    }
    const previous = latestSelection.current;
    if (
      latestIndex.current?.sessions.some((chat) => chat.id === previous) &&
      !result.sessions.some((chat) => chat.id === previous)
    ) {
      detailRequest.current?.abort();
      setDetail(undefined);
      select('');
    }
    setIndex(result);
    setIndexError('');
  }, [select]);

  useEffect(() => {
    if (stream?.index) acceptIndex(stream.index);
  }, [stream?.index, acceptIndex]);

  useEffect(() => {
    if (socket && !refresh) return;
    const controller = new AbortController();
    let timer: ReturnType<typeof setTimeout>;
    async function load(background = false) {
      if (document.hidden) {
        document.addEventListener('visibilitychange', resume, { once: true });
        return;
      }
      const before = latestIndex.current;
      try {
        const result = await api<Index>(base, 'get', undefined, controller.signal);
        if (controller.signal.aborted) return;
        if (!background || latestIndex.current === before) acceptIndex(result);
        if (!result.available && !result.runtimes) return;
      } catch (e) {
        if (controller.signal.aborted) return;
        if (!background || e.status === 403) setIndexError(errorText(e));
        if (!background || e.status === 403) return;
      }
      if (!socket) timer = setTimeout(() => load(true), 5000);
    }
    function resume() {
      void load();
    }
    // Let the socket deliver the initial snapshot before falling back to HTTP.
    if (connecting && !initialized.current && !refresh) timer = setTimeout(() => load(), 4000);
    else void load();
    return () => {
      clearTimeout(timer);
      document.removeEventListener('visibilitychange', resume);
      controller.abort();
    };
  }, [base, refresh, acceptIndex, socket, connecting]);

  const refreshKey = detailRefreshKey(sidebarSession, !!socket);
  const sessionUrl = historyProject
    ? base + '/projects/' + historyProject + '/sessions/' + selected
    : base + '/' + selected;
  useEffect(() => {
    if (!selected) return;

    let timer: ReturnType<typeof setTimeout>;
    let unsubscribe: (() => void) | undefined;
    let live: Detail | undefined;
    let supportsUpdates = true;
    async function load() {
      const controller = new AbortController();
      detailRequest.current = controller;
      try {
        let result: Detail | undefined;
        if (live) {
          const turn = live.turns[live.turns.length - 1];
          const url = sessionUrl + '/turns/' + turn.id + '/updates?revision=' + live.liveRevision;
          try {
            const update = await api<{
              revision: number;
              turn: Turn | null;
              contextUsage: Detail['contextUsage'];
              idleSeconds?: number | null;
            }>(url, 'get', undefined, controller.signal);
            const next = update.turn ?? (update.idleSeconds != null ? { ...turn, seconds: update.idleSeconds } : null);
            if (next?.id === turn.id) {
              result = {
                ...live,
                turns: [...live.turns.slice(0, -1), next],
                contextUsage: update.turn ? update.contextUsage : live.contextUsage,
                liveRevision: update.revision,
              };
            }
          } catch {
            if (controller.signal.aborted) return;
            supportsUpdates = false;
          }
          if (controller.signal.aborted) return;
        }
        const reconcile = result && result.turns[result.turns.length - 1]?.status !== 'RUNNING';
        if (!result) result = await api<Detail>(sessionUrl, 'get', undefined, controller.signal);
        if (controller.signal.aborted) return;
        setDetail(result);
        setDetailSource(socket);
        setLoadError('');
        const active = result.session.desktopRunning;
        const status = result.turns[result.turns.length - 1]?.status;
        const runningHere = status === 'RUNNING';
        const serverRunning = result.session.serverRunning ?? runningHere;
        setIndex((previous) => {
          const row = previous?.sessions.find((chat) => chat.id === selected);
          if (!row) return previous;
          const desktopRunning = active ?? row.desktopRunning;
          const writerBusy = result.session.writerBusy ?? row.writerBusy;
          if (
            row.desktopRunning === desktopRunning &&
            row.writerBusy === writerBusy &&
            !!row.serverRunning === serverRunning
          )
            return previous;
          return {
            ...previous,
            sessions: previous.sessions.map((chat) =>
              chat.id === selected
                ? { ...chat, desktopRunning, serverRunning, writerBusy }
                : chat
            ),
          };
        });
        if (!runningHere) setStopping(false);
        live = supportsUpdates && !historyProject && runningHere && result.liveRevision != null ? result : undefined;
        if (socket && !reconcile && (live || active || status === 'DESKTOP_RUNNING')) {
          const turn = result.turns[result.turns.length - 1];
          unsubscribe = socket.subscribe(
            live ? 'summer/session/sync' : 'thread/read',
            { threadId: selected, turnId: turn?.id, revision: live?.liveRevision, projectId: historyProject },
            (method, update) => {
              if (controller.signal.aborted) return;
              if (method === 'summer/session/detail') {
                setDetail((previous) => ({
                  ...update.detail,
                  turns: [
                    ...(previous?.turns.slice(0, update.prefix) ?? []),
                    ...update.detail.turns,
                  ],
                }));
                if (!update.running) reload((n) => n + 1);
                return;
              }
              if (update.turnId !== turn.id || update.threadId !== selected) return;
              setDetail((previous) => {
                const last = previous?.turns[previous.turns.length - 1];
                if (!previous || last?.id !== turn.id || previous.session.id !== selected) return previous;
                const next = update.turn ?? (typeof update.delta === 'string'
                  ? { ...last, text: last.text + update.delta, seconds: update.seconds } : null);
                return next ? { ...previous, turns: [...previous.turns.slice(0, -1), next],
                  contextUsage: update.contextUsage, liveRevision: update.revision } : previous;
              });
              if (method === 'turn/completed') reload((n) => n + 1);
            }
          );
        } else if (reconcile) timer = setTimeout(load, 0);
        else if (runningHere || active || status === 'DESKTOP_RUNNING')
          timer = setTimeout(load, live ? 80 : 1000);
      } catch (e) {
        if (!controller.signal.aborted) {
          if (e.status >= 400 && e.status < 500 && e.status !== 429)
            setDetail(undefined);
          setLoadError(errorText(e));
          if (e.status !== 403) timer = setTimeout(load, 5000);
        }
      }
    }
    function stopPolling() {
      unsubscribe?.();
      clearTimeout(timer);
      detailRequest.current?.abort();
    }
    function onVisibility() {
      stopPolling();
      live = undefined;
      if (!document.hidden && navigator.onLine) void load();
      else setDetailSource(null);
    }
    onVisibility();
    document.addEventListener('visibilitychange', onVisibility);
    window.addEventListener('offline', onVisibility);
    window.addEventListener('online', onVisibility);
    return () => {
      stopPolling();
      document.removeEventListener('visibilitychange', onVisibility);
      window.removeEventListener('offline', onVisibility);
      window.removeEventListener('online', onVisibility);
    };
  }, [
    base,
    selected,
    version,
    socket,
    sessionUrl,
    historyProject,
    refreshKey,
  ]);

  useVisibleReceipt(
    base,
    selected,
    historyProject,
    sidebarSession,
    current,
    [showSessions, settingsView, projectDialog, filesProject, loadError, running, desktopRunning].some(Boolean),
    setIndex
  );

  useEffect(() => {
    const pane = conversationPane.current;
    if (follow.current && pane) pane.scrollTop = pane.scrollHeight;
  }, [
    selected,
    last?.id,
    last?.text,
    last?.step,
    last?.steps?.length,
    last?.status,
    last?.approvals.length,
  ]);
  useEffect(() => {
    onDirty(Boolean(draft.trim()) || files.length > 0);
    return () => onDirty(false);
  }, [draft, files, onDirty]);
  useEffect(() => {
    onBusy(busy);
    return () => onBusy(false);
  }, [busy, onBusy]);

  const draftKey = selected || 'new/' + (draftProjectId || '');
  function openProjectDraft(projectId = '') {
    if (!projectId && chosenRuntime) chooseRuntime(chosenRuntime.id);
    open('', projectId);
    if (mobile && showSessions) focusComposer.current = true;
    else requestAnimationFrame(() => input.current?.focus());
  }

  const selectChat = useCallback((id: string) => {
    pickProject(undefined);
    select(id);
  }, [select]);

  const open = useCallback((id: string, projectId = '') => {
    setShowSessions(false);
    if (locked.current) return;
    const nextKey = id || 'new/' + projectId;
    if (draftKey === nextKey) {
      pickProject(undefined);
      return;
    }
    fileDrafts.current[draftKey] = files;
    setFiles(fileDrafts.current[nextKey] || []);
    drafts.current[draftKey] = draft;
    setDraft(drafts.current[nextKey] || '');
    if (!id) selectDraftProject(projectId);
    setChoice(undefined);
    pending.current = undefined;
    setLoadError('');
    setStopping(false);
    setError('');
    setDetail(undefined);
    follow.current = true;
    // A live index already contains every runtime. A second HTTP snapshot can
    // arrive after a newer socket update and restore the old sidebar.
    if (!id && !socket) setRefresh((n) => n + 1);
    selectChat(id);
  }, [draftKey, files, draft, selectDraftProject, selectChat, socket]);

  function switchRuntime(id: string | null) {
    if (locked.current || id === sidebarRuntimeId) return;
    if (id === null && sidebar.defaultChat) {
      open(sidebar.defaultChat.id);
      return;
    }
    if (!runtimes?.some((item) => item.id === id)) return;
    // Native sessions and project directories belong to their original runtime.
    // Reuse the workspace draft without copying their history or attachments.
    chooseRuntime(id);
    open('');
    setChoice(undefined);
    setError('');
  }

  const [openedNotice, setOpenedNotice] = useState<URLSearchParams>();
  const refreshedNotice = useRef<URLSearchParams>();
  useEffect(() => {
    if (!notice || notice === openedNotice || !index || busy) return;
    const sameEnterprise = (notice.get('tenantId') ?? notice.get('enterpriseId')) === enterprise;
    const chat = sameEnterprise && (
      index.sessions.find((row) => row.id === notice.get('sessionId')) ||
      index.sessions.find((row) => row.id === notice.get('threadId'))
    );
    // The inbox event can arrive before the socket publishes a new session.
    if (!chat && sameEnterprise && refreshedNotice.current !== notice) {
      refreshedNotice.current = notice;
      setRefresh((n) => n + 1);
      return;
    }
    setOpenedNotice(notice);
    open(chat ? chat.id : '');
    if (!chat) {
      setError(sameEnterprise
        ? '找不到这条消息对应的会话，可能已过期或无法访问。'
        : '这条消息属于其他租户，请切换到对应租户后再打开。');
    } else if (chat.id === selected) {
      follow.current = true;
      reload((n) => n + 1);
    }
  }, [notice, openedNotice, index, busy, enterprise, open, selected]);

  // Consume the link once, so a later manual selection survives refresh.
  useEffect(() => {
    if (!notice || notice !== openedNotice || busy || draft.trim() || files.length) return;
    const params = new URLSearchParams(notice);
    for (const key of ['tenantId', 'enterpriseId', 'sessionId', 'threadId']) params.delete(key);
    history.replace({ ...location, search: params.toString() });
  }, [notice, openedNotice, busy, draft, files, history, location]);

  useEffect(() => {
    if (focusBranch.current === selected && current && !inputDisabled) {
      focusBranch.current = undefined;
      input.current?.focus();
    }
  }, [selected, current, inputDisabled]);

  async function createBranch() {
    if (!canBranch || busy || locked.current) return;
    locked.current = true;
    setBusy(true);
    setBranching(true);
    setError('');
    try {
      // Retry a lost response with the original request id.
      if (branchRequest.current?.source !== selected)
        branchRequest.current = { source: selected, id: newId() };
      const result = socket ? await socket.call<Summary>('thread/fork', {
        threadId: selected, requestId: branchRequest.current.id,
      }) : await api<Summary>(
        base + '/' + selected + '/branches/' + branchRequest.current.id,
        'post'
      );
      if (!result?.id || result.id === selected)
        throw new Error('创建聊天分支失败，请刷新会话列表');
      branchRequest.current = undefined;
      detailRequest.current?.abort();
      drafts.current[draftKey] = draft;
      fileDrafts.current[draftKey] = files;
      pending.current = undefined;
      const child = { ...result, projectId: result.projectId ?? session?.projectId };
      setIndex((previous) => ({
        ...previous,
        sessions: [child, ...previous.sessions.filter((row) => row.id !== child.id)],
      }));
      setDetail(undefined);
      setLoadError('');
      setShowSessions(false);
      follow.current = true;
      focusBranch.current = child.id;
      selectChat(child.id);
    } catch (failure) {
      setError(errorText(failure));
    } finally {
      locked.current = false;
      setBranching(false);
      setBusy(false);
    }
  }

  const branchButton = canBranch && (
    <Button
      htmlType="button"
      type={writerBusy || desktopRunning ? 'primary' : 'secondary'}
      size="small"
      disabled={busy}
      loading={branching}
      onClick={createBranch}
    >
      创建聊天分支
    </Button>
  );

  function runtimeWarning() {
    if (!index?.available) return;
    if (runtimeUnavailable) return '当前运行时不可用，请切换运行时或等待恢复。';
    if (files.length && !acceptsFiles)
      return '所选运行时不支持附件，请移除附件或切换运行时。';
  }

  const warning = runtimeWarning();
  function canSend() {
    if (inputDisabled || writerBusy || readOnly || running) return false;
    if (missingDraftProject || warning || nativeModels.loading) return false;
    return !!draft.trim() || files.length > 0;
  }

  function addFiles(incoming: FileList) {
    if (inputDisabled || locked.current || !incoming.length) return;
    if (!acceptsFiles) {
      setError('所选运行时暂不支持附件。');
      return;
    }
    const next = [...files, ...Array.from(incoming)];
    if (
      next.length > 8 ||
      next.some((file) => file.size > 16 * 1024 * 1024) ||
      next.reduce((sum, file) => sum + file.size, 0) > 32 * 1024 * 1024
    ) {
      setError('每条指令最多添加 8 个附件，单个限 16 MiB，合计限 32 MiB。');
      return;
    }
    setFiles(next);
    setError('');
  }

  async function send() {
    if (!canSend() || locked.current) return;
    locked.current = true;
    setBusy(true);
    setError('');
    const prompt = draft.trim();
    const projectId = draftProject?.id || historyProject;
    try {
      if (
        !pending.current ||
        pending.current.prompt !== prompt ||
        pending.current.files !== files ||
        pending.current.runtimeId !== runtimeId ||
        pending.current.projectId !== projectId ||
        pending.current.model !== model ||
        pending.current.effort !== effort ||
        pending.current.serviceTier !== serviceTier ||
        pending.current.permissionPolicy !== permissionPolicy
      ) {
        const runId = newId();
        pending.current = {
          projectId,
          chatId: selected || runId,
          runtimeId,
          files,
          runId,
          prompt,
          permissionPolicy,
          model,
          effort,
          serviceTier,
        };
      }
      const { chatId, runId } = pending.current;
      const url = base + '/' + chatId + '/turns/' + runId;
      let result: Detail;
      if (files.length) {
        const body = new FormData();
        if (projectId) body.append('projectId', projectId);
        if (runtimeId) body.append('runtimeId', runtimeId);
        if (prompt) body.append('prompt', prompt);
        if (model) body.append('model', model);
        if (effort) body.append('effort', effort);
        if (serviceTier) body.append('serviceTier', serviceTier);
        if (policies?.length) body.append('permissionPolicy', permissionPolicy);
        files.forEach((file) => body.append('files', file, file.name));
        result = await api<Detail>(url + '/attachments', 'post', body);
      } else {
        const instruction = {
          projectId,
          runtimeId,
          prompt,
          model,
          effort,
          serviceTier,
          permissionPolicy: policies?.length ? permissionPolicy : undefined,
        };
        result = socket ? await socket.call<Detail>('turn/start', {
          threadId: chatId, turnId: runId, ...instruction,
        }) : await api<Detail>(url, 'post', instruction);
      }
      setFiles([]);
      delete fileDrafts.current[draftKey];
      pending.current = undefined;
      delete drafts.current[draftKey];
      setChoice(undefined);
      setDraft('');
      detailRequest.current?.abort();
      setDetail(result);
      setLoadError('');
      setIndex((previous) => ({
        ...previous,
        sessions: [
          result.session,
          ...previous.sessions.filter((s) => s.id !== chatId),
        ],
      }));
      follow.current = true;
      selectChat(chatId);
      reload((n) => n + 1);
    } catch (e) {
      setError(errorText(e));
      if (selected) reload((n) => n + 1);
    } finally {
      locked.current = false;
      setBusy(false);
    }
  }

  async function approve(id: string, allow: boolean) {
    if (!running || locked.current) return;
    locked.current = true;
    setBusy(true);
    try {
      const receipt = socket ? await socket.call<string>('summer/approval/respond', {
        threadId: selected, turnId: last.id, approvalId: id, allow,
      }) : await api<string>(
        base + '/' + selected + '/turns/' + last.id + '/approvals/' + id,
        'post',
        { allow }
      );
      if (!['ACCEPTED', 'ALREADY_APPLIED'].includes(receipt))
        throw new Error('审批未生效，请检查当前执行状态。');
      reload((n) => n + 1);
    } catch (e) {
      setError(errorText(e));
    } finally {
      locked.current = false;
      setBusy(false);
    }
  }

  async function stop() {
    if (!running || locked.current) return;
    locked.current = true;
    setBusy(true);
    setStopping(true);
    try {
      const receipt = socket ? await socket.call<string>('turn/interrupt', {
        threadId: selected, turnId: last.id,
      }) : await api<string>(
        base + '/' + selected + '/turns/' + last.id + ':stop',
        'post'
      );
      if (!['ACCEPTED', 'ALREADY_APPLIED', 'INACTIVE'].includes(receipt))
        throw new Error('中断请求尚未确认，请重试。');
    } catch (e) {
      setStopping(false);
      setError(errorText(e));
    } finally {
      locked.current = false;
      setBusy(false);
    }
  }

  function chatButton(chat: Summary, list: 'project' | 'recent') {
    const activity = chat.serverRunning
      ? 'server'
      : chat.desktopRunning
      ? 'client'
      : undefined;
    const unread = !activity && chat.readState?.unread;
    const status = activity
      ? activity === 'server' ? serverRunningLabel : labels.DESKTOP_RUNNING
      : unread ? '未读' : undefined;
    return (
      <button
        key={chat.id}
        type="button"
        title={chat.title}
        aria-label={status ? chat.title + ' ' + status : undefined}
        aria-current={selected === chat.id ? 'page' : undefined}
        disabled={busy}
        onClick={() => open(chat.id)}
      >
        {list === 'recent' && <IconMessage />}
        <span>{chat.title}</span>
        {unread && <span className="execution-unread-dot" aria-hidden="true" />}
        {activity && (
          <span
            className="execution-activity-ring"
            data-source={activity}
            aria-hidden="true"
          />
        )}
      </button>
    );
  }

  function manageProject(initial: Project, action?: ProjectAction) {
    setProjectDialog({ id: initial.id, initial, action });
  }

  function projectRow(project: Project, pinned: boolean) {
    return (
      <ProjectGroup
        key={project.id}
        project={project}
        pinned={pinned}
        togglePin={project.codexProjectId && index.codexImportAvailable && !pins.saving
          ? () => pins.togglePin(project, !pinned)
          : undefined}
        chosen={newChatProject?.id === project.id}
        choose={pickProject}
        chats={sidebar.sessions.filter((chat) => chat.projectId === project.id)}
        renderChat={(chat) => chatButton(chat, 'project')}
        busy={busy}
        files={() => setFilesProject(project)}
        edit={(action) => manageProject(project, action)}
        startChat={() => openProjectDraft(project.id)}
      >
        {draftProject?.id === project.id && (
          <button
            type="button"
            aria-current="page"
            onClick={() => openProjectDraft(project.id)}
          >
            <span>新会话</span>
          </button>
        )}
      </ProjectGroup>
    );
  }

  const activeCount = sidebar.sessions.filter(
    (chat) => chat.serverRunning || chat.desktopRunning
  ).length;
  const activitySummary = (id?: string) => (
    <span
      id={id}
      className="execution-active-count"
      role="status"
      aria-atomic="true"
      title={
        selectedUsage &&
        `运行中会话 ${activeCount}，${chosenRuntime?.name || '默认工作区'} 当前并发 ${selectedUsage.currentConcurrency}，最大并发 ${selectedUsage.maxConcurrency}`
      }
    >
      {!!activeCount && (
        <span className="execution-activity-ring" aria-hidden="true" />
      )}
      {executionActivity(activeCount, selectedUsage?.maxConcurrency)}
    </span>
  );

  function sessionSections() {
    const recent = deepSeek
      ? sidebar.sessions.filter(
          (chat) => !sidebar.projects.some((p) => p.id === chat.projectId && !p.archived)
        )
      : sidebar.sessions;
    return (
      <div key={sidebarRuntimeId} className="execution-session-sections">
        {index?.projects && (
          <>
            {pins.pinned.length > 0 && (
              <SidebarSection
                section={pinnedSection}
                className="execution-project-tree"
              >
                {pins.pinned.map((project) => projectRow(project, true))}
              </SidebarSection>
            )}
            <SidebarSection
              section={projectsSection}
              className="execution-project-tree"
              action={
                <span className="execution-session-actions">
                  <Button
                    type="text"
                    size="mini"
                    icon={<IconList />}
                    aria-label="项目管理"
                    title="项目管理"
                    disabled={busy}
                    onClick={() => setSettingsView('projects')}
                  />
                  <Button
                    type="text"
                    size="mini"
                    icon={<IconPlus />}
                    aria-label="创建项目"
                    title="创建项目"
                    disabled={busy}
                    onClick={() => setProjectDialog({ id: newId() })}
                  />
                </span>
              }
            >
              {pins.regular.map((project) => projectRow(project, false))}
            </SidebarSection>
          </>
        )}
        <SidebarSection
          section={recentSection}
          className="execution-recent-chats"
          status={activitySummary(mobile ? undefined : 'execution-menu-activity')}
          action={
            <Button
              type="text"
              size="mini"
              icon={<IconRefresh />}
              aria-label="刷新会话"
              onClick={() => {
                setRefresh((n) => n + 1);
                reload((n) => n + 1);
              }}
              disabled={busy}
            />
          }
        >
          <ChatList
            listId="execution-recent-chat-list"
            chats={recent}
            renderChat={(chat) => chatButton(chat, 'recent')}
            expanded={showAllRecent}
            toggle={() => setShowAllRecent((previous) => !previous)}
          />
          {index?.available && !sidebar.sessions.length && (
            <span className="execution-project-empty">暂无会话</span>
          )}
        </SidebarSection>
      </div>
    );
  }

  function mergeSavedProjects(saved: Project[]) {
    const ids = new Set(saved.map((project) => project.id));
    setIndex((previous) => ({
      ...previous,
      projects: [
        ...previous.projects.filter((project) => !ids.has(project.id)),
        ...saved,
      ].sort((a, b) => a.name.localeCompare(b.name)),
    }));
  }

  const loadingIndex = !index && !indexError;
  function executionToolbar() {
    return (
      <div className="execution-toolbar" role="group" aria-label="执行会话">
        {mobile && (
          <label className="execution-session-actions">
            <Button
              ref={sessionsButton}
              className="execution-session-toggle"
              type="text"
              size="small"
              icon={<IconMenu aria-hidden />}
              aria-label="会话"
              aria-describedby="execution-menu-activity"
              aria-controls="execution-session-list"
              aria-expanded={showSessions}
              aria-haspopup="dialog"
              onClick={() => setShowSessions(true)}
            >
              <span className="execution-session-label">会话</span>
            </Button>
            {activitySummary('execution-menu-activity')}
          </label>
        )}
        <div className="execution-sidebar-heading">
          {loadingIndex && (
            <span className="runtime-placeholder" role="status" aria-label="正在加载运行时" />
          )}
          {index?.available && runtimes && (
            <RuntimePicker
              runtimes={runtimes}
              runtimeId={sidebarRuntimeId}
              hasDefaultWorkspace={!!sidebar.defaultChat}
              preferenceKey={preferenceKey}
              mobile={mobile}
              disabled={busy}
              onSwitch={switchRuntime}
              getPopupContainer={executionPopupContainer}
              describe={(id) => {
                const list = runtimeSidebar(index, id);
                return list.projects.length + ' 个项目 · ' + list.sessions.length + ' 条会话';
              }}
            />
          )}
          <RuntimePermission
            index={index}
            readOnly={readOnly}
            permissionPolicy={permissionPolicy}
          />
          {canReadLimits && (
            <RuntimeLimits
              key={base + '/' + chosenRuntime?.id}
              base={base}
              runtime={chosenRuntime}
            />
          )}
        </div>
        {hasSettings && (
          <Button
            className="execution-settings-button"
            ref={settingsButton}
            aria-label="智能体设置"
            title="智能体设置"
            type="text"
            size="small"
            icon={<IconTool aria-hidden />}
            aria-haspopup="dialog"
            onClick={() => setSettingsView('settings')}
          />
        )}
      </div>
    );
  }

  const maximizeLabel = maximized ? '还原' : '最大化';
  function closeSettings() {
    setImportRuntime(undefined);
    setSettingsView(undefined);
    requestAnimationFrame(() => settingsButton.current?.focus());
  }
  return (
    <section
      ref={panel}
      className="agent-execution"
      aria-label="智能体"
      tabIndex={maximized ? -1 : undefined}
      data-fullscreen={maximized || undefined}
      onKeyDown={(event) => {
        if (
          maximized &&
          !showSessions &&
          !settingsView &&
          !filesProject &&
          !projectDialog &&
          event.key === 'Escape' &&
          !event.nativeEvent.isComposing &&
          !event.defaultPrevented
        ) {
          event.preventDefault();
          setMaximized(false);
        }
      }}
    >
      {executionToolbar()}
      <SessionPanel
        mobile={mobile}
        visible={showSessions}
        getPopupContainer={() => panel.current || document.body}
        onCancel={() => setShowSessions(false)}
        afterClose={() => {
          if (focusComposer.current) input.current?.focus();
          else sessionsButton.current?.focus();
          focusComposer.current = false;
        }}
      >
        <Button
          type="primary"
          long
          icon={<IconPlus />}
          disabled={busy || !index}
          onClick={() => openProjectDraft(newChatProject?.id)}
        >
          新建会话
        </Button>
        {sessionSections()}
      </SessionPanel>
      {settingsView === 'projects' && (
        <ProjectManager
          visible={!projectDialog}
          projects={projects}
          sessions={index.sessions}
          runtimes={runtimes || []}
          preferred={sidebarRuntimeId}
          container={() => panel.current || document.body}
          close={() => setSettingsView(undefined)}
          create={(preferred) => setProjectDialog({ id: newId(), preferred })}
          importProjects={canImport ? (target) => {
            setImportRuntime(target);
            setSettingsView('import');
          } : undefined}
          open={(project) => {
            setSettingsView(undefined);
            openProjectDraft(project.id);
          }}
          manage={manageProject}
        />
      )}
      {settingsView === 'settings' && hasSettings && (
        <Modal
          title="智能体设置"
          visible
          focusLock
          autoFocus
          getPopupContainer={() => panel.current || document.body}
          style={{ width: 360, maxWidth: 'calc(100vw - 24px)' }}
          onCancel={closeSettings}
          footer={<Button onClick={closeSettings}>完成</Button>}
        >
          <div className="execution-settings">
            {index.suggestedPromptsAvailable && (
              <label className="execution-setting">
                <span>提示词推荐</span>
                <Switch
                  aria-label="提示词推荐"
                  checked={suggestionsEnabled}
                  onChange={(checked) => saveSuggestions(checked ? 'on' : 'off')}
                />
              </label>
            )}
            {canImport && (
              <button
                className="execution-setting"
                type="button"
                disabled={busy}
                onClick={() => setSettingsView('import')}
              >
                <span>从运行时导入项目</span>
                <IconRight aria-hidden />
              </button>
            )}
          </div>
        </Modal>
      )}
      {settingsView === 'import' && canImport && (
        <RuntimeImportDialog
          base={base}
          projects={projects}
          runtimes={importRuntimes || []}
          preferred={importRuntime || chosenRuntime || defaultRuntime}
          container={() => panel.current || document.body}
          changed={(directories, refresh) => {
            if (directories.length) {
              mergeSavedProjects(directories);
              projectsSection.setExpanded(true);
            }
            // Native imports can also replace dynamic projects and link history.
            if (refresh) setRefresh((n) => n + 1);
          }}
          close={closeSettings}
        />
      )}
      {filesProject && (
        <ProjectFilesDialog
          key={filesProject.id}
          project={filesProject}
          enterprise={enterprise}
          base={base}
          container={() => panel.current || document.body}
          close={() => setFilesProject(undefined)}
        />
      )}
      {projectDialog && (
        <ProjectDialog
          key={projectDialog.id}
          initial={projectDialog.initial}
          action={projectDialog.action}
          base={base}
          container={() => panel.current || document.body}
          runtimes={runtimes || []}
          preferred={projectDialog.preferred || chosenRuntime || defaultRuntime}
          close={() => setProjectDialog(undefined)}
          save={async (values) => {
            if (isDynamicProject(projectDialog.initial)) {
              const {
                runtimeId,
                localDirectory,
                repositoryId,
                repositoryDirectory,
              } = values;
              await api<Project>(
                base + '/projects/codex/' + projectDialog.initial.codexProjectId,
                'put',
                { runtimeId, localDirectory, repositoryId, repositoryDirectory }
              );
              setRefresh((n) => n + 1);
              return;
            }
            const project = await api<Project>(
              base + '/projects/' + projectDialog.id,
              'put',
              values
            );
            if (values.archived !== undefined && project.archived !== values.archived)
              throw new Error('服务端未确认项目状态，请刷新后重试');
            mergeSavedProjects([project]);
            if (values.archived !== undefined) {
              if (project.archived) {
                if (pickedProjectId === project.id) pickProject(undefined);
                Message.success('项目已归档，可在项目管理中恢复');
              } else {
                projectsSection.setExpanded(true);
                pinnedSection.setExpanded(true);
                Message.success('项目已恢复');
              }
            }
            if (!projectDialog.initial) {
              setSettingsView(undefined);
              projectsSection.setExpanded(true);
              open('', project.id);
            }
          }}
          remove={async () => {
            await api(
              base +
                '/projects/' +
                projectDialog.id +
                '?version=' +
                projectDialog.initial.version,
              'delete'
            );
            if (
              (!selected && draftProjectId === projectDialog.id) ||
              (readOnly && session?.projectId === projectDialog.id)
            )
              open('');
            if (pickedProjectId === projectDialog.id) pickProject(undefined);
            if (projectDialog.initial.codexProjectId) setRefresh((n) => n + 1);
            setIndex((previous) => ({
              ...previous,
              projects: previous.projects.filter(
                (item) => item.id !== projectDialog.id
              ),
            }));
          }}
        />
      )}
      <div
        className="execution-main"
        ref={conversationPane}
        onScroll={(event) => {
          const el = event.currentTarget;
          follow.current =
            el.scrollHeight - el.scrollTop - el.clientHeight < 80;
        }}
      >
        <div className="execution-heading">
          <ExecutionHeader
            loading={loadingIndex}
            session={session}
            status={sessionStatus}
            sessionRuntime={sessionRuntime}
            sessionUsage={selectedUsage}
            fullscreenControl={
              <Button
                type="text"
                size="small"
                aria-label={maximizeLabel}
                title={maximizeLabel}
                icon={maximized ? <IconFullscreenExit /> : <IconFullscreen />}
                onClick={() => setMaximized((previous) => !previous)}
              />
            }
          >
            {!writerBusy && !desktopRunning && branchButton}
          </ExecutionHeader>
          {(error || loadError || indexError) && (
            <Alert
              type="error"
              content={error || loadError || indexError}
              action={
                <Button
                  size="mini"
                  onClick={() =>
                    selected && (error || loadError) ? reload((n) => n + 1) : setRefresh((n) => n + 1)
                  }
                >
                  刷新
                </Button>
              }
            />
          )}
          {warning && <Alert type="warning" content={warning} />}
          {missingDraftProject && index && (
            <Alert
              type="warning"
              content="原项目已移除，请选择其他项目或新建会话。"
            />
          )}
          {index && !index.available && (
            <Alert
              type="info"
              content={unavailableMessage(index)}
            />
          )}
        </div>
        <div className="execution-log">
          {!index || (selected && !current) ? (
            !error && !loadError && !indexError && <Spin />
          ) : !current ? (
            <Empty
              description={
                draftProject
                  ? '在「' + draftProject.name + '」中开始新会话'
                  : '输入第一条指令，开始新的执行会话'
              }
            />
          ) : (
            current.turns.map((turn) => (
              <article key={turn.id}>
                {turn.attachments?.length > 0 && (
                  <ul
                    className="execution-attachments sent-attachments"
                    aria-label="已发送附件"
                  >
                    {turn.attachments.map((file, i) => (
                      <SentAttachment
                        key={i}
                        {...file}
                        base={sessionUrl + '/turns/' + encodeURIComponent(turn.id) + '/files/'}
                      />
                    ))}
                  </ul>
                )}
                {turn.prompt && (
                  <p className="execution-prompt">
                    {turn.promptSource === 'dot' && <strong className="execution-sender">来自 Dot</strong>}
                    {turn.prompt}
                  </p>
                )}
                <div className="execution-status" role="status">
                  {labels[turn.status] || turn.status} ·{' '}
                  {turn === last && (turn.status === 'DESKTOP_RUNNING' || turn.status === 'RUNNING')
                    ? <LiveDuration
                        key={sessionUrl}
                        seconds={turn.seconds}
                        desktop={turn.status === 'DESKTOP_RUNNING'}
                        paused={!!loadError || detailSource !== socket}
                      />
                    : formatDuration(turn.seconds)}
                </div>
                <RecentSteps
                  key={sessionUrl}
                  turn={turn}
                  sessionUrl={sessionUrl}
                >
                  {(images, resolvingImages) => (
                    <TurnAnswer
                      turn={turn}
                      sessionUrl={sessionUrl}
                      images={images}
                      resolvingImages={resolvingImages}
                      roots={[
                        current.session.workspace,
                        ...(runtimes || []).map((item) => item.workspace),
                      ]}
                    />
                  )}
                </RecentSteps>
                {turn.approvals.map((approval) => (
                  <div className="execution-approval" key={approval.id}>
                    <strong>
                      {approval.action === 'FILE_CHANGE'
                        ? '确认文件修改'
                        : approval.action === 'NETWORK_ACCESS'
                        ? '确认网络访问'
                        : approval.action === 'TOOL'
                        ? '确认工具调用'
                        : '确认命令执行'}
                    </strong>
                    <pre>{approval.summary}</pre>
                    <Button
                      disabled={busy}
                      onClick={() => approve(approval.id, true)}
                    >
                      允许一次
                    </Button>
                    <Button
                      disabled={busy}
                      onClick={() => approve(approval.id, false)}
                    >
                      拒绝
                    </Button>
                  </div>
                ))}
                {turn.error && <Alert type="error" content={turn.error} />}
              </article>
            ))
          )}
        </div>
        {archivedProject && !running ? (
          <Alert
            className="execution-history-note"
            type="info"
            content="项目已归档，恢复后可继续执行。"
            action={
              <Button size="small" onClick={() => manageProject(archivedProject, 'restore')}>
                恢复项目
              </Button>
            }
          />
        ) : readOnly ? (
          <Alert
            className="execution-history-note"
            type="info"
            {...{ role: 'status' }}
            content={
              desktopRunning
                ? '客户端执行中，可在这里查看进度。'
                : '此会话来自本机 Codex，可在这里查看历史消息。'
            }
          />
        ) : (
          <div className="execution-composer">
            {(writerBusy || desktopRunning) && (
              <div
                className="execution-history-note execution-occupied"
                id={desktopRunning ? 'execution-client-busy' : 'execution-writer-busy'}
              >
                <span role="status">
                  {desktopRunning ? '客户端执行中' : '会话被占用，可编辑草稿'}
                </span>
                {branchButton}
              </div>
            )}
            <form
              onDragOver={(event) => {
                if (event.dataTransfer.types.includes('Files'))
                  event.preventDefault();
              }}
              onDrop={(event) => {
                if (event.dataTransfer.files.length) {
                  event.preventDefault();
                  addFiles(event.dataTransfer.files);
                }
              }}
              onPaste={(event) => {
                if (event.clipboardData.files.length) {
                  event.preventDefault();
                  addFiles(event.clipboardData.files);
                }
              }}
              onSubmit={(event) => {
                event.preventDefault();
                send();
              }}
            >
              <input
                type="file"
                ref={fileInput}
                aria-label="选择图片或附件"
                disabled={inputDisabled || !acceptsFiles}
                hidden
                multiple
                onChange={(e) => {
                  addFiles(e.target.files);
                  e.target.value = '';
                }}
              />
              {files.length > 0 && (
                <ul className="execution-attachments" aria-label="待发送附件">
                  {files.map((file, i) => (
                    <AttachmentPreview
                      key={i + ':' + file.name}
                      file={file}
                      disabled={inputDisabled}
                      remove={() => setFiles(files.filter((_, j) => i !== j))}
                    />
                  ))}
                </ul>
              )}
              <div className="execution-input" data-value={draft}>
                <textarea
                  ref={input}
                  aria-label="执行指令"
                  aria-describedby={
                    desktopRunning
                      ? 'execution-client-busy'
                      : writerBusy
                      ? 'execution-writer-busy'
                      : suggestion
                      ? 'execution-accept-suggestion'
                      : undefined
                  }
                  placeholder={suggestion || '输入执行指令…'}
                  rows={1}
                  maxLength={8000}
                  value={draft}
                  disabled={inputDisabled}
                  onChange={(event) => setDraft(event.target.value)}
                  onKeyDown={(event) => {
                    if (event.nativeEvent.isComposing || event.keyCode === 229)
                      return;
                    if (
                      suggestion &&
                      event.key === 'Tab' &&
                      !event.shiftKey &&
                      !event.ctrlKey &&
                      !event.metaKey &&
                      !event.altKey
                    ) {
                      event.preventDefault();
                      acceptSuggestion();
                    } else if (suggestion && event.key === 'Escape') {
                      event.preventDefault();
                      dismissSuggestion();
                    } else if (event.key === 'Enter' && !event.shiftKey) {
                      event.preventDefault();
                      send();
                    }
                  }}
                />
              </div>
              {suggestion && (
                <button
                  id="execution-accept-suggestion"
                  className="execution-accept-suggestion"
                  type="button"
                  onClick={acceptSuggestion}
                >
                  按 <kbd>Tab</kbd> 键接受
                </button>
              )}
              <footer>
                <Button
                  aria-label="添加图片或附件"
                  title="添加图片或附件"
                  type="text"
                  icon={<IconPlus />}
                  disabled={inputDisabled || !acceptsFiles}
                  onClick={() => fileInput.current?.click()}
                />

                {policies?.length > 1 && (
                  <PermissionPicker
                    key={'policy-' + selected + '-' + !!desktopRunning}
                    value={permissionPolicy}
                    policies={policies}
                    disabled={inputDisabled || running}
                    onChange={savePolicy}
                  />
                )}
                <div className="execution-directory">
                  {defaultDirectory && (
                    <Tooltip
                      getPopupContainer={executionPopupContainer}
                      content={defaultDirectory}
                      trigger={['hover', 'focus', 'click']}
                    >
                      <span
                        role="img"
                        aria-label={inProject ? '项目目录' : '默认目录'}
                        tabIndex={0}
                      >
                        <IconFolder
                          className="execution-directory-icon"
                          aria-hidden
                        />
                        <span className="execution-directory-label">
                          {inProject ? '项目目录' : '默认目录'}
                        </span>
                      </span>
                    </Tooltip>
                  )}
                </div>
                {index && (
                  <ContextWindowUsage
                    key={sidebarRuntimeId + '-' + selected}
                    usage={current?.contextUsage}
                    mobile={mobile}
                  />
                )}
                {index?.available && canChooseModel &&
                  (options.length ? (
                    <ModelPicker
                      key={selected + '-' + sidebarRuntimeId + '-' + !!desktopRunning}
                      native={!!nativeModelRuntime}
                      options={options}
                      option={option}
                      levels={efforts}
                      effort={effort}
                      disabled={inputDisabled}
                      includeDefault={!catalog?.defaultModel}
                      serviceTier={serviceTier}
                      onTierChange={saveSpeed}
                      onChange={setChoice}
                    />
                  ) : (
                    <button
                      type="button"
                      className="picker-retry"
                      disabled={inputDisabled || nativeModels.loading}
                      onClick={nativeModelRuntime ? nativeModels.reload : () => setRefresh((n) => n + 1)}
                    >
                      {nativeModels.loading ? '正在加载模型…' : '使用运行时默认值 · 重试加载模型'}
                    </button>
                  ))}
                {running ? (
                  <Button
                    aria-label={stopping ? '正在停止' : '停止执行'}
                    icon={<IconStop />}
                    disabled={busy || stopping}
                    onClick={stop}
                  >
                    <span className="execution-action-label">
                      {stopping ? '正在停止' : '停止执行'}
                    </span>
                  </Button>
                ) : (
                  <Button
                    htmlType="submit"
                    type="primary"
                    disabled={!canSend()}
                    aria-label="发送"
                    icon={<IconSend />}
                  >
                    <span className="execution-action-label">发送</span>
                  </Button>
                )}
              </footer>
            </form>
          </div>
        )}
      </div>
    </section>
  );
}

function AccountExecution(props: EnterprisePageProps) {
  const subject = useSelector((state: GlobalState) => state.userInfo?.subject);
  const preferenceKey = subject
    ? 'summer.agent-execution/' +
      encodeURIComponent(subject) +
      '/' +
      encodeURIComponent(props.enterprise)
    : undefined;
  return (
    <Execution key={preferenceKey} {...props} preferenceKey={preferenceKey} />
  );
}

export default function AgentExecutionPage() {
  return <ActiveEnterprisePage page={AccountExecution} />;
}
