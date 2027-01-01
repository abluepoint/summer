import useInitialLoading from '@/hooks/useInitialLoading';
import AppLoading from '@/components/AppLoading';
import { useBusinessDictionary } from '@/pages/dictionary/business';
import React, { useEffect, useState } from 'react';
import axios from 'axios';
import {
  Alert,
  Button,
  Card,
  Input,
  Modal,
  Message,
  Space,
  Table,
} from '@arco-design/web-react';
import { useInterfaceOperations } from '@/auth/useInterfaceOperations';
import { readEnvelope, readFailure } from '@/pages/customer/contract.mjs';
import {
  Draft,
  Row,
  labels,
  registrationPayload,
  RegistrationFields,
} from './RegistrationFields';
import './style.less';

const endpoint = '/api/v1/platform/enterprise-information';
type Editor = { row?: Row; readOnly: boolean; draft: Draft };
type Action = { kind: 'disable' | 'delete'; row: Row };
const defaultStatuses = {
  ACTIVE: '启用',
  DISABLED: '已停用',
  FROZEN: '已冻结',
  REJECTED: '已驳回',
};
function column(title: string, value: (row: Row) => React.ReactNode) {
  return {
    title,
    render: (_: unknown, row: Row) => ({
      props: { 'data-label': title },
      children: value(row),
    }),
  };
}

function failure(e: unknown) {
  if (axios.isAxiosError(e))
    return (
      readFailure(e.response?.data, e.response?.status || 0).message ||
      e.message
    );
  return e instanceof Error ? e.message : '请求失败，请重试';
}

export default function EnterpriseInformation() {
  const { labels: statusLabels } = useBusinessDictionary('enterprise', defaultStatuses);
  const { actions: allowed, pending: checking } = useInterfaceOperations({ kind: 'PLATFORM' }, [
    'enterpriseInfo.create',
    'enterpriseInfo.edit',
    'enterpriseInfo.disable',
    'enterpriseInfo.delete',
  ]);
  const [rows, setRows] = useState<Row[]>([]);
  const [refresh, setRefresh] = useState(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [query, setQuery] = useState('');
  const [editor, setEditor] = useState<Editor>();
  const [action, setAction] = useState<Action>();
  const [saving, setSaving] = useState(false);
  const [formError, setFormError] = useState('');

  useEffect(() => {
    const abort = new AbortController();
    setLoading(true);
    setError('');
    axios
      .get(endpoint, { signal: abort.signal })
      .then((response) => {
        if (!abort.signal.aborted)
          setRows(readEnvelope(response.data, response.status));
      })
      .catch((e) => {
        if (!abort.signal.aborted) setError(failure(e));
      })
      .finally(() => {
        if (!abort.signal.aborted) setLoading(false);
      });
    return () => abort.abort();
  }, [refresh]);

  function open(row?: Row, readOnly = false) {
    setFormError('');
    setEditor({
      row,
      readOnly,
      draft: { ...row?.registration, name: row?.name || '' },
    });
  }

  const draft = editor?.draft || {};
  const region = [draft.province, draft.city, draft.district].filter(Boolean);
  async function save(event: React.FormEvent) {
    event.preventDefault();
    if (saving || !editor || editor.readOnly) return;
    if (region.length !== 3) {
      setFormError('请选择省、市和区县');
      return;
    }
    setSaving(true);
    setFormError('');
    try {
      const data = registrationPayload(draft);
      const response = editor.row
        ? await axios.put(endpoint + '/' + editor.row.enterpriseId, {
            ...data,
            version: editor.row.version,
          })
        : await axios.post(endpoint, data);
      readEnvelope(response.data, response.status);
      setEditor(undefined);
      setRefresh((v) => v + 1);
    } catch (e) {
      setFormError(failure(e));
    } finally {
      setSaving(false);
    }
  }

  function confirmAction(kind: Action['kind'], row: Row) {
    setFormError('');
    setAction({ kind, row });
  }

  async function applyAction() {
    if (!action || saving) return;
    setSaving(true);
    setFormError('');
    const { kind, row } = action;
    const url = endpoint + '/' + encodeURIComponent(row.enterpriseId);
    const config = { params: { version: row.version } };
    try {
      const response =
        kind === 'disable'
          ? await axios.post(url + '/disable', null, config)
          : await axios.delete(url, config);
      const result = readEnvelope(response.data, response.status);
      setRows((current) =>
        kind === 'delete'
          ? current.filter((item) => item.enterpriseId !== row.enterpriseId)
          : current.map((item) =>
              item.enterpriseId === row.enterpriseId ? result : item
            )
      );
      setRefresh((v) => v + 1);
      setAction(undefined);
      Message.success(kind === 'delete' ? '企业已删除' : '企业已停用');
    } catch (e) {
      setFormError(failure(e));
    } finally {
      setSaving(false);
    }
  }

  const search = query.trim().toLowerCase();
  const initializing = useInitialLoading(checking || loading);
  if (initializing) return <AppLoading fullScreen={false} />;
  return (
    <Card
      className="enterprise-info-page"
      title="平台企业管理"
      extra={
        <Space>
          <Button onClick={() => setRefresh((v) => v + 1)}>刷新</Button>
          <Button
            type="primary"
            disabled={!allowed['enterpriseInfo.create']}
            onClick={() => open()}
          >
            新增企业
          </Button>
        </Space>
      }
    >
      <Input.Search
        aria-label="搜索企业"
        placeholder="搜索企业名称或统一社会信用代码"
        value={query}
        onChange={setQuery}
        allowClear
        style={{ width: 320, maxWidth: '100%', marginBottom: 16 }}
      />
      {error && <Alert type="error" content={error} />}
      <Table
        rowKey="enterpriseId"
        loading={loading}
        data={rows.filter((r) =>
          [r.name, r.registration?.creditCode].some((s) =>
            s?.toLowerCase().includes(search)
          )
        )}
        columns={[
          column(labels.name, (r) => r.name),
          column(labels.creditCode, (r) => r.registration?.creditCode || '—'),
          column(
            labels.legalRepresentative,
            (r) => r.registration?.legalRepresentative || '—'
          ),
          column(
            '所在地区',
            (r) =>
              [
                r.registration?.province,
                r.registration?.city,
                r.registration?.district,
              ]
                .filter(Boolean)
                .join(' / ') || '—'
          ),
          column('企业状态', (r) => statusLabels[r.status] || '—'),
          column('操作', (r) => (
            <div className="enterprise-info-row-actions">
              <Button onClick={() => open(r, true)}>查看</Button>
              <Button
                disabled={!allowed['enterpriseInfo.edit']}
                onClick={() => open(r)}
              >
                编辑
              </Button>
              <Button
                disabled={
                  r.status === 'DISABLED' || !allowed['enterpriseInfo.disable']
                }
                onClick={() => confirmAction('disable', r)}
              >
                停用
              </Button>
              <Button
                status="danger"
                disabled={!allowed['enterpriseInfo.delete']}
                onClick={() => confirmAction('delete', r)}
              >
                删除
              </Button>
            </div>
          )),
        ]}
      />
      <Modal
        visible={!!action}
        title={action?.kind === 'delete' ? '删除企业' : '停用企业'}
        okText={action?.kind === 'delete' ? '确认删除' : '确认停用'}
        cancelText="取消"
        cancelButtonProps={{ autoFocus: true, disabled: saving }}
        okButtonProps={{ status: 'danger' }}
        confirmLoading={saving}
        focusLock
        autoFocus
        maskClosable={false}
        unmountOnExit
        onCancel={() => {
          if (!saving) setAction(undefined);
        }}
        onOk={applyAction}
      >
        {action && (
          <p>
            {action.kind === 'delete'
              ? `删除“${action.row.name}”后，企业将从列表移除，成员无法再访问该租户。历史记录保留，原统一社会信用代码可重新登记。`
              : `停用“${action.row.name}”后，成员将无法访问该租户，企业信息仍可查看和维护。`}
          </p>
        )}
        {formError && <Alert type="error" content={formError} />}
      </Modal>
      <Modal
        visible={!!editor}
        title={
          editor?.readOnly
            ? '企业信息'
            : editor?.row
            ? '编辑企业信息'
            : '新增企业'
        }
        style={{ width: 'min(840px, 96vw)' }}
        onCancel={() => {
          if (!saving) setEditor(undefined);
        }}
        footer={null}
        unmountOnExit
      >
        {editor && (
          <form onSubmit={save}>
            <RegistrationFields
              draft={draft}
              readOnly={editor.readOnly}
              areasEndpoint={endpoint + '/areas'}
              onChange={(next) => setEditor({ ...editor, draft: next })}
            />
            {formError && <Alert type="error" content={formError} />}
            <div className="enterprise-info-actions">
              <Button disabled={saving} onClick={() => setEditor(undefined)}>
                {editor.readOnly ? '关闭' : '取消'}
              </Button>
              {!editor.readOnly && (
                <Button type="primary" htmlType="submit" loading={saving}>
                  保存
                </Button>
              )}
            </div>
          </form>
        )}
      </Modal>
    </Card>
  );
}
