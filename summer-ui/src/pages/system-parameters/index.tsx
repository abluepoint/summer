import { useBusinessDictionary } from '@/pages/dictionary/business';
import React, { useCallback, useEffect, useRef, useState } from 'react';
import { Alert, Button, Card, Drawer, Form, Input, Message, Modal, Select, Space, Table, Tag } from '@arco-design/web-react';
import { useHistory } from 'react-router-dom';
import { isAuthRedirecting } from '@/auth/oidc';
import useLocale from '@/utils/useLocale';
import {
  createParameter,
  deactivateParameterVersion,
  getParameter,
  listParameterEvents,
  listParameterVersions,
  listParameters,
  publishParameterVersion,
  retryParameterEvent,
  rollbackParameterVersion,
  saveParameterDraft,
  setParameterStatus,
  updateParameter,
  Parameter,
  ParameterApiError,
  ParameterEvent,
  ParameterListQuery,
  ParameterPage,
  ParameterVersion,
  ParameterVersionPage,
} from './api';

const Item = Form.Item;
const empty = { key: '', type: 'STRING' as Parameter['type'], value: '', pattern: '', description: '' };
function parameterForm(parameter: Parameter) {
  return {
    ...empty,
    ...parameter,
    value: typeof parameter.value === 'object' ? JSON.stringify(parameter.value) : String(parameter.value ?? ''),
  };
}
const defaultQuery: ParameterListQuery = { page: 0, size: 20, sort: 'key', direction: 'asc', projection: 'detail' };
type ParameterFilters = Pick<ParameterListQuery, 'keyword' | 'type' | 'status'>;

export default function SystemParametersPage() {
  const t = useLocale();
  const router = useHistory();
  const editorBaseline = useRef('');
  const [review, setReview] = useState<Parameter | null>(null);
  const editorFields = useRef<HTMLDivElement>(null);
  const alive = useRef(true);
  const writing = useRef(false);
  const editTrigger = useRef<HTMLButtonElement | null>(null);
  const historyTrigger = useRef<HTMLButtonElement | null>(null);
  useEffect(() => () => { alive.current = false; }, []);
  const listRequest = useRef(0);
  const eventRequest = useRef(0);
  const historyRequest = useRef(0);
  const [page, setPage] = useState<ParameterPage | null>(null); const [events, setEvents] = useState<ParameterEvent[]>([]); const [loading, setLoading] = useState(false); const [error, setError] = useState<ParameterApiError | null>(null);
  const [editor, setEditor] = useState<Parameter | null | false>(false); const [form, setForm] = useState(empty); const [saving, setSaving] = useState(false);
  const [history, setHistory] = useState<ParameterVersionPage | null>(null); const [historyKey, setHistoryKey] = useState<string | null>(null);
  const [historyError, setHistoryError] = useState<ParameterApiError | null>(null);
  const [filters, setFilters] = useState<ParameterFilters>({});
  const [query, setQuery] = useState(defaultQuery);
  const { labels: statusLabels, options: statusOptions } = useBusinessDictionary('parameter', { ACTIVE: t['systemParameters.active'], INACTIVE: t['systemParameters.inactive'] });
  const editorState = JSON.stringify(form);
  const dirty = editor !== false && editorState !== editorBaseline.current;
  useEffect(() => {
    if (!dirty && !saving) return undefined;
    const unblock = router.block(() => isAuthRedirecting() ? undefined : saving ? false : '配置有未保存修改，确认离开？');
    const beforeUnload = (event: BeforeUnloadEvent) => { if (!isAuthRedirecting()) { event.preventDefault(); event.returnValue = ''; } };
    window.addEventListener('beforeunload', beforeUnload);
    return () => { unblock(); window.removeEventListener('beforeunload', beforeUnload); };
  }, [dirty, saving, router]);
  const load = useCallback(() => { const request = ++listRequest.current; setLoading(true); setError(null); return listParameters(query).then((result) => { if (request === listRequest.current) setPage(result); }).catch((e) => { if (request !== listRequest.current) return; setPage(null); setError(e); }).finally(() => { if (request === listRequest.current) setLoading(false); }); }, [query]);
  const loadEvents = useCallback(() => { const request = ++eventRequest.current; setEvents([]); return listParameterEvents().then((result) => { if (request === eventRequest.current) setEvents(result.items); }).catch((e) => { if (request === eventRequest.current) { setEvents([]); setError(e); } }); }, []);
  function loadHistory(key: string) {
    const request = ++historyRequest.current;
    setHistory(null);
    setHistoryError(null);
    setHistoryKey(key);
    return listParameterVersions(key).then((result) => {
      if (request === historyRequest.current) setHistory(result);
    }).catch((failure) => {
      if (request === historyRequest.current) setHistoryError(failure);
    });
  }
  function closeHistory() {
    if (saving) return;
    historyRequest.current++;
    setHistoryKey(null);
  }
  useEffect(() => { load(); return () => { listRequest.current++; }; }, [load]);
  useEffect(() => { loadEvents(); return () => { eventRequest.current++; historyRequest.current++; }; }, [loadEvents]);
  useEffect(() => {
    if (saving || editor === false || error?.recoveryAction !== 'CORRECT_INPUT') return;
    const first = error.violations?.find(({ field }) =>
      ['key', 'type', 'value', 'description'].includes(field) && !(editor && ['key', 'type'].includes(field)));
    if (!first) return;
    editorFields.current?.querySelector<HTMLElement>(
      `[aria-labelledby="system-parameter-${first.field}-label"]`
    )?.focus();
  }, [editor, error, saving]);

  function open(parameter?: Parameter) {
    const next = parameter ? parameterForm(parameter) : empty;
    editorBaseline.current = JSON.stringify(next);
    setReview(null);
    setError(null);
    setEditor(parameter || null);
    setForm(next);
  }

  async function refreshEditor() {
    if (!editor || writing.current) return;
    writing.current = true;
    setSaving(true);
    try {
      const latest = await getParameter(editor.key);
      if (!alive.current) return;
      if (latest.id !== editor.id || latest.type !== editor.type || latest.version == null) {
        setError(new ParameterApiError(409, undefined, t['failure.replaced'], ''));
        return;
      }
      const previous = parameterForm(editor);
      const next = parameterForm(latest);
      editorBaseline.current = JSON.stringify(next);
      setForm((draft) => ({
        ...next,
        value: draft.value === previous.value ? next.value : draft.value,
        description: draft.description === previous.description ? next.description : draft.description,
      }));
      setEditor(latest);
      setReview(latest);
      setError(null);
    } catch (failure) {
      if (alive.current) setError(failure);
    } finally {
      writing.current = false;
      if (alive.current) setSaving(false);
    }
  }

  function closeEditor() {
    if (saving) return;
    if (!dirty) {
      setEditor(false);
      return;
    }
    const previousFocus = document.activeElement;
    Modal.confirm({
      title: '放弃未保存的配置？',
      okText: '放弃修改',
      cancelText: '继续编辑',
      focusLock: true,
      autoFocus: true,
      maskClosable: false,
      onOk: () => setEditor(false),
      afterClose: () => {
        if (previousFocus instanceof HTMLElement && previousFocus.isConnected) previousFocus.focus();
      },
    });
  }
  function valueForType() {
    if (form.value === '' && form.type !== 'STRING') return undefined;
    if (form.type === 'BOOLEAN') {
      if (form.value !== 'true' && form.value !== 'false') throw new Error('布尔值必须是 true 或 false');
      return form.value === 'true';
    }
    if (form.type === 'INTEGER' || form.type === 'DECIMAL') {
      const value = Number(form.value);
      if (!String(form.value).trim() || !Number.isFinite(value) || (form.type === 'INTEGER' && !Number.isSafeInteger(value))) throw new Error(form.type === 'INTEGER' ? '请输入有效的安全整数' : '请输入有效数字');
      return value;
    }
    return form.value;
  }
  function localError(failure: Error) { setError(new ParameterApiError(0, undefined, failure.message, '')); }
  function mutableFields() { return { value: valueForType(), pattern: form.pattern || undefined, description: form.description }; }
  function write<T>(
    call: () => Promise<T>,
    success: (result: T) => void | Promise<unknown>,
    reportError = setError
  ) {
    if (writing.current) return;
    writing.current = true; setSaving(true); reportError(null);
    call().then(async (result) => { if (alive.current) await success(result); }).catch((failure) => { if (alive.current) reportError(failure); }).finally(() => { writing.current = false; if (alive.current) setSaving(false); });
  }
  function changeStatus(parameter: Parameter) {
    write(() => parameter.status === 'ACTIVE' ? deactivateParameterVersion(parameter.key, { expectedVersion: parameter.version, idempotencyKey: `ui-disable-${parameter.key}-${Date.now()}` }) : setParameterStatus(parameter.key, 'ACTIVE'), () => Promise.all([
      load(), loadEvents(),
    ]));
  }
  function save() { try { const payload = mutableFields(); write(() => editor ? updateParameter(editor.key, { ...payload, version: editor.version }) : createParameter({ ...payload, key: form.key, type: form.type }), () => { setEditor(false); load(); loadEvents(); }); } catch (failure) { localError(failure); } }
  function saveDraft() { if (!editor) return; const key = editor.key; try { const payload = mutableFields(); write(() => saveParameterDraft(key, { ...payload, baseVersion: editor.version, idempotencyKey: `ui-draft-${Date.now()}` }), () => { editorBaseline.current = editorState; Message.success(t['systemParameters.draftSaved']); loadEvents(); }); } catch (failure) { localError(failure); } }
  function publish(version: ParameterVersion) { if (!historyKey || !history) return; write(() => publishParameterVersion(historyKey, { revision: version.revision, expectedVersion: history.currentVersion, idempotencyKey: `ui-publish-${version.revision}-${Date.now()}` }), () => Promise.all([load(), loadHistory(historyKey), loadEvents()]), setHistoryError); }
  function rollback(version: ParameterVersion) { if (!historyKey || !history) return; write(() => rollbackParameterVersion(historyKey, { revision: version.revision, expectedVersion: history.currentVersion, idempotencyKey: `ui-rollback-${version.revision}-${Date.now()}` }), () => Promise.all([load(), loadHistory(historyKey), loadEvents()]), setHistoryError); }
  function search(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setQuery((current) => ({ ...current, ...filters, keyword: filters.keyword?.trim() || undefined, page: 0 }));
  }
  function resetFilters() {
    setFilters({});
    setQuery((current) => ({ ...defaultQuery, size: current.size }));
  }
  const errorMessage = (failure: ParameterApiError) =>
    `${failure.status === 403 ? '无权执行此配置操作' : failure.message || t['systemParameters.error']}${failure.requestId ? ` (${failure.requestId})` : ''}`;
  const fieldFeedback = (...names: string[]) => {
    const messages = error?.violations?.filter((violation) => names.includes(violation.field)).map((violation) => violation.message);
    return messages?.length ? { validateStatus: 'error' as const, help: messages.join('；') } : {};
  };
  const otherViolations = error?.violations?.filter((violation) => !['key', 'type', 'value', 'description'].includes(violation.field));
  const editorForm = <div ref={editorFields}>
    {review && !error && <Alert type="info" style={{ marginBottom: 16, overflowWrap: 'anywhere' }} content={<>
      {t['failure.review']}
      <div>{t['systemParameters.version']} {review.version}</div>
      <div>{t['systemParameters.value']} {parameterForm(review).value}</div>
      <div>{t['systemParameters.description']} {review.description || '—'}</div>
    </>} />}
    {error && <Alert type="error"
      action={editor && (error.recoveryAction === 'REFRESH' || error.recoveryAction === 'RETRY_LATER') &&
        <Button size="small" loading={saving} onClick={refreshEditor}>{t['failure.refresh']}</Button>}
      content={<>{errorMessage(error)}{otherViolations?.map((violation, index) => <div key={index}>{violation.field}: {violation.message}</div>)}</>} style={{ marginBottom: 16 }} />}
    <Form layout="vertical"><Item label={<span id="system-parameter-key-label">{t['systemParameters.key']}</span>} {...fieldFeedback('key')}><Input aria-labelledby="system-parameter-key-label" value={form.key} disabled={saving || Boolean(editor)} onChange={(v) => setForm({ ...form, key: v })} /></Item>
      <Item label={<span id="system-parameter-type-label">{t['systemParameters.type']}</span>} {...fieldFeedback('type')}><Select aria-labelledby="system-parameter-type-label" value={form.type} disabled={saving || Boolean(editor)} onChange={(v) => setForm({ ...form, type: v as Parameter['type'] })}><Select.Option value="STRING">STRING</Select.Option><Select.Option value="INTEGER">INTEGER</Select.Option><Select.Option value="DECIMAL">DECIMAL</Select.Option><Select.Option value="BOOLEAN">BOOLEAN</Select.Option></Select></Item>
      <Item label={<span id="system-parameter-value-label">{t['systemParameters.value']}</span>} {...fieldFeedback('value')}><Input aria-labelledby="system-parameter-value-label" value={String(form.value)} disabled={saving} onChange={(v) => setForm({ ...form, value: v })} /></Item>
      <Item label={<span id="system-parameter-description-label">{t['systemParameters.description']}</span>} {...fieldFeedback('description')}><Input.TextArea aria-labelledby="system-parameter-description-label" disabled={saving} value={form.description} onChange={(v) => setForm({ ...form, description: v })} /></Item>
      {editor && <Button disabled={saving} onClick={saveDraft} loading={saving}>{t['systemParameters.saveDraft']}</Button>}
    </Form>
  </div>;
  return <Card title={t['systemParameters.title']} extra={<Button disabled={saving} type="primary" onClick={() => open()}>{t['systemParameters.create']}</Button>}>
    <form role="search" aria-label={t['systemParameters.search']} onSubmit={search} style={{ marginBottom: 16 }}>
      <Space wrap align="end">
        <Space direction="vertical" size={4}>
          <label htmlFor="parameter-search-keyword">{t['systemParameters.keyword']}</label>
          <Input id="parameter-search-keyword" name="keyword" allowClear maxLength={200}
            value={filters.keyword ?? ''} onChange={(keyword) => setFilters((current) => ({ ...current, keyword }))} style={{ width: 230 }} />
        </Space>
        <Space direction="vertical" size={4}>
          <label id="parameter-search-type-label" htmlFor="parameter-search-type">{t['systemParameters.type']}</label>
          <Select id="parameter-search-type" aria-labelledby="parameter-search-type-label" allowClear
            value={filters.type} onChange={(type) => setFilters((current) => ({ ...current, type }))}
            placeholder={t['systemParameters.allTypes']} style={{ width: 130 }}>
            {(['STRING', 'INTEGER', 'DECIMAL', 'BOOLEAN'] as const).map((type) => <Select.Option key={type} value={type}>{type}</Select.Option>)}
          </Select>
        </Space>
        <Space direction="vertical" size={4}>
          <label id="parameter-search-status-label" htmlFor="parameter-search-status">{t['systemParameters.status']}</label>
          <Select id="parameter-search-status" aria-labelledby="parameter-search-status-label" allowClear
            value={filters.status} onChange={(status) => setFilters((current) => ({ ...current, status }))}
            placeholder={t['systemParameters.allStatuses']} style={{ width: 130 }}>
            {statusOptions.map(({ value, label }) => <Select.Option key={value} value={value}>{label}</Select.Option>)}
          </Select>
        </Space>
        <Button type="primary" htmlType="submit">{t['systemParameters.search']}</Button>
        <Button htmlType="button" onClick={resetFilters}>{t['systemParameters.reset']}</Button>
      </Space>
    </form>
    {error && editor === false && <Alert type="error" action={
      (error.recoveryAction === 'RETRY_LATER' || error.recoveryAction === 'REFRESH') &&
        <Button size="small" loading={loading} onClick={() => Promise.all([load(), loadEvents()])}>{t['failure.refresh']}</Button>
    } content={errorMessage(error)} style={{ marginBottom: 16 }} />}
    <Table<Parameter> rowKey="key" loading={loading} data={(page?.items || []) as Parameter[]} pagination={{ current: (page?.page || 0) + 1, pageSize: page?.size || query.size, total: page?.totalElements || 0, onChange: (current, size) => setQuery({ ...query, page: current - 1, size }) }} columns={[
      { title: t['systemParameters.key'], dataIndex: 'key' }, { title: t['systemParameters.type'], dataIndex: 'type' }, { title: t['systemParameters.value'], dataIndex: 'value', render: (v) => v === undefined ? '—' : String(v) },
      { title: t['systemParameters.description'], dataIndex: 'description', render: (description) => description || '—' },
      { title: t['systemParameters.status'], dataIndex: 'status', render: (v: Parameter['status']) => <Tag color={v === 'ACTIVE' ? 'green' : 'gray'}>{statusLabels[v]}</Tag> }, { title: t['systemParameters.version'], dataIndex: 'version', render: (v) => v === undefined ? '—' : v },
      { title: t['systemParameters.actions'], render: (_, row) => <Space>
        <Button size="small" disabled={saving || page?.projection === 'summary'} onClick={(event) => { editTrigger.current = event.currentTarget as HTMLButtonElement; open(row); }}>{t['systemParameters.edit']}</Button>
        <Button size="small" disabled={saving} onClick={(event) => { historyTrigger.current = event.currentTarget as HTMLButtonElement; loadHistory(row.key); }}>{t['systemParameters.history']}</Button>
        <Button size="small" disabled={saving || page?.projection === 'summary'} onClick={() => changeStatus(row)}>{row.status === 'ACTIVE' ? t['systemParameters.disable'] : t['systemParameters.enable']}</Button>
      </Space> },
    ]} />
    <Card title={t['systemParameters.deliveryTitle']} style={{ marginTop: 16 }}>
      <p>{t['systemParameters.deliveryHelp']}</p>
      <Table<ParameterEvent> rowKey="eventId" data={events} pagination={false} columns={[
        { title: t['systemParameters.key'], dataIndex: 'parameterKey' },
        { title: t['systemParameters.deliveryStatus'], dataIndex: 'status', render: (value) => <Tag color={value === 'PUBLISHED' ? 'green' : value === 'DEAD_LETTER' ? 'red' : 'orange'}>{value}</Tag> },
        { title: t['systemParameters.attempts'], dataIndex: 'attempts' },
        { title: t['systemParameters.requestId'], dataIndex: 'requestId' },
        { title: t['systemParameters.actions'], render: (_, row) => row.status === 'DEAD_LETTER' ? <Button disabled={saving} size="small" onClick={() => write(() => retryParameterEvent(row.eventId), loadEvents)}>{t['systemParameters.retry']}</Button> : null },
      ]} />
    </Card>
    <Modal title={historyKey ? `${t['systemParameters.history']} · ${historyKey}` : t['systemParameters.history']}
      visible={historyKey !== null} onCancel={closeHistory} afterClose={() => historyTrigger.current?.focus()}
      focusLock autoFocus maskClosable={false} escToExit={!saving} closable={!saving}
      style={{ width: 'min(800px, calc(100vw - 32px))', overflowWrap: 'anywhere' }}
      wrapStyle={{ overscrollBehavior: 'contain' }}
      footer={<Button disabled={saving} onClick={closeHistory}>{t['settings.close']}</Button>} unmountOnExit>
      {historyError && <Alert type="error" content={errorMessage(historyError)}
        action={historyKey && <Button size="small" onClick={() => loadHistory(historyKey)}>{t['systemParameters.retry']}</Button>}
        style={{ marginBottom: 16 }} />}
      {(history || !historyError) && <Table<ParameterVersion> rowKey="revision" data={history?.items || []}
        loading={!history} pagination={false} scroll={{ x: 540 }} columns={[
          { title: t['systemParameters.revision'], dataIndex: 'revision' },
          { title: t['systemParameters.releaseState'], dataIndex: 'state' },
          { title: t['systemParameters.value'], dataIndex: 'value', render: (v) => String(v) },
          { title: t['systemParameters.revisionStatus'], dataIndex: 'status' },
          { title: t['systemParameters.actions'], render: (_, row) => row.state === 'DRAFT'
            ? <Button disabled={saving} size="small" type="primary" onClick={() => publish(row)}>{t['systemParameters.publish']}</Button>
            : <Button disabled={saving} size="small" onClick={() => rollback(row)}>{t['systemParameters.rollback']}</Button> },
        ]} />}
    </Modal>
    <Modal title={t['systemParameters.edit']} visible={Boolean(editor)} onCancel={closeEditor} onOk={save}
      afterClose={() => editTrigger.current?.focus()} focusLock autoFocus unmountOnExit
      maskClosable={false} escToExit={!saving} closable={!saving} confirmLoading={saving}
      cancelButtonProps={{ disabled: saving }} style={{ width: 'min(520px, calc(100vw - 32px))' }}
      wrapStyle={{ overscrollBehavior: 'contain' }}>
      {editor && editorForm}
    </Modal>
    <Drawer title={t['systemParameters.create']} visible={editor === null} onCancel={closeEditor} onOk={save} okButtonProps={{ loading: saving, disabled: saving }} width={520}>
      {editor === null && editorForm}
    </Drawer>
  </Card>;
}
