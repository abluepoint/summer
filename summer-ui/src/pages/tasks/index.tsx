import { useBusinessDictionary } from '@/pages/dictionary/business';
import BusinessCode, { matchesCode } from '@/components/BusinessCode';
import React, { useCallback, useEffect, useRef, useState } from 'react';
import { Alert, Button, Card, Drawer, Form, Radio, Tooltip, Input, InputNumber, Message, Modal, Select, Space, Table, Tag, Typography } from '@arco-design/web-react';
import useLocale from '@/utils/useLocale';
import { Prompt } from 'react-router-dom';
import { createTask, listExecutions, listTasks, listTrustedTaskTypes, newTaskTriggerKey, setTaskStatus, subscribeTaskProgress, Task, TaskApiError, TaskExecution, triggerTask, updateTask, TrustedTaskType } from './api';

import TaskActivity from './TaskActivity';
import TaskParameters, { parameterFields, parameterValues } from './TaskParameters';
import ScheduleField, { defaultCron, scheduleLabel } from './ScheduleField';
import { useTaskOperations } from './useTaskOperations';

const FormItem = Form.Item;
const date = (value?: string) => value ? new Date(value).toLocaleString() : '—';
const colors = { SUCCESS: 'green', FAILED: 'red', RUNNING: 'blue' };

export default function TasksPage() {
  const t = useLocale();
  const { can, pending } = useTaskOperations();
  const canTypes = !!can('types');
  const canEvents = !!can('events');
  const canHistory = !!can('history');
  const [open, setOpen] = useState(false);
  const [chosen, setChosen] = useState('');
  const [status, setStatus] = useState('');
  const [tab, setTab] = useState('overview');
  const overview = !canHistory || tab === 'overview';
  const executionsByStatus = useBusinessDictionary('execution-status', { RUNNING: 'RUNNING', SUCCESS: 'SUCCESS', FAILED: 'FAILED' });
  const [tasks, setTasks] = useState<Task[]>([]);
  const [availableTypes, setTypes] = useState<TrustedTaskType[]>();
  const types = availableTypes ?? [];
  const [executions, setExecutions] = useState<TaskExecution[]>([]);
  const [selected, setSelected] = useState<Task | null>(null);
  const [error, setError] = useState<TaskApiError | null>(null);
  const [editing, setEditing] = useState<Task | null>(null);
  const [saving, setSaving] = useState(false);
  const savingRef = useRef(false);
  const [busyTask, setBusyTask] = useState<string | null>(null);
  const busyTaskRef = useRef<string | null>(null);
  const creation = useRef<{ payload: string; key: string }>();
  const [taskFilter, setTaskFilter] = useState('');
  const [runFilter, setRunFilter] = useState('');
  const triggerKeys = useRef(new Map<string, string>());
  const dirtyRef = useRef(false);
  const [form] = Form.useForm();
  const generation = useRef(0);
  const load = useCallback(async () => {
    if (pending) return;
    const current = ++generation.current;
    try {
      const [page, trusted] = await Promise.all([listTasks(),
        canTypes ? listTrustedTaskTypes() : undefined]);
      if (current !== generation.current) return;
      setTasks(page.items);
      setTypes(trusted);
      if (!dirtyRef.current) setError(null);
    } catch (failure) {
      if (current !== generation.current) return;
      if ((failure as TaskApiError)?.status === 403) {
        setTasks([]);
        setTypes(undefined);
        setSelected(null);
        setOpen(false);
        dirtyRef.current = false;
      }
      setError(failure as TaskApiError);
    }
  }, [pending, canTypes]);
  useEffect(() => {
    load();
    window.addEventListener('focus', load);
    return () => {
      generation.current++;
      window.removeEventListener('focus', load);
    };
  }, [load]);
  const type = types.find(item => item.taskType === chosen);
  useEffect(() => {
    const warn = (event: BeforeUnloadEvent) => {
      if (dirtyRef.current) { event.preventDefault(); event.returnValue = ''; }
    };
    window.addEventListener('beforeunload', warn);
    return () => window.removeEventListener('beforeunload', warn);
  }, []);
  const changeEditor = (task?: Task | null) => {
    if (savingRef.current || busyTaskRef.current) return;
    const change = () => {
      creation.current = undefined;
      form.resetFields();
      const initial = task?.taskType || (task === undefined && types.length === 1 ? types[0].taskType : '');
      const definition = types.find(item => item.taskType === initial);
      setChosen(initial);
      setEditing(task || null);
      setOpen(task !== null);
      form.setFieldsValue({
        name: task?.name, taskType: initial || undefined, cronExpression: task?.cronExpression || defaultCron,
        maxRetries: task?.maxRetries ?? 0, timeoutMs: task?.timeoutMs ?? 30000,
        parameters: task && !definition?.pluginId ? JSON.stringify(task.parameters, null, 2) : '',
        ...parameterFields(definition, task?.parameters),
      });
      dirtyRef.current = false;
      setError(null);
    };
    if (dirtyRef.current) Modal.confirm({ title: t['tasks.discard'], content: t['tasks.discardContent'], onOk: change });
    else change();
  };
  const submit = async () => {
    if (savingRef.current || busyTaskRef.current) return;
    savingRef.current = true;
    setSaving(true);
    try {
      const values = await form.validate();
      if (!type || type.taskType !== values.taskType) { Message.error(t['tasks.stale']); return; }
      let parameters: Record<string, unknown> = parameterValues(type, values);
      if (!type.pluginId && values.parameters) {
        try {
          const parsed = JSON.parse(values.parameters);
          if (!parsed || Array.isArray(parsed) || typeof parsed !== 'object') throw new Error('object');
          parameters = parsed;
        } catch { Message.error(t['tasks.parametersInvalid']); return; }
      }
      const payload = { name: values.name, taskType: values.taskType, cronExpression: values.cronExpression,
        parameters, maxRetries: values.maxRetries ?? 0, timeoutMs: values.timeoutMs ?? 30000 };
      const snapshot = JSON.stringify(payload);
      if (creation.current?.payload !== snapshot) creation.current = { payload: snapshot, key: newTaskTriggerKey() };
      const task = editing ? await updateTask(editing, {
        name: payload.name, cronExpression: payload.cronExpression, parameters,
        maxRetries: payload.maxRetries, timeoutMs: payload.timeoutMs,
      }) : await createTask(payload, creation.current.key);
      creation.current = undefined;
      setTaskFilter('');
      setTab('overview');
      setStatus('');
      setOpen(false);
      generation.current++;
      setTasks(items => editing ? items.map(item => item.taskId === task.taskId ? { ...task, recentRuns: item.recentRuns } : item)
        : [task, ...items.filter(item => item.taskId !== task.taskId)]);
      form.resetFields();
      dirtyRef.current = false;
      setEditing(null);
      setError(null);
      Message.success(t[editing ? 'tasks.saved' : 'tasks.created']);
    } catch (failure) {
      // Arco validation failures already appear next to their fields. Server conflicts preserve the draft.
      if (failure && typeof failure === 'object' && 'code' in failure) setError(failure as TaskApiError);
    } finally { savingRef.current = false; setSaving(false); }
  };
  const mutate = async (task: Task, action: () => Promise<void>) => {
    if (busyTaskRef.current || savingRef.current) return;
    busyTaskRef.current = task.taskId;
    setBusyTask(task.taskId);
    try { await action(); setError(null); } catch (failure) { setError(failure as TaskApiError); }
    finally { busyTaskRef.current = null; setBusyTask(null); }
  };
  const trigger = (task: Task) => mutate(task, async () => {
    setRunFilter('');
    const key = triggerKeys.current.get(task.taskId) || newTaskTriggerKey();
    triggerKeys.current.set(task.taskId, key);
    await triggerTask(task.taskId, key);
    triggerKeys.current.delete(task.taskId);
    if (canHistory) { setExecutions([]); setSelected({ ...task }); }
    Message.success(t['tasks.triggered']);
    if (!canHistory || !canEvents) window.setTimeout(load, 1000);
  });
  const toggle = (task: Task) => mutate(task, async () => {
    const updated = await setTaskStatus(task, task.status === 'ACTIVE' ? 'PAUSED' : 'ACTIVE');
    generation.current++;
    setTasks((items) => items.map((item) => item.taskId === updated.taskId ? { ...updated, recentRuns: item.recentRuns } : item));
  });
  const confirm = (task: Task, run: boolean) => Modal.confirm({
    title: t[run ? 'tasks.confirmRun' : 'tasks.confirmPause'] + ' · ' + task.name,
    content: t[run ? 'tasks.runHint' : 'tasks.pauseHint'],
    okText: t[run ? 'tasks.confirmRun' : 'tasks.confirmPause'],
    onOk: () => run ? trigger(task) : toggle(task),
  });
  const inspect = (task: Task, code = '') => { setRunFilter(code || ''); setExecutions([]); setSelected(task); };
  useEffect(() => {
    if (!selected || !canHistory) return;
    let active = true;
    let loading = false;
    let reload = false;
    const progress = new Map<string, Partial<TaskExecution>>();
    setExecutions([]);
    const refresh = async () => {
      if (loading) { reload = true; return; }
      loading = true;
      try {
        const page = await listExecutions(selected.taskId);
        if (active) setExecutions(page.items.map((item) => ({ ...item, ...progress.get(item.executionId) })));
      } catch (failure) { if (active) setError(failure as TaskApiError); }
      finally {
        loading = false;
        if (active && reload) { reload = false; refresh(); }
      }
    };
    refresh();
    if (!canEvents) {
      const timer = window.setInterval(refresh, 5000);
      return () => { active = false; window.clearInterval(timer); };
    }
    let refreshTimer: number;
    const close = subscribeTaskProgress(selected.taskId, (event) => {
      if (!active) return;
      if (event.executionId) {
        const patch: Partial<TaskExecution> = { ...progress.get(event.executionId) };
        if (event.status) patch.status = event.status as TaskExecution['status'];
        if (event.attempt != null) patch.attempt = event.attempt;
        if (event.progress != null) patch.progress = event.progress;
        if (event.failureCode) patch.failureCode = event.failureCode;
        progress.set(event.executionId, patch);
        setExecutions((items) => items.map((item) => item.executionId === event.executionId ? { ...item, ...patch } : item));
      }
      if (event.type === 'resync' || event.type === 'execution.started'
        || event.type === 'execution.succeeded' || event.type === 'execution.failed') {
        window.clearTimeout(refreshTimer);
        refreshTimer = window.setTimeout(() => { refresh(); load(); }, 200);
      }
    }, () => { if (active) setError({ status: 0, code: 'SUMMER_TASK_SSE_DISCONNECTED', message: t['tasks.streamDisconnected'], requestId: '' }); });
    return () => { active = false; window.clearTimeout(refreshTimer); close(); };
  }, [selected, t, canEvents, canHistory, load]);
  const selectedType = types.find(item => item.taskType === selected?.taskType);
  const argumentLabel = (key: string, value: unknown) => {
    const field = selectedType?.parameters.find(p => p.key === key);
    const text = typeof value === 'boolean' ? t[value ? 'tasks.yes' : 'tasks.no'] :
      field?.options?.find(option => option.value === value)?.label ?? String(value);
    return (field?.label || key) + ' · ' + text;
  };
  const warning = error && <Alert type="error"
    content={(error.message || t['tasks.error']) + (error.requestId ? ' (' + error.requestId + ')' : '')} style={{ marginBottom: 16 }} />;
  const filtered = tasks.filter(item => {
    const text = taskFilter.trim().toLowerCase();
    const hit = !text || [item.name, item.typeName, item.pluginName].some(name => name?.toLowerCase().includes(text))
      || matchesCode(item.businessCode, taskFilter);
    if (status === 'FAILED') return hit && item.recentRuns[0]?.status === 'FAILED';
    return hit && (!status || status === (item.available ? item.status : 'UNAVAILABLE'));
  });
  const statusOptions = [
    { value: 'ACTIVE', label: t['tasks.enabled'] }, { value: 'PAUSED', label: t['tasks.paused'] },
    { value: 'UNAVAILABLE', label: t['tasks.unavailable'] }, { value: 'FAILED', label: t['tasks.failed'] },
  ];
  const failed = tasks.filter(task => task.recentRuns[0]?.status === 'FAILED').length;
  return <Card title={t['tasks.title']} extra={<Space>
    <Button onClick={load}>{t['tasks.refresh']}</Button>
    {can('create') && canTypes && <Button type="primary" disabled={!types.length || !!busyTask}
      onClick={() => changeEditor()}>{t['tasks.create']}</Button>}
  </Space>}>
    <Prompt when={dirtyRef.current} message={t['tasks.discardContent']} />
    {!open && !selected && warning}
    {canTypes && availableTypes?.length === 0 && <Alert content={t['tasks.empty']} style={{ marginBottom: 16 }} />}
    <Drawer visible={open} title={t[editing ? 'tasks.edit' : 'tasks.create']} width="min(540px, 100vw)"
      mountOnEnter={false} onCancel={() => changeEditor(null)} onOk={submit} confirmLoading={saving}
      okText={t[editing ? 'tasks.save' : 'tasks.create']} okButtonProps={{ disabled: !type || !can(editing ? 'update' : 'create') }}>
      {open && warning}
      <Form form={form} layout="vertical" disabled={saving} onValuesChange={() => {
        dirtyRef.current = true;
      }}>
        <FormItem field="name" label={t['tasks.name']} rules={[{ required: true, match: /\S/ }]}>
          <Input maxLength={200} placeholder={t['tasks.name']} />
        </FormItem>
        <FormItem field="taskType" label={t['tasks.type']} rules={[{ required: true }]}>
          <Select disabled={!!editing || saving} placeholder={t['tasks.choose']} showSearch
            onChange={nextKey => {
              setChosen(nextKey);
              form.setFieldsValue({ parameters: '', ...parameterFields(types.find(item => item.taskType === nextKey)) });
            }}
            options={types.map(item => ({ label: [item.pluginName, item.name].filter(Boolean).join(' / '), value: item.taskType }))} />
        </FormItem>
        {chosen && !type && <Alert type="warning" content={t['tasks.stale']} />}
        {type && <>
          <Typography.Title heading={6}>{t['tasks.parameters']}</Typography.Title>
          {type.pluginId && <Typography.Paragraph type="secondary">{type.pluginName} · {type.version}</Typography.Paragraph>}
          {type.pluginId ? <TaskParameters key={chosen} type={type} /> :
            <FormItem field="parameters"><Input.TextArea placeholder="{}" /></FormItem>}
        </>}
        {open && <FormItem field="cronExpression" label={t['tasks.schedule']} rules={[{ required: true }]}>
          <ScheduleField />
        </FormItem>}
        <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 16 }}>
          <FormItem field="maxRetries" label={t['tasks.maxRetries']}><InputNumber precision={0} min={0} max={10} /></FormItem>
          <FormItem field="timeoutMs" label={t['tasks.timeoutMs']}><InputNumber precision={0} step={1000} min={1000} max={300000} /></FormItem>
        </div>
      </Form>
    </Drawer>
    <div style={{ display: 'flex', flexWrap: 'wrap', alignItems: 'center', gap: 10, marginBottom: 16 }}>
      {canHistory && <Radio.Group type="button" value={tab} onChange={next => { setTab(next); load(); }}>
        {['overview', 'records', 'matrix'].map(mode => <Radio key={mode} value={mode}>{t['tasks.' + mode]}</Radio>)}
      </Radio.Group>}
      {overview && <>
      <Input allowClear aria-label={t['tasks.find']} placeholder={t['tasks.find']} value={taskFilter}
        onChange={setTaskFilter} style={{ width: 224, maxWidth: '100%' }} />
      <Select style={{ width: 150 }} value={status || undefined} placeholder={t['tasks.allStates']}
        allowClear options={statusOptions} onChange={v => setStatus(v || '')} />
      {!!failed && <Button status="danger" type="text" onClick={() => setStatus('FAILED')}>{t['tasks.failed']} · {failed}</Button>}
      </>}
    </div>
    {!overview ? <TaskActivity tasks={tasks} matrix={tab === 'matrix'} inspect={inspect} /> :
    <Table<Task> rowKey="taskId" scroll={{ x: 1130 }} data={filtered} columns={[
      { title: t['tasks.name'], width: 190, render: (_, item) => <><div>{item.name}</div>
        <BusinessCode code={item.businessCode} legacyId={item.taskId} /></> },
      { title: t['tasks.type'], width: 152, render: (_, item) => <>{item.typeName || item.taskType.split(':').pop()}
        <div><Typography.Text type="secondary">{item.pluginName}</Typography.Text></div></> },
      { title: t['tasks.status'], width: 122, render: (_, item) => !item.available
        ? <Tag color="orange">{t[item.typeName ? 'tasks.disabled' : 'tasks.unavailable']}</Tag>
        : <Tag color={item.status === 'ACTIVE' ? 'green' : 'gray'}>{t[item.status === 'ACTIVE' ? 'tasks.enabled' : 'tasks.paused']}</Tag> },
      { title: t['tasks.schedule'], width: 208, render: (_, item) =>
        <><Tooltip content={item.cronExpression}><span>{scheduleLabel(item.cronExpression, t)}</span></Tooltip>
          <div style={{ fontSize: 12, color: 'var(--color-text-3)' }}>{t['tasks.next']} · {date(item.nextRunAt)}</div></> },
      { title: t['tasks.latest'], width: 162, render: (_, item) => {
        const run = item.recentRuns[0];
        return run ? <><Tag color={colors[run.status]}>{executionsByStatus.labels[run.status] || run.status}</Tag>
          <div style={{ fontSize: 12, color: 'var(--color-text-3)' }}>{date(run.startedAt)}</div></> : t['tasks.never'];
      } },
      { title: t['tasks.actions'], width: 288, render: (_, task) => <Space size={0}>
        {can('trigger') && <Button type="text" size="small" disabled={!!busyTask || task.status === 'PAUSED' || task.recentRuns[0]?.status === 'RUNNING' || !task.available}
          onClick={() => confirm(task, true)}>{t['tasks.trigger']}</Button>}
        {can('update') && canTypes && <Button type="text" size="small" disabled={saving || !task.available || !types.some(entry => entry.taskType === task.taskType)} onClick={() => changeEditor(task)}>{t['tasks.edit']}</Button>}
        {can(task.status === 'ACTIVE' ? 'pause' : 'resume') && <Button type="text" size="small" loading={busyTask === task.taskId}
          disabled={!!busyTask || (!task.available && task.status === 'PAUSED')} onClick={() => task.status === 'ACTIVE' ? confirm(task, false) : toggle(task)}>
          {task.status === 'ACTIVE' ? t['tasks.pause'] : t['tasks.resume']}</Button>}
        {canHistory && <Button type="text" size="small" onClick={() => inspect(task)}>{t['tasks.history']}</Button>}
      </Space> },
    ]} />}
    {selected && canHistory && <Drawer title={t['tasks.history'] + ' · ' + selected.name} width="min(1140px, 100vw)"
      visible onCancel={() => setSelected(null)} footer={null}>
      {warning}
      <div style={{ marginBottom: 12, overflowWrap: 'anywhere' }}>
        {selected.typeName || selected.taskType.split(':').pop()} · {selected.cronExpression}
        <div style={{ display: 'flex', flexWrap: 'wrap', gap: '4px 18px', marginTop: 8, color: 'var(--color-text-2)' }}>
          {Object.entries(selected.parameters).map(([key, value]) => <span key={key}>{argumentLabel(key, value)}</span>)}
        </div>
      </div>
      <Input allowClear aria-label={t['tasks.findRun']} placeholder={t['tasks.findRun']} value={runFilter}
        onChange={setRunFilter} style={{ width: 280, maxWidth: '100%', marginBottom: 12 }} />
      <Table<TaskExecution> rowKey="executionId" scroll={{ x: 1060 }}
        data={executions.filter((item) => !runFilter.trim() || matchesCode(item.businessCode, runFilter))}
        pagination={{ pageSize: 5 }} columns={[
          { title: t['tasks.executionNumber'], width: 195, render: (_, item) => <BusinessCode code={item.businessCode} legacyId={item.executionId} /> },
          { title: t['tasks.executionStatus'], dataIndex: 'status', render: value => executionsByStatus.labels[value] || value },
          { title: t['tasks.triggerMode'], render: (_, item) =>
            t[item.idempotencyKey?.startsWith(item.taskId + ':') ? 'tasks.scheduled' : 'tasks.manual'] },
          { title: t['tasks.progress'], render: (_, item) => item.status === 'SUCCESS' ? '100%' : item.progress == null ? '—' : item.progress + '%' },
          { title: t['tasks.attempts'], dataIndex: 'attempt', render: (_, item) => <Tooltip content={item.attempts.map(a =>
            <div key={a.attempt}>#{a.attempt} · {executionsByStatus.labels[a.status] || a.status} · {date(a.startedAt)} {a.failureCode}</div>)}>
            <span>{item.attempt}</span></Tooltip> },
          { title: t['tasks.startedAt'], width: 174, dataIndex: 'startedAt', render: date },
          { title: t['tasks.finishedAt'], width: 174, dataIndex: 'finishedAt', render: date },
          { title: t['tasks.failure'], dataIndex: 'failureCode' },
          { title: t['tasks.recovered'], render: (_, item) => item.recovered ? t['tasks.recoveredYes'] : '' },
        ]} /></Drawer>}
  </Card>;
}
