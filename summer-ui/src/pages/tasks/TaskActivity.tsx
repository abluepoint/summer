import React, { useEffect, useState } from 'react';
import { Alert, Button, Select, Space, Table, Tag, Tooltip, Typography } from '@arco-design/web-react';
import BusinessCode from '@/components/BusinessCode';
import useLocale from '@/utils/useLocale';
import { useBusinessDictionary } from '@/pages/dictionary/business';
import { listExecutions, Task, TaskApiError, TaskExecution } from './api';

type Row = { task: Task; run: TaskExecution };
const colors = { SUCCESS: 'green', FAILED: 'red', RUNNING: 'blue' };
const dayKey = (value: string | Date) => new Date(value).toDateString();
const millis = (value: string) => new Date(value).getTime();

export default function TaskActivity({ tasks, matrix, inspect }: {
  tasks: Task[]; matrix: boolean; inspect: (task: Task, code?: string) => void;
}) {
  const t = useLocale();
  const states = useBusinessDictionary('execution-status', { RUNNING: 'RUNNING', SUCCESS: 'SUCCESS', FAILED: 'FAILED' });
  const [taskId, setTaskId] = useState('');
  const [result, setResult] = useState('');
  const [rows, setRows] = useState<Row[]>([]);
  const [loading, setLoading] = useState(false);
  const [failure, setFailure] = useState<TaskApiError>();
  useEffect(() => {
    let active = true;
    // Request history only on this tab.
    const pending = tasks.filter(item => item.recentRuns.length && (!taskId || item.taskId === taskId));
    const collected: Row[] = [];
    const read = async () => {
      while (active && pending.length) {
        const task = pending.shift();
        const page = await listExecutions(task.taskId);
        if (active) for (const run of page.items) collected.push({ task, run });
      }
    };
    setLoading(true);
    setRows([]);
    setFailure(undefined);
    Promise.all(Array.from({ length: Math.min(3, pending.length) }, read)).then(() => {
      if (active) setRows(collected.sort((a, b) => millis(b.run.startedAt) - millis(a.run.startedAt)));
    }).catch(error => {
      pending.length = 0;
      if (active) setFailure(error);
    }).finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [tasks, taskId]);

  const days = Array.from({ length: 7 }, (_, i) => {
    const day = new Date();
    day.setDate(day.getDate() + i - 6);
    return day;
  });
  const cells = new Map<string, TaskExecution>();
  if (matrix) for (const { run } of rows) {
    const key = run.taskId + '/' + dayKey(run.startedAt);
    if (!cells.has(key)) cells.set(key, run);
  }
  const label = (status: string) => states.labels[status] || status;
  return <>
    <Space wrap style={{ marginBottom: 12 }}>
      <Select allowClear showSearch placeholder={t['tasks.allTasks']} style={{ width: 230 }}
        value={taskId || undefined} onChange={id => setTaskId(id || '')}
        options={tasks.map(task => ({ value: task.taskId, label: task.name }))} />
      {matrix ? <Typography.Text type="secondary">{t['tasks.dayLegend']} · {Intl.DateTimeFormat().resolvedOptions().timeZone}</Typography.Text> :
        <Select allowClear style={{ width: 160 }} placeholder={t['tasks.allResults']} value={result || undefined}
          onChange={v => setResult(v || '')} options={Object.keys(colors).map(value => ({ value, label: label(value) }))} />}
    </Space>
    {failure && <Alert type="error" content={failure.message || t['tasks.error']} />}
    {matrix ? <Table<Task> rowKey="taskId" loading={loading} scroll={{ x: 820 }}
      data={tasks.filter(task => !taskId || task.taskId === taskId)} columns={[
        { title: t['tasks.name'], width: 180, render: (_, task) =>
          <Button type="text" size="small" onClick={() => inspect(task)}>{task.name}</Button> },
        ...days.map(day => ({
          title: (day.getMonth() + 1) + '/' + day.getDate(), key: dayKey(day),
          render: (_, task: Task) => {
            const run = cells.get(task.taskId + '/' + dayKey(day));
            if (!run) return <span style={{ color: 'var(--color-text-3)' }}>—</span>;
            const text = [new Date(run.startedAt).toLocaleString(), label(run.status), run.failureCode].filter(Boolean).join(' · ');
            return <Tooltip content={text}>
              <Button size="small" type="text" aria-label={task.name + ' ' + text} onClick={() => inspect(task, run.businessCode)}>
                <Tag color={colors[run.status]}>{label(run.status)}</Tag>
              </Button>
            </Tooltip>;
          },
        })),
      ]} /> :
      <Table<Row> rowKey={({ run }) => run.executionId} scroll={{ x: 1050 }} loading={loading}
        data={rows.filter(({ run }) => !result || result === run.status)} columns={[
          { title: t['tasks.name'], render: (_, { task, run }) =>
            <Button type="text" size="small" onClick={() => inspect(task, run.businessCode)}>{task.name}</Button> },
          { title: t['tasks.executionNumber'], width: 185, render: (_, { run }) =>
            <BusinessCode code={run.businessCode} legacyId={run.executionId} /> },
          { title: t['tasks.executionStatus'], width: 115, render: (_, { run }) => <Tag color={colors[run.status]}>{label(run.status)}</Tag> },
          { title: t['tasks.startedAt'], width: 180, render: (_, { run }) => new Date(run.startedAt).toLocaleString() },
          { title: t['tasks.duration'], width: 110, render: (_, { run }) =>
            run.finishedAt ? Math.max(0, millis(run.finishedAt) - millis(run.startedAt)) + ' ms' : '—' },
          { title: t['tasks.attempts'], width: 100, render: (_, { run }) => run.attempt },
          { title: t['tasks.failure'], render: (_, { run }) => run.failureCode || '—' },
        ]} />}
  </>;
}
