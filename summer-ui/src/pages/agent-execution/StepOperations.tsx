import React, { useCallback, useEffect, useState } from 'react';
import {
  IconCheck,
  IconClose,
  IconEdit,
  IconFile,
  IconFolder,
  IconRight,
  IconSearch,
  IconTool,
} from '@arco-design/web-react/icon';
import { api } from './api';
import type { Step } from './RecentSteps';

function TerminalIcon() {
  return (
    <svg
      width="16"
      height="16"
      viewBox="0 0 16 16"
      fill="none"
      stroke="currentColor"
      strokeWidth="1.2"
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
    >
      <rect x="2.25" y="2.25" width="11.5" height="11.5" rx="2" />
      <path d="m5 6 2 2-2 2M9 10h2" />
    </svg>
  );
}

const icons = {
  command: TerminalIcon,
  edit: IconEdit,
  read: IconFile,
  list: IconFolder,
  search: IconSearch,
  webSearch: IconSearch,
};
const shellKinds = new Set(['command', 'read', 'list', 'search']);
const states = {
  SUCCEEDED: '成功',
  FAILED: '失败',
  DENIED: '已拒绝',
  RUNNING: '进行中',
};

function status(step: Step, running: boolean) {
  return step.state === 'RUNNING' && !running ? '未完成' : states[step.state];
}

function summary(steps: Step[], running: boolean) {
  const groups = new Map<string, Step[]>();
  for (const step of steps) {
    const key = step.kind + '/' + step.label;
    if (!groups.has(key)) groups.set(key, []);
    groups.get(key).push(step);
  }
  const types = Array.from(groups.values()).sort(
    ([a], [b]) => Number(a.kind === 'command') - Number(b.kind === 'command')
  );
  const text = types.map((group) => {
    const first = group[0];
    const active = running && group.some((step) => step.state === 'RUNNING');
    const prefix = active ? '正在' : '已';
    const n = group.length;
    if (n === 1 && first.state !== 'SUCCEEDED' && !active)
      return first.label + ' · ' + status(first, running);
    if (first.kind === 'command')
      return prefix + (n === 1 ? '运行命令' : '运行 ' + n + ' 条命令');
    if (first.kind === 'edit' && group.every((step) => step.fileCount)) {
      const files = group.reduce((sum, step) => sum + step.fileCount, 0);
      return (
        prefix + '编辑' + (files === 1 ? '一个' : ' ' + files + ' 个') + '文件'
      );
    }
    if (
      first.kind === 'runtime' ||
      (first.kind === 'tool' && first.label !== '调用工具')
    )
      return (
        first.label +
        (n > 1 ? ' ' + n + ' 次' : '') +
        (active ? ' · 进行中' : '')
      );
    return prefix + first.label + (n > 1 ? ' ' + n + ' 次' : '');
  });
  return { kind: types[0][0].kind, text: text.join('，') };
}

type Command = { command: string; output?: string; exitCode?: number };
type Commands = Record<string, Command>;
type Props = { stepsUrl: string; running: boolean };

function useCommands(url: string, revision: string | number) {
  const [commands, setCommands] = useState<Commands>();
  const [error, setError] = useState('');
  useEffect(() => {
    if (!url) return;
    const controller = new AbortController();
    setError('');
    api<{ commands: Commands }>(url, 'get', undefined, controller.signal)
      .then((data) => {
        if (!controller.signal.aborted) setCommands(data.commands || {});
      })
      .catch((e) => {
        if (!controller.signal.aborted)
          setError(e.message || '命令读取失败，请收起后重试');
      });
    return () => controller.abort();
  }, [url, revision]);
  return { commands, error };
}

// One preview response covers the whole turn. Drop it with the expanded step list.
export function useCommandPreviews(stepsUrl: string) {
  const [revision, setRevision] = useState(0);
  const load = useCallback(() => setRevision((n) => n + 1), []);
  const previews = useCommands(
    revision ? stepsUrl + '&commandPreviews=true' : '',
    revision
  );
  return { ...previews, load };
}

function Shell({ step, stepsUrl, running }: Props & { step: Step }) {
  const { commands, error } = useCommands(
    stepsUrl + '&commandStepId=' + encodeURIComponent(step.stepId),
    step.state
  );
  const command = commands?.[step.stepId];
  const result = status(step, running);
  return (
    <div className="step-shell">
      <div>Shell</div>
      {command && !error ? (
        <pre tabIndex={0} aria-label="命令与输出">
          <span>$ </span>
          {command.command}
          {command.output && '\n' + command.output}
        </pre>
      ) : (
        <div role="status">
          {error || (commands ? '没有可用的命令记录' : '正在读取命令…')}
        </div>
      )}
      <div className="step-result">
        {step.state === 'SUCCEEDED' && <IconCheck aria-hidden="true" />}
        {step.state === 'FAILED' && <IconClose aria-hidden="true" />}
        {result}
        {command?.exitCode != null &&
          command.exitCode !== 0 &&
          ' · 退出码 ' + command.exitCode}
      </div>
    </div>
  );
}

function Operation({
  step,
  preview,
  ...props
}: Props & { step: Step; preview?: string }) {
  const [open, setOpen] = useState(false);
  const Icon = icons[step.kind] || IconTool;
  const result = status(step, props.running);
  const label =
    step.state === 'SUCCEEDED'
      ? '已运行'
      : step.state === 'FAILED'
      ? '命令执行失败'
      : result;
  const contents = (
    <>
      <Icon aria-hidden="true" />
      <span>
        {preview ? label + ' ' + preview : step.label + ' · ' + result}
      </span>
    </>
  );
  if (!shellKinds.has(step.kind))
    return <div className="step-operation">{contents}</div>;
  return (
    <>
      <button
        className="step-operation"
        type="button"
        aria-expanded={open}
        onClick={() => setOpen(!open)}
      >
        {contents}
        <IconRight className="step-chevron" aria-hidden="true" />
      </button>
      {open && <Shell step={step} {...props} />}
    </>
  );
}

export default function StepOperations({
  steps,
  previews,
  ...props
}: Props & { steps: Step[]; previews: ReturnType<typeof useCommandPreviews> }) {
  const [open, setOpen] = useState(false);
  const { kind, text } = summary(steps, props.running);
  const Icon = icons[kind] || IconTool;
  const single = steps.length === 1;
  const shellSteps = steps.filter((step) => shellKinds.has(step.kind));
  const { commands, error, load } = previews;
  const missing =
    open &&
    !single &&
    shellSteps.find((step) => !commands?.[step.stepId])?.stepId;
  useEffect(() => {
    if (missing) load();
  }, [missing, load]);
  const contents = (
    <>
      <Icon aria-hidden="true" />
      <span>{text}</span>
    </>
  );
  if (single && !shellSteps.length)
    return <div className="step-operation">{contents}</div>;
  return (
    <>
      <button
        className="step-operation step-summary"
        type="button"
        aria-expanded={open}
        onClick={() => setOpen(!open)}
      >
        {contents}
        <IconRight className="step-chevron" aria-hidden="true" />
      </button>
      {open &&
        (single ? (
          <Shell step={steps[0]} {...props} />
        ) : (
          <ol className="step-operations" aria-label="工具操作">
            {missing && error && <li role="status">{error}</li>}
            {steps.map((step) => (
              <li key={step.stepId}>
                <Operation
                  step={step}
                  preview={commands?.[step.stepId]?.command}
                  {...props}
                />
              </li>
            ))}
          </ol>
        ))}
    </>
  );
}
