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

function StepList({ steps, running }: { steps: Step[]; running: boolean }) {
  const groups: { step: Step; count: number }[][] = [];
  for (const step of steps) {
    let group = groups[groups.length - 1];
    if (
      !group ||
      step.kind === 'commentary' ||
      group[0].step.kind === 'commentary'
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
  const [loaded, setLoaded] = useState<Step[]>();
  const [error, setError] = useState('');
  const running = ['RUNNING', 'DESKTOP_RUNNING'].includes(turn.status);
  const details = useRef<HTMLDetailsElement>(null);
  const [visible, setVisible] = useState(false);
  // Codex summaries omit tool results. Only expand candidate replies in the viewport.
  const candidate =
    turn.stepsDeferred &&
    !running &&
    (!turn.text ||
      /\.(?:png|jpe?g|webp|gif)\b|生成(?:了)?图片|图片已生成/i.test(turn.text));
  useEffect(() => {
    if (!candidate || !details.current) return;
    const observer = new IntersectionObserver(([entry]) =>
      setVisible(entry.isIntersecting)
    );
    // The image can be on screen while the steps summary is above the viewport.
    observer.observe(details.current.closest('article') || details.current);
    return () => observer.disconnect();
  }, [candidate]);
  const requested = open || (candidate && visible && !loaded && !error);
  useEffect(() => {
    if (!requested || !turn.stepsDeferred) return;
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
        setLoaded(result);
        setError('');
        if (running) timer = setTimeout(load, 2000);
      } catch (e) {
        if (!controller.signal.aborted)
          setError(e.message || '读取失败，请收起后重试');
      }
    }
    setError('');
    void load();
    return () => {
      clearTimeout(timer);
      controller.abort();
    };
  }, [requested, turn.id, turn.stepsDeferred, running, sessionUrl]);
  const steps = turn.stepsDeferred ? loaded : turn.steps;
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
          {steps?.length ? (
            <StepList steps={steps} running={running} />
          ) : (
            !error && (turn.step || (steps ? '暂无步骤' : '正在读取步骤…'))
          )}
        </details>
      )}
      {children(images, running || (!!candidate && !steps && !error))}
    </>
  );
}
