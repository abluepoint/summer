import { useBusinessDictionary } from '@/pages/dictionary/business';
import React, { useCallback, useEffect, useRef, useState } from 'react';
import axios from 'axios';
import {
  Alert,
  Button,
  Card,
  Descriptions,
  Drawer,
  Form,
  Input,
  InputNumber,
  Message,
  Modal,
  Radio,
  Select,
  Space,
  Table,
  Tag,
  Typography,
} from '@arco-design/web-react';
import { useInterfaceOperationGroups } from '@/auth/useInterfaceOperations';
import useInitialLoading from '@/hooks/useInitialLoading';
import { showActionError } from '@/auth/requestErrors';
import { useDirectory } from '../platform/directory';
import { readEnvelope, readFailure } from '@/pages/customer/contract.mjs';
import ActiveEnterprisePage, {
  EnterprisePageProps,
} from '../enterprise/ActiveEnterprisePage';
import RepositoryFields, { Mapping } from './RepositoryFields';
import './style.less';

const providers = {
  CODEX_APP_SERVER: 'Codex App Server',
  CLAUDE_AGENT_SDK: 'Claude Agent SDK',
  DEEPSEEK_HARNESS: 'DeepSeek Harness',
  OTHER: '其他',
};

const statuses = {
  ONLINE: { label: '在线', color: 'green' },
  OFFLINE: { label: '离线', color: 'orange' },
  WAITING: { label: '待接入', color: 'arcoblue' },
  DISABLED: { label: '已停用', color: 'gray' },
};

// Keep the original groups for servers that predate deletion or access management.
const operationGroups = [
  [
    'runtimeConnections.create',
    'runtimeConnections.status',
    'runtimeConnections.rotate',
  ],
  ['runtimeConnections.delete'],
  ['runtimeConnections.access', 'runtimeConnections.authorize'],
];

type Runtime = {
  name: string;
  provider: keyof typeof providers;
  maxConcurrency?: number;
  id: string;
  enabled: boolean;
  status: keyof typeof statuses;
  lastConnectedAt?: string | null;
  maintenance?: boolean;
  repositoryId?: string | null;
  repositoryName?: string | null;
  repositoryDirectory?: string | null;
  localDirectory?: string | null;
  appServerAddress?: string | null;
  ratholePairId?: string | null;
  appServerForwardId?: string | null;
  appServerForwardAddress?: string | null;
};
type Credential = { runtime: Runtime; token: string };

async function request<T>(
  send: () => Promise<{ data: unknown; status: number }>
) {
  try {
    const response = await send();
    return readEnvelope(response.data, response.status) as T;
  } catch (error) {
    if (!axios.isAxiosError(error)) throw error;
    throw readFailure(
      error.response?.data,
      error.response?.status || 0,
      String(error.response?.headers?.['x-request-id'] || '')
    );
  }
}

const lastConnected = (value?: string | null) =>
  value ? new Date(value).toLocaleString() : '尚未连接';
const isEnabled = (runtime: Runtime) => runtime.enabled && !runtime.maintenance;
const drawerDialog = { role: 'dialog', 'aria-modal': true } as const;
const failure = (error: unknown) => {
  const detail = error as ReturnType<typeof readFailure>;
  return detail?.message || '连接操作失败，请重试。';
};

export default function AgentManagementPage() {
  return <ActiveEnterprisePage page={RuntimeList} />;
}

function RuntimeList({ enterprise, onBusy, onDirty }: EnterprisePageProps) {
  const providerNames = useBusinessDictionary('runtime-provider', providers);
  const { labels } = useBusinessDictionary('runtime-status',
    Object.fromEntries(Object.entries(statuses).map(([key, item]) => [key, item.label])));
  const tag = (status: Runtime['status']) => (
    <Tag color={statuses[status].color}>{labels[status]}</Tag>
  );
  const base =
    '/api/v1/enterprises/' +
    encodeURIComponent(enterprise) +
    '/runtime-connections';
  const { actions: allowed, pending: checking } = useInterfaceOperationGroups(
    { kind: 'TENANT', id: enterprise },
    operationGroups
  );
  const [authorizing, setAuthorizing] = useState<Runtime>();
  const [rows, setRows] = useState<Runtime[]>([]);
  const [loading, setLoading] = useState(true);
  const initializing = useInitialLoading(checking || loading);
  const [busy, setBusy] = useState(false);
  const busyRef = useRef(false);
  const [listError, setListError] = useState<string>();
  const [editorError, setEditorError] = useState<string>();
  const [creating, setCreating] = useState(false);
  const [editing, setEditing] = useState<Runtime>();
  const [selectedId, setSelectedId] = useState<string>();
  const [credential, setCredential] = useState<Credential>();
  const generation = useRef(0);

  const load = useCallback(async () => {
    const version = ++generation.current;
    try {
      const records = await request<(Runtime & { defaultFilePath?: string })[]>(
        () => axios.get(base)
      );
      if (generation.current === version) {
        setRows(
          records.map(({ defaultFilePath, ...row }) => ({
            ...row,
            localDirectory: row.localDirectory ?? defaultFilePath,
          }))
        );
        setListError(undefined);
      }
    } catch (error) {
      if (generation.current === version) {
        if ([401, 403].includes((error as { status?: number }).status)) {
          setRows([]);
          setSelectedId(undefined);
          setEditing(undefined);
          setAuthorizing(undefined);
          onDirty(false);
          setCredential(undefined);
        }
        setListError(failure(error));
      }
    } finally {
      if (generation.current === version) setLoading(false);
    }
  }, [base, onDirty]);

  const cancelLoad = useCallback(() => {
    generation.current++;
  }, []);
  useEffect(() => {
    load();
    const interval = window.setInterval(load, 15000);
    return () => {
      cancelLoad();
      window.clearInterval(interval);
    };
  }, [load, cancelLoad]);

  const selected = rows.find((row) => row.id === selectedId);
  const closeEditor = () => {
    setCreating(false);
    setEditorError(undefined);
    onDirty(false);
  };

  async function run(
    action: () => Promise<void>,
    showError?: (message: string) => void
  ) {
    if (busyRef.current) return;
    busyRef.current = true;
    setBusy(true);
    onBusy(true);
    try {
      await action();
      await load();
    } catch (error) {
      if (showError) showError(failure(error));
      else showActionError(error, failure(error));
    } finally {
      busyRef.current = false;
      setBusy(false);
      onBusy(false);
    }
  }

  const toggle = (runtime: Runtime) => {
    const enabled = !isEnabled(runtime);
    const label = enabled ? '启用连接' : '停用连接';
    Modal.confirm({
      title: label,
      content: enabled
        ? '启用后，运行时可使用当前凭据重新连接。'
        : '停用后，Summer 将断开该运行时的连接并停止下发任务。',
      okText: label,
      cancelText: '取消',
      focusLock: true,
      onOk: () =>
        run(async () => {
          await request<Runtime>(() =>
            axios.patch(base + '/' + runtime.id, {
              enabled,
              maintenance: false,
            })
          );
          Message.success(enabled ? '连接已启用' : '连接已停用');
        }),
    });
  };

  const closeSettings = () => {
    setSelectedId(editing.id);
    setEditing(undefined);
    setEditorError(undefined);
    onDirty(false);
  };

  const remove = (runtime: Runtime) =>
    Modal.confirm({
      title: '删除运行时',
      content: `确定删除「${runtime.name}」？接入凭据将失效，使用授权、目录映射和项目文件授权将一并移除。存储库和本机文件会保留。`,
      okText: '确认删除',
      cancelText: '取消',
      okButtonProps: { status: 'danger' },
      focusLock: true,
      autoFocus: true,
      cancelButtonProps: { autoFocus: true },
      onOk: () =>
        run(async () => {
          await request<boolean>(() => axios.delete(base + '/' + runtime.id));
          setSelectedId((current) =>
            current === runtime.id ? undefined : current
          );
          Message.success('运行时已删除');
        }),
    });

  const rotate = (runtime: Runtime) =>
    Modal.confirm({
      title: '更新接入凭据',
      content: '更新后原凭据立即失效。运行时需改用新凭据重新连接。',
      okText: '更新凭据',
      cancelText: '取消',
      focusLock: true,
      onOk: () =>
        run(async () => {
          const updated = await request<Credential>(() =>
            axios.post(base + '/' + runtime.id + ':rotate')
          );
          setSelectedId(undefined);
          setCredential(updated);
        }),
    });

  const closeAccess = () => {
    setAuthorizing(undefined);
    onDirty(false);
  };
  if (initializing) {
    return <Card title="运行时管理" loading />;
  }
  const canAuthorize =
    allowed['runtimeConnections.access'] &&
    allowed['runtimeConnections.authorize'];
  const accessUrl = authorizing && base + '/' + authorizing.id + '/access';
  const canCreate = allowed['runtimeConnections.create'];
  const canDelete = allowed['runtimeConnections.delete'];
  return (
    <Card
      title="运行时管理"
      extra={
        <Space>
          <Button
            onClick={() => {
              setLoading(true);
              load();
            }}
            loading={loading}
          >
            刷新
          </Button>
          {canCreate && (
            <Button
              type="primary"
              disabled={busy}
              onClick={() => {
                setCreating(true);
              }}
            >
              添加运行时
            </Button>
          )}
        </Space>
      }
    >
      {listError && (
        <Alert type="error" content={listError} style={{ marginBottom: 16 }} />
      )}
      <Table<Runtime>
        rowKey="id"
        data={rows}
        loading={loading}
        scroll={{ x: canAuthorize ? 840 : 730 }}
        noDataElement={listError ? undefined : '暂无运行时'}
        columns={[
          { title: '名称', dataIndex: 'name' },
          {
            title: '运行时类型',
            render: (_, row) => providerNames.labels[row.provider] || row.provider,
          },
          {
            title: '连接状态',
            render: (_, row) => tag(isEnabled(row) ? row.status : 'DISABLED'),
          },
          { title: '最大并发数', render: (_, row) => row.maxConcurrency ?? 1 },
          {
            title: '最近连接',
            render: (_, row) => lastConnected(row.lastConnectedAt),
          },
          {
            title: '操作',
            width: 124 + (canDelete ? 68 : 0) + (canAuthorize ? 108 : 0),
            render: (_, row) => (
              <Space>
                <Button onClick={() => setSelectedId(row.id)}>
                  管理连接
                </Button>
                {canAuthorize && (
                  <Button disabled={busy} onClick={() => setAuthorizing(row)}>
                    使用授权
                  </Button>
                )}
                {canDelete && (
                  <Button
                    status="danger"
                    disabled={busy}
                    onClick={() => remove(row)}
                  >
                    删除
                  </Button>
                )}
              </Space>
            ),
          },
        ]}
      />

      {authorizing && (
        <AccessEditor
          key={authorizing.id}
          runtime={authorizing}
          url={accessUrl}
          busy={busy}
          onClose={closeAccess}
          onDirty={() => onDirty(true)}
          onSave={(input, failed) =>
            run(async () => {
              await request<AccessSelection>(() => axios.put(accessUrl, input));
              closeAccess();
              Message.success('运行时授权已保存');
            }, failed)
          }
        />
      )}

      {creating && (
        <RuntimeEditor
          busy={busy}
          error={editorError}
          onDirty={() => onDirty(true)}
          onClose={closeEditor}
          onSave={(values) =>
            run(async () => {
              const created = await request<Credential>(() =>
                axios.post(base, values)
              );
              closeEditor();
              setCredential(created);
            }, setEditorError)
          }
        />
      )}

      <Drawer
        title="管理连接"
        visible={Boolean(selected)}
        width="min(520px, 100vw)"
        footer={null}
        aria-label="管理连接"
        {...drawerDialog}
        focusLock
        autoFocus
        onCancel={() => setSelectedId(undefined)}
      >
        {selected && (
          <>
            <Typography.Title heading={5} style={{ overflowWrap: 'anywhere' }}>
              {selected.name}
            </Typography.Title>
            <Descriptions
              column={1}
              layout="inline-vertical"
              data={[
                { label: '运行时类型', value: providerNames.labels[selected.provider] },
                {
                  label: '连接状态',
                  value: tag(
                    isEnabled(selected) ? selected.status : 'DISABLED'
                  ),
                },
                { label: '最大并发数', value: selected.maxConcurrency ?? 1 },
                {
                  label: '最近连接',
                  value: lastConnected(selected.lastConnectedAt),
                },
                ...(selected.appServerForwardAddress ||
                selected.appServerAddress
                  ? [
                      {
                        label: 'App Server 地址',
                        value:
                          selected.appServerForwardAddress ||
                          selected.appServerAddress,
                      },
                    ]
                  : []),
                {
                  label: '运行时本机目录',
                  value: selected.localDirectory ? (
                    <Typography.Text
                      copyable
                      style={{ overflowWrap: 'anywhere' }}
                    >
                      {selected.localDirectory}
                    </Typography.Text>
                  ) : (
                    '未配置'
                  ),
                },
                {
                  label: '文件存储库目录',
                  value: selected.repositoryId ? (
                    <span style={{ overflowWrap: 'anywhere' }}>
                      <strong>{selected.repositoryName || '已绑定的存储库'}</strong>
                      {' /' + (selected.repositoryDirectory || '')}
                    </span>
                  ) : (
                    '未配置'
                  ),
                },
                {
                  label: '运行时 ID',
                  value: (
                    <Typography.Text copyable>{selected.id}</Typography.Text>
                  ),
                },
              ]}
            />
            <Space wrap>
              {allowed['runtimeConnections.status'] && (
                <>
                  <Button
                    type="primary"
                    disabled={busy}
                    onClick={() => {
                      setEditorError(undefined);
                      setEditing(selected);
                      setSelectedId(undefined);
                    }}
                  >
                    编辑配置
                  </Button>
                  <Button disabled={busy} onClick={() => toggle(selected)}>
                    {isEnabled(selected) ? '停用连接' : '启用连接'}
                  </Button>
                </>
              )}
              {allowed['runtimeConnections.rotate'] && (
                <Button disabled={busy} onClick={() => rotate(selected)}>
                  更新接入凭据
                </Button>
              )}
              {canDelete && (
                <Button
                  status="danger"
                  disabled={busy}
                  onClick={() => remove(selected)}
                >
                  删除运行时
                </Button>
              )}
            </Space>
          </>
        )}
      </Drawer>

      {editing && (
        <RuntimeEditor
          runtime={editing}
          busy={busy}
          error={editorError}
          onDirty={() => onDirty(true)}
          onClose={closeSettings}
          onSave={(patch) =>
            run(async () => {
              const updated = await request<Runtime>(() =>
                axios.patch(base + '/' + editing.id, patch)
              );
              setRows((rows) =>
                rows.map((row) => (row.id === updated.id ? updated : row))
              );
              closeSettings();
              Message.success('运行时配置已保存');
            }, setEditorError)
          }
        />
      )}

      <Modal
        title="运行时接入信息"
        visible={Boolean(credential)}
        footer={null}
        focusLock
        autoFocus
        maskClosable={false}
        onCancel={() => setCredential(undefined)}
      >
        {credential && (
          <>
            <Alert
              type="info"
              content="凭据只在生成时显示，请先复制并妥善保存。"
              style={{ marginBottom: 16 }}
            />
            <Descriptions
              column={1}
              layout="inline-vertical"
              data={[
                {
                  label: '运行时 ID',
                  value: (
                    <Typography.Text copyable>
                      {credential.runtime.id}
                    </Typography.Text>
                  ),
                },
                {
                  label: '接入凭据',
                  value: (
                    <Typography.Text copyable>
                      {credential.token}
                    </Typography.Text>
                  ),
                },
              ]}
            />
            {credential.runtime.provider !== 'OTHER' && (
              <Typography.Paragraph>
                在 Summer Client 添加同类型的运行时连接，填写运行时 ID 和接入凭据。
              </Typography.Paragraph>
            )}
            <Button type="primary" onClick={() => setCredential(undefined)}>
              完成
            </Button>
          </>
        )}
      </Modal>
    </Card>
  );
}

type AccessChoice = {
  id: string;
  name: string;
  active: boolean;
  selected: boolean;
};
type AccessSelection = {
  version: number;
  members: AccessChoice[];
  groups: AccessChoice[];
};
type AccessInput = {
  version: number;
  members: { id: string }[];
  groups: { id: string }[];
};

function AccessEditor({
  runtime,
  url,
  busy,
  onClose,
  onDirty,
  onSave,
}: {
  runtime: Runtime;
  url: string;
  busy: boolean;
  onClose: () => void;
  onDirty: () => void;
  onSave: (input: AccessInput, failed: (message: string) => void) => void;
}) {
  const [selection, setSelection] = useState<AccessSelection>();
  const [values, setValues] = useState<Record<'members' | 'groups', string[]>>({
    members: [],
    groups: [],
  });
  const [error, setError] = useState('');
  const [retry, setRetry] = useState(0);
  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    setError('');
    request<AccessSelection>(() => axios.get(url, { signal }))
      .then((result) => {
        if (signal.aborted) return;
        const selected = (items: AccessChoice[]) =>
          items.filter((item) => item.selected).map((item) => item.id);
        setValues({
          members: selected(result.members),
          groups: selected(result.groups),
        });
        setSelection(result);
      })
      .catch((reason) => {
        if (!signal.aborted) setError(failure(reason));
      });
    return () => controller.abort();
  }, [url, retry]);

  const save = () => {
    if (!selection || busy) return;
    const ref = (id: string) => ({ id });
    onSave(
      {
        version: selection.version,
        members: values.members.map(ref),
        groups: values.groups.map(ref),
      },
      setError
    );
  };

  return (
    <Modal
      title="使用授权"
      visible
      style={{ width: 'min(500px, calc(100vw - 24px))' }}
      okText="保存"
      cancelText="取消"
      okButtonProps={{ disabled: !selection }}
      confirmLoading={busy}
      maskClosable={false}
      focusLock
      autoFocus
      onOk={save}
      onCancel={() => !busy && onClose()}
    >
      <Typography.Title heading={6} style={{ overflowWrap: 'anywhere', marginTop: 0 }}>
        {runtime.name}
      </Typography.Title>
      {error && (
        <Alert
          type="error"
          content={error}
          action={!selection && <Button onClick={() => setRetry((n) => n + 1)}>重试</Button>}
        />
      )}
      <Form layout="vertical">
        {(['members', 'groups'] as const).map((key) => {
          const label = key === 'members' ? '用户' : '用户组';
          return (
            <Form.Item key={key} label={label}>
              <Select
                aria-label={label}
                mode="multiple"
                showSearch
                allowClear
                loading={!selection && !error}
                disabled={!selection || busy}
                placeholder={`搜索并选择当前租户的${label}`}
                notFoundContent={`暂无匹配的${label}`}
                value={values[key]}
                options={selection?.[key].map((item) => ({
                  value: item.id,
                  label: item.active ? item.name : item.name + '（已停用）',
                }))}
                onChange={(ids: string[]) => {
                  setValues((prev) => ({ ...prev, [key]: ids }));
                  setError('');
                  onDirty();
                }}
              />
            </Form.Item>
          );
        })}
      </Form>
      {selection && (
        <Typography.Text type="secondary">
          {values.members.length || values.groups.length
            ? '已选用户和所选用户组的成员还需具备智能体使用权限。'
            : '未选择用户或用户组，保存后无人可使用此运行时。'}
        </Typography.Text>
      )}
    </Modal>
  );
}

type RuntimeSettings = {
  name: string;
  provider: Runtime['provider'];
  maxConcurrency: number;
  localDirectory?: string;
  appServerAddress?: string;
  ratholePairId?: string;
  appServerForwardId?: string;
};

type RuntimePatch = Partial<RuntimeSettings & Mapping> & {
  clearLocalDirectory?: boolean;
  clearDirectoryMapping?: boolean;
  clearAppServer?: boolean;
};

type AddressMode = 'direct' | 'forward' | 'none';

function RuntimeEditor({
  runtime,
  busy,
  error,
  onDirty,
  onClose,
  onSave,
}: {
  runtime?: Runtime;
  busy: boolean;
  error?: string;
  onDirty: () => void;
  onClose: () => void;
  onSave: (patch: RuntimePatch) => Promise<void>;
}) {
  const { labels, options: providerOptions } = useBusinessDictionary('runtime-provider', providers);
  const initialMode: AddressMode = runtime?.ratholePairId
    ? 'forward'
    : runtime && !runtime.appServerAddress
    ? 'none'
    : 'direct';
  const [mode, setMode] = useState<AddressMode>(initialMode);
  const [mapping, setMapping] = useState<Mapping>({
    repositoryId: runtime?.repositoryId ?? '',
    repositoryDirectory: runtime?.repositoryDirectory ?? '',
  });
  const [pairId, setPairId] = useState(runtime?.ratholePairId ?? '');
  const [forwardId, setForwardId] = useState(runtime?.appServerForwardId ?? '');
  const [addressError, setAddressError] = useState('');
  const [form] = Form.useForm<RuntimeSettings>();
  const draftProvider = Form.useWatch('provider', form);
  const provider = runtime?.provider ?? draftProvider ?? 'CODEX_APP_SERVER';
  const executable = provider !== 'OTHER';
  const forwarding = executable && mode === 'forward';
  const pairs = useDirectory<
    {
      id: string;
      name: string;
      state: string;
      enabled: boolean;
    }[]
  >(forwarding ? '/rathole-connections/servers/reviews' : '');
  type Rule = {
    id: string;
    pairId: string;
    name: string;
    address: string;
  };
  const serverRules = useDirectory<Rule[]>(
    forwarding ? '/rathole-connections/servers/forwards?appServerOnly=true' : ''
  );
  const activePairs = (pairs.data ?? []).filter(
    (pair) => pair.state === 'APPROVED' && pair.enabled
  );
  const selectedPair = activePairs.find((pair) => pair.id === pairId);
  const selectableRules = (serverRules.data ?? []).filter(
    (rule) =>
      rule.pairId === selectedPair?.id &&
      (!rule.name.startsWith('appserver_') ||
        rule.name === 'appserver_' + runtime?.id.replace(/-/g, ''))
  );
  const activeRule = selectableRules.find((rule) => rule.id === forwardId);
  const matchingSavedRule =
    forwardId === (runtime?.appServerForwardId ?? '') &&
    pairId === runtime?.ratholePairId;
  const dirtyAddress = () => {
    setAddressError('');
    onDirty();
  };
  const save = async () => {
    if (busy) return;
    const values = await form.validate().catch(() => null);
    if (!values) return;
    const patch: RuntimePatch = {};
    const name = values.name.trim();
    if (name !== runtime?.name) patch.name = name;
    if (!runtime) {
      patch.provider = values.provider;
      if (executable && provider !== 'CODEX_APP_SERVER' && values.localDirectory)
        patch.localDirectory = values.localDirectory;
    }
    if (!runtime || values.maxConcurrency !== (runtime.maxConcurrency ?? 1)) {
      patch.maxConcurrency = values.maxConcurrency;
    }
    if (runtime) {
      const local = values.localDirectory || '';
      if (local !== (runtime.localDirectory ?? '')) {
        if (local) patch.localDirectory = local;
        else patch.clearLocalDirectory = true;
      }
      if (mapping.repositoryId) {
        if (
          mapping.repositoryId !== runtime.repositoryId ||
          mapping.repositoryDirectory !== (runtime.repositoryDirectory ?? '')
        ) {
          Object.assign(patch, mapping);
        }
      } else if (runtime.repositoryId) {
        patch.clearDirectoryMapping = true;
      }
      if (executable && mode === 'none' && initialMode !== 'none') {
        patch.clearAppServer = true;
      }
    }
    if (forwarding && !matchingSavedRule) {
      if (!activeRule) {
        setAddressError('请选择配对客户端及其可用的 TCP 转发规则。');
        return;
      }
      patch.ratholePairId = pairId;
      patch.appServerForwardId = activeRule.id;
    }
    if (executable && mode === 'direct') {
      const address = values.appServerAddress?.trim();
      if (!address) {
        setAddressError('请输入 App Server 地址。');
        return;
      }
      if (initialMode !== 'direct' || address !== runtime?.appServerAddress) {
        patch.appServerAddress = address;
      }
    }
    if (Object.keys(patch).length === 0) return onClose();
    return onSave(patch);
  };

  return (
    <Modal
      title={runtime ? '编辑运行时配置' : '添加运行时'}
      className="runtime-settings"
      visible
      okText={runtime ? '保存' : '添加'}
      cancelText="取消"
      confirmLoading={busy}
      maskClosable={false}
      focusLock
      autoFocus
      onOk={save}
      onCancel={() => !busy && onClose()}
    >
      {error && <Alert type="error" content={error} />}
      <Form
        form={form}
        className={runtime ? 'runtime-settings-edit' : undefined}
        layout="vertical"
        initialValues={{
          name: runtime?.name ?? '',
          provider: runtime?.provider ?? 'CODEX_APP_SERVER',
          maxConcurrency: runtime?.maxConcurrency ?? 1,
          localDirectory: runtime?.localDirectory ?? '',
          appServerAddress:
            initialMode === 'direct' ? runtime?.appServerAddress ?? '' : '',
        }}
        onValuesChange={onDirty}
      >
        <Form.Item
          label="名称"
          field="name"
          rules={[{ required: true, match: /\S/, message: '请输入名称' }]}
        >
          <Input aria-label="名称" maxLength={120} disabled={busy} />
        </Form.Item>
        {runtime ? (
          <Form.Item label="运行时类型" className="runtime-setting-half">
            <Input
              aria-label="运行时类型"
              value={labels[runtime.provider] ?? runtime.provider}
              readOnly
            />
          </Form.Item>
        ) : (
          <Form.Item
            label="运行时类型"
            field="provider"
            rules={[{ required: true, message: '请选择运行时类型' }]}
          >
            <Select
              aria-label="运行时类型"
              options={providerOptions}
              disabled={busy}
              onChange={dirtyAddress}
            />
          </Form.Item>
        )}
        <Form.Item
          label="最大并发数"
          field="maxConcurrency"
          className="runtime-setting-half"
          extra={runtime ? '取值 1–100' : '允许同时执行的任务数，取值 1–100。'}
          rules={[
            {
              required: true,
              validator: (value: number, callback: (error?: string) => void) =>
                callback(
                  Number.isInteger(value) && value >= 1 && value <= 100
                    ? undefined
                    : '请输入 1 到 100 之间的整数'
                ),
            },
          ]}
        >
          <InputNumber
            aria-label="最大并发数"
            min={1}
            max={100}
            step={1}
            disabled={busy}
          />
        </Form.Item>
        {executable && (
          <>
            <Form.Item label="App Server 地址">
              <Radio.Group
                aria-label="地址填写方式"
                value={mode}
                disabled={busy}
                onChange={(value) => {
                  setMode(value);
                  dirtyAddress();
                }}
              >
                <Radio value="direct">TCP 地址</Radio>
                <Radio value="forward">网络转发</Radio>
                {runtime && <Radio value="none">不配置</Radio>}
              </Radio.Group>
            </Form.Item>
            {mode === 'direct' ? (
              <Form.Item
                label="TCP 地址"
                field="appServerAddress"
                extra="填写 Summer 可连接的环回地址，例如 tcp://127.0.0.1:18687。"
                rules={[
                  {
                    match: /^(?:tcp:\/\/127\.0\.0\.1:[0-9]{1,5})?$/,
                    message: '请输入环回 TCP 地址',
                  },
                ]}
              >
                <Input
                  aria-label="TCP 地址"
                  onChange={dirtyAddress}
                  disabled={busy}
                />
              </Form.Item>
            ) : forwarding ? (
              <>
                <Form.Item label="配对客户端">
                  <Select
                    aria-label="配对客户端"
                    value={selectedPair?.id}
                    placeholder={
                      pairs.data && pairId && !selectedPair
                        ? '原配对不可用，请重新选择'
                        : '选择服务端已批准的配对客户端'
                    }
                    notFoundContent="服务端暂无已启用的配对客户端"
                    loading={!pairs.data && !pairs.error}
                    disabled={busy || Boolean(pairs.error)}
                    options={activePairs.map((item) => ({
                      label: item.name,
                      value: item.id,
                    }))}
                    onChange={(value) => {
                      setPairId(value);
                      setForwardId('');
                      dirtyAddress();
                    }}
                  />
                </Form.Item>
                <Form.Item label="转发规则">
                  <Select
                    aria-label="转发规则"
                    value={forwardId || undefined}
                    placeholder="选择此配对的服务端 TCP 转发规则"
                    notFoundContent="此配对暂无可用的 TCP 转发规则"
                    loading={!serverRules.data && !serverRules.error}
                    disabled={busy || !selectedPair || Boolean(serverRules.error)}
                    options={selectableRules.map((rule) => ({
                      value: rule.id,
                      label: rule.name,
                    }))}
                    onChange={(value) => {
                      setForwardId(value);
                      dirtyAddress();
                    }}
                  />
                </Form.Item>
                <Form.Item label="规则地址">
                  <Input
                    aria-label="规则地址"
                    readOnly
                    value={
                      activeRule
                        ? 'tcp://' + activeRule.address.replace(/^0\.0\.0\.0:/, '127.0.0.1:')
                        : matchingSavedRule
                        ? runtime?.appServerForwardAddress ?? ''
                        : ''
                    }
                  />
                </Form.Item>
                {(pairs.error || serverRules.error) && (
                  <Alert
                    type="warning"
                    content={pairs.error || serverRules.error}
                  />
                )}
              </>
            ) : initialMode !== 'none' ? (
              <Alert type="warning" content="保存后将解除 App Server 连接。" />
            ) : null}
            {addressError && <Alert type="error" content={addressError} />}
          </>
        )}
        {!runtime && executable && provider !== 'CODEX_APP_SERVER' && mode !== 'none' && (
          <Form.Item
            label="运行时本机目录"
            field="localDirectory"
            rules={[
              { required: true, message: '请填写授权目录' },
              { match: /^\//, message: '请输入运行时主机上的绝对路径' },
            ]}
          >
            <Input placeholder="与 Summer Client 授权的执行目录一致" maxLength={4096} />
          </Form.Item>
        )}
        {runtime && (
          <>
            <Form.Item
              label="运行时本机目录"
              field="localDirectory"
              rules={[
                {
                  required:
                    Boolean(mapping.repositoryId) ||
                    (executable && mode !== 'none' && Boolean(runtime.localDirectory)),
                  message: '已配置存储库或 App Server，请填写运行时本机目录',
                },
                {
                  match: /^(?:\/|[a-zA-Z]:[\\/]|\\\\)/,
                  message: '请输入运行时本机的绝对路径',
                },
              ]}
            >
              <Input
                aria-label="运行时本机目录"
                placeholder="填写运行时主机上的绝对路径"
                maxLength={4096}
                allowClear
                disabled={busy}
              />
            </Form.Item>
            <RepositoryFields
              runtime={runtime}
              value={mapping}
              busy={busy}
              onChange={(next) => {
                setMapping(next);
                onDirty();
              }}
            />
          </>
        )}
      </Form>
    </Modal>
  );
}
