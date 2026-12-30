import React, { useEffect, useRef, useState } from 'react';
import {
  IconCodeSquare,
  IconEdit,
  IconFile,
  IconFolder,
  IconSearch,
  IconTool,
} from '@arco-design/web-react/icon';
import { api } from './api';

export type Step = {
  stepId: string;
  kind: string;
  label: string;
  state: 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'DENIED';
};
type TurnSteps = {
  text: string;
  id: string;
  status: string;
  step: string;
  steps?: Step[];
  stepsDeferred?: boolean;
  hasInlineMessages?: boolean;
};
const icons = {
  command: IconCodeSquare,
  edit: IconEdit,
  read: IconFile,
  list: IconFolder,
  search: IconSearch,
  webSearch: IconSearch,
};
const states = {
  RUNNING: '进行中',
  SUCCEEDED: '',
  FAILED: '失败',
  DENIED: '已拒绝',
};

const speakers = new Map([
  ['dot', '来自 Dot'],
  ['dotTask', '发给子会话'],
  ['dotReply', '回复 Dot'],
  ['feedback', '你的反馈'],
  ['question', '需要确认'],
  ['notice', '助手消息'],
]);

function standalone(step: Step) {
  return step.kind === 'commentary' || speakers.has(step.kind);
}

// A completed Codex summary can contain just the opening prompt and the final
// answer. Limit speculative reads when several short turns share the viewport.
const pendingReads = new Set<() => Promise<void>>();
let activeReads = 0;
function readNext() {
  if (activeReads >= 2) return;
  const next = pendingReads.values().next();
  if (next.done) return;
  pendingReads.delete(next.value);
  activeReads++;
  void next.value().finally(() => {
    activeReads--;
    readNext();
  });
}

function StepList({ steps, running }: { steps: Step[]; running: boolean }) {
  const groups: { step: Step; count: number }[][] = [];
  for (const step of steps) {
    let group = groups[groups.length - 1];
    if (
      !group ||
      standalone(step) ||
      standalone(group[0].step)
    ) {
      group = [];
      groups.push(group);
    }
    const previous = group[group.length - 1];
    if (
      previous?.step.kind === step.kind &&
      previous.step.label === step.label &&
      previous.step.state === step.state
    ) {
      previous.count++;
    } else {
      group.push({ step, count: 1 });
    }
  }
  return (
    <ol className="execution-steps">
      {groups.map((group) => {
        const first = group[0].step;
        const sender = speakers.get(first.kind);
        if (sender)
          return (
            <li className={'step-message step-' + first.kind} key={first.stepId}>
              <strong className="execution-sender">{sender}</strong>
              {first.label}
            </li>
          );
        if (first.kind === 'commentary')
          return (
            <li className="step-commentary" key={first.stepId}>
              {first.label}
            </li>
          );
        return (
          <li key={first.stepId}>
            <ol className="step-operations" aria-label="工具操作" tabIndex={0}>
              {group.map(({ step, count }) => {
                const Icon = icons[step.kind] || IconTool;
                const status =
                  !running && step.state === 'RUNNING'
                    ? '未完成'
                    : states[step.state];
                return (
                  <li className="step-operation" key={step.stepId}>
                    <Icon aria-hidden="true" />
                    <span>
                      {step.label}
                      {count > 1 && ' × ' + count}
                      {status && ' · ' + status}
                    </span>
                  </li>
                );
              })}
            </ol>
          </li>
        );
      })}
    </ol>
  );
}

export default function RecentSteps({
  turn,
  sessionUrl,
  children,
}: {
  turn: TurnSteps;
  sessionUrl: string;
  children: (images: Step[], resolvingImages: boolean) => React.ReactNode;
}) {
  const [open, setOpen] = useState(false);
  const [loaded, setLoaded] = useState<{ steps: Step[]; running: boolean }>();
  const [error, setError] = useState('');
  const running = ['RUNNING', 'DESKTOP_RUNNING'].includes(turn.status);
  const details = useRef<HTMLDetailsElement>(null);
  const [visible, setVisible] = useState(false);
  // Prioritize visible images and turns already known to have messages.
  const candidate =
    turn.stepsDeferred &&
    !running &&
    (!turn.text ||
      /\.(?:png|jpe?g|webp|gif)\b|生成(?:了)?图片|图片已生成/i.test(turn.text));
  useEffect(() => {
    if (!turn.stepsDeferred || !details.current) return;
    const observer = new IntersectionObserver(([entry]) =>
      setVisible(entry.isIntersecting)
    );
    // The image can be on screen while the steps summary is above the viewport.
    observer.observe(details.current.closest('article') || details.current);
    return () => observer.disconnect();
  }, [turn.stepsDeferred]);
  const priority = Boolean(open || candidate || turn.hasInlineMessages);
  const requested =
    turn.stepsDeferred &&
    (open || (visible && !error)) &&
    (loaded?.running !== running || (running && priority));
  useEffect(() => {
    if (!requested) return;
    const controller = new AbortController();
    let timer: ReturnType<typeof setTimeout>;
    async function load() {
      try {
        const detail = await api<{ turns: TurnSteps[] }>(
          sessionUrl + '?stepsTurnId=' + encodeURIComponent(turn.id),
          'get',
          undefined,
          controller.signal
        );
        if (controller.signal.aborted) return;
        const result = detail.turns.find((row) => row.id === turn.id)?.steps;
        if (!result) throw Error('无法读取该轮步骤');
        setLoaded({ steps: result, running });
        setError('');
        if (running && priority) timer = setTimeout(load, 2000);
      } catch (e) {
        if (!controller.signal.aborted)
          setError(e.message || '读取失败，请收起后重试');
      }
    }
    setError('');
    if (priority) void load();
    else {
      // Let initial positioning and fast scrolling settle before reading.
      timer = setTimeout(() => {
        pendingReads.add(load);
        readNext();
      }, 200);
    }
    return () => {
      clearTimeout(timer);
      pendingReads.delete(load);
      controller.abort();
    };
  }, [requested, priority, turn.id, running, sessionUrl]);
  const steps = turn.stepsDeferred ? loaded?.steps : turn.steps;
  const messages = (steps || []).filter(step => speakers.has(step.kind));
  const images = running
    ? []
    : (steps || []).filter(
        (step) => step.kind === 'image' && step.state === 'SUCCEEDED'
      );
  return (
    <>
      {(turn.stepsDeferred || !!steps?.length || !!turn.step) && (
        <details
          ref={details}
          onToggle={(event) =>
            setOpen(event.currentTarget.hasAttribute('open'))
          }
        >
          <summary>最近步骤</summary>
          {error && <p role="status">{error}</p>}
          {open && steps?.length ? (
            <StepList steps={steps} running={running} />
          ) : (
            !error && (turn.step || (steps ? '暂无步骤' : '正在读取步骤…'))
          )}
        </details>
      )}
      {!open && messages.length > 0 && (
        <StepList steps={messages} running={running} />
      )}
      {children(images, running || (!!candidate && !steps && !error))}
    </>
  );
}
