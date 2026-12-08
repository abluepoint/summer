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
  Select,
  Space,
  Table,
  Tag,
  Typography,
} from '@arco-design/web-react';
import { useInterfaceOperations } from '@/auth/useInterfaceOperations';
import { RepositoryDirectory } from '../platform/FolderPicker';
import { useDirectory } from '../platform/directory';
import { readEnvelope, readFailure } from '@/pages/customer/contract.mjs';
import ActiveEnterprisePage, {
  EnterprisePageProps,
} from '../enterprise/ActiveEnterprisePage';

const providers = {
  CODEX_APP_SERVER: 'Codex App Server',
  CLAUDE_AGENT_SDK: 'Claude Agent SDK',
  OTHER: '其他',
};

const statuses = {
  ONLINE: { label: '在线', color: 'green' },
  OFFLINE: { label: '离线', color: 'orange' },
  WAITING: { label: '待接入', color: 'arcoblue' },
  DISABLED: { label: '已停用', color: 'gray' },
};

const actions = [
  'runtimeConnections.create',
  'runtimeConnections.status',
  'runtimeConnections.rotate',
];

const concurrencyRules = [
  {
    required: true,
    type: 'number' as const,
    validator: (value: number, callback: (error?: string) => void) =>
      callback(
        Number.isInteger(value) && value >= 1 && value <= 100
          ? undefined
          : '请输入 1 到 100 之间的整数'
      ),
  },
];

type Draft = {
  name: string;
  provider: keyof typeof providers;
  maxConcurrency: number;
};
type Runtime = Omit<Draft, 'maxConcurrency'> & {
  maxConcurrency?: number;
  id: string;
  enabled: boolean;
  status: keyof typeof statuses;
  lastSeenAt: string | null;
  checkInSeconds: number;
  maintenance?: boolean;
  repositoryId?: string | null;
  repositoryDirectory?: string | null;
  localDirectory?: string | null;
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
    throw readFailure(error.response?.data, error.response?.status || 0);
  }
}

const checkInUrl = (id: string) =>
  window.location.origin +
  '/api/v1/public/runtime-connections/' +
  encodeURIComponent(id) +
  '/check-in';
const lastSeen = (value: string | null) =>
  value ? new Date(value).toLocaleString() : '尚未报到';
const tag = (status: Runtime['status']) => (
  <Tag color={statuses[status].color}>{statuses[status].label}</Tag>
);
const drawerDialog = { role: 'dialog', 'aria-modal': true } as const;
const failure = (error: unknown) => {
  const detail = error as ReturnType<typeof readFailure>;
  if (
    detail?.status === 400 &&
    detail.violations?.some(
      (v) => v?.field === 'maxConcurrency' && v.message === 'is not allowed'
    )
  ) {
    return '当前服务端仅支持并发数 1，升级后可设置其他数值。';
  }
  return detail?.message || '连接操作失败，请重试。';
};

export default function AgentManagementPage() {
  return <ActiveEnterprisePage page={RuntimeList} />;
}

function RuntimeList({ enterprise, onBusy, onDirty }: EnterprisePageProps) {
  const base =
    '/api/v1/enterprises/' +
    encodeURIComponent(enterprise) +
    '/runtime-connections';
  const allowed = useInterfaceOperations(
    { kind: 'ENTERPRISE', id: enterprise },
    actions
  );
  // Older servers can still authorize configuration edits before deletion is installed.
  const deletion = useInterfaceOperations(
    { kind: 'ENTERPRISE', id: enterprise },
    ['runtimeConnections.delete']
  );
  const [rows, setRows] = useState<Runtime[]>([]);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const busyRef = useRef(false);
  const [listError, setListError] = useState<string>();
  const [editorError, setEditorError] = useState<string>();
  const [creating, setCreating] = useState(false);
  const [editing, setEditing] = useState<Runtime>();
  const [selectedId, setSelectedId] = useState<string>();
  const [credential, setCredential] = useState<Credential>();
  const [form] = Form.useForm<Draft>();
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
    showError: (message: string) => void = Message.error
  ) {
    if (busyRef.current) return;
    busyRef.current = true;
    setBusy(true);
    onBusy(true);
    try {
      await action();
      await load();
    } catch (error) {
      showError(failure(error));
    } finally {
      busyRef.current = false;
      setBusy(false);
      onBusy(false);
    }
  }

  const create = async () => {
    const values = await form.validate().catch(() => null);
    if (!values) return;
    await run(async () => {
      const created = await request<Credential>(() =>
        axios.post(base, {
          ...values,
          name: values.name.trim(),
          maxConcurrency:
            values.maxConcurrency === 1 ? undefined : values.maxConcurrency,
        })
      );
      closeEditor();
      setCredential(created);
    }, setEditorError);
  };

  const toggle = (runtime: Runtime) => {
    const enabled = !runtime.enabled;
    const label = enabled ? '启用连接' : '停用连接';
    Modal.confirm({
      title: label,
      content: enabled
        ? '启用后，运行时可使用当前凭据重新报到。'
        : '停用后，Summer 将拒绝该运行时的报到。',
      okText: label,
      cancelText: '取消',
      focusLock: true,
      onOk: () =>
        run(async () => {
          await request<Runtime>(() =>
            axios.patch(base + '/' + runtime.id, { enabled })
          );
          Message.success(enabled ? '连接已启用' : '连接已停用');
        }),
    });
  };

  const toggleMaintenance = (runtime: Runtime) => {
    const maintenance = !runtime.maintenance;
    const label = maintenance ? '进入维护模式' : '退出维护模式';
    Modal.confirm({
      title: label,
      content: maintenance
        ? '维护期间暂停接收新任务，报到及已开始的任务可继续。'
        : '退出后，启用且在线的运行时可继续接收任务。',
      okText: label,
      cancelText: '取消',
      focusLock: true,
      onOk: () =>
        run(async () => {
          await request<Runtime>(() =>
            axios.patch(base + '/' + runtime.id, { maintenance })
          );
          Message.success(maintenance ? '已进入维护模式' : '已退出维护模式');
        }),
    });
  };

  const closeSettings = () => {
    setEditing(undefined);
    onDirty(false);
  };

  const remove = (runtime: Runtime) =>
    Modal.confirm({
      title: '删除运行时',
      content: `确定删除「${runtime.name}」？接入凭据将失效，目录映射和该运行时的项目文件授权将一并移除。存储库和本机文件会保留。`,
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
      content: '更新后原凭据立即失效。运行时需改用新凭据重新报到。',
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

  const canCreate = allowed['runtimeConnections.create'];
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
                form.resetFields();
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
        scroll={{ x: 730 }}
        noDataElement={listError ? undefined : '暂无运行时'}
        columns={[
          { title: '名称', dataIndex: 'name' },
          {
            title: '运行时类型',
            render: (_, row) => providers[row.provider] || row.provider,
          },
          {
            title: '连接状态',
            render: (_, row) => (
              <Space>
                {tag(row.status)}
                {row.maintenance && <Tag color="orange">维护中</Tag>}
              </Space>
            ),
          },
          { title: '最大并发数', render: (_, row) => row.maxConcurrency ?? 1 },
          { title: '最近报到', render: (_, row) => lastSeen(row.lastSeenAt) },
          {
            title: '操作',
            render: (_, row) => (
              <Space>
                <Button type="text" onClick={() => setSelectedId(row.id)}>
                  管理连接
                </Button>
                {deletion['runtimeConnections.delete'] && (
                  <Button
                    type="text"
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

      <Modal
        title="添加运行时"
        visible={creating}
        okText="添加"
        cancelText="取消"
        onOk={create}
        onCancel={() => !busyRef.current && closeEditor()}
        confirmLoading={busy}
        maskClosable={false}
        focusLock
        autoFocus
      >
        {editorError && (
          <Alert
            type="error"
            content={editorError}
            style={{ marginBottom: 16 }}
          />
        )}
        <Form
          form={form}
          layout="vertical"
          initialValues={{ maxConcurrency: 1 }}
          onValuesChange={() => onDirty(true)}
        >
          <Form.Item
            label="名称"
            field="name"
            rules={[{ required: true, match: /\S/, message: '请输入名称' }]}
          >
            <Input maxLength={120} />
          </Form.Item>
          <Form.Item
            label="运行时类型"
            field="provider"
            rules={[{ required: true, message: '请选择运行时类型' }]}
          >
            <Select
              aria-label="运行时类型"
              placeholder="选择类型"
              options={Object.entries(providers).map(([value, label]) => ({
                value,
                label,
              }))}
            />
          </Form.Item>
          <MaxConcurrencyField
            disabled={busy}
            supported={
              rows.length === 0 ||
              rows.some((row) => row.maxConcurrency != null)
            }
          />
        </Form>
      </Modal>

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
            <Typography.Title heading={5}>{selected.name}</Typography.Title>
            <Descriptions
              column={1}
              layout="inline-vertical"
              data={[
                { label: '运行时类型', value: providers[selected.provider] },
                { label: '连接状态', value: tag(selected.status) },
                {
                  label: '维护模式',
                  value: selected.maintenance ? '维护中' : '正常',
                },
                { label: '最大并发数', value: selected.maxConcurrency ?? 1 },
                { label: '最近报到', value: lastSeen(selected.lastSeenAt) },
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
                  value: selected.repositoryId
                    ? '/' + (selected.repositoryDirectory || '')
                    : '未配置',
                },
                {
                  label: '接入地址',
                  value: (
                    <Typography.Text copyable>
                      {checkInUrl(selected.id)}
                    </Typography.Text>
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
                  <Button
                    disabled={busy}
                    onClick={() => toggleMaintenance(selected)}
                  >
                    {selected.maintenance ? '退出维护模式' : '进入维护模式'}
                  </Button>
                </>
              )}
              {allowed['runtimeConnections.status'] && (
                <Button disabled={busy} onClick={() => toggle(selected)}>
                  {selected.enabled ? '停用连接' : '启用连接'}
                </Button>
              )}
              {allowed['runtimeConnections.rotate'] && (
                <Button disabled={busy} onClick={() => rotate(selected)}>
                  更新接入凭据
                </Button>
              )}
              {deletion['runtimeConnections.delete'] && (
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
        <RuntimeSettings
          runtime={editing}
          busy={busy}
          error={editorError}
          onDirty={() => onDirty(true)}
          onClose={closeSettings}
          onSave={(patch) =>
            run(async () => {
              await request<Runtime>(() =>
                axios.patch(base + '/' + editing.id, patch)
              );
              setSelectedId(editing.id);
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
                  label: '接入地址',
                  value: (
                    <Typography.Text copyable>
                      {checkInUrl(credential.runtime.id)}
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
            <Typography.Paragraph>
              运行时每 {credential.runtime.checkInSeconds} 秒向接入地址发送一次
              POST 请求， 在 Authorization 请求头中使用 Bearer
              凭据。首次成功报到后，状态变为在线。
            </Typography.Paragraph>
            <Button type="primary" onClick={() => setCredential(undefined)}>
              完成
            </Button>
          </>
        )}
      </Modal>
    </Card>
  );
}

function MaxConcurrencyField({
  disabled,
  supported,
}: {
  disabled: boolean;
  supported: boolean;
}) {
  return (
    <Form.Item
      label="最大并发数"
      field="maxConcurrency"
      extra={
        supported
          ? '允许同时执行的任务数，取值 1–100'
          : '当前服务端仅支持并发数 1，升级后可调整。'
      }
      rules={concurrencyRules}
    >
      <InputNumber
        min={1}
        max={100}
        step={1}
        disabled={disabled || !supported}
      />
    </Form.Item>
  );
}

type SettingsPatch = {
  name: string;
  maxConcurrency?: number;
  repositoryId?: string;
  repositoryDirectory?: string;
  localDirectory?: string;
  clearDirectoryMapping?: boolean;
  clearLocalDirectory?: boolean;
};

function RuntimeSettings({
  runtime,
  busy,
  error,
  onDirty,
  onClose,
  onSave,
}: {
  runtime: Runtime;
  busy: boolean;
  error?: string;
  onDirty: () => void;
  onClose: () => void;
  onSave: (patch: SettingsPatch) => Promise<void>;
}) {
  const [name, setName] = useState(runtime.name);
  const [repositoryId, setRepositoryId] = useState(runtime.repositoryId || '');
  const [folder, setFolder] = useState(runtime.repositoryDirectory || '');
  const initialLocalDirectory = runtime.localDirectory || '';
  const [form] =
    Form.useForm<{ localDirectory: string; maxConcurrency: number }>();
  const localDirectory =
    Form.useWatch('localDirectory', form) ?? initialLocalDirectory;
  const repositories =
    useDirectory<{ id: string; name: string }[]>('/file-repositories');
  const mappingChanged =
    repositoryId !== (runtime.repositoryId || '') ||
    folder !== (runtime.repositoryDirectory || '');
  const validDirectory = localDirectory
    ? /^(?:\/|[A-Za-z]:[/\\]|\\\\)/.test(localDirectory)
    : !repositoryId;
  const save = async () => {
    if (busy || !name.trim() || !validDirectory) return;
    const values = await form.validate(['maxConcurrency']).catch(() => null);
    if (!values) return;
    const patch: SettingsPatch = { name: name.trim() };
    if (values.maxConcurrency !== (runtime.maxConcurrency ?? 1)) {
      patch.maxConcurrency = values.maxConcurrency;
    }
    if (mappingChanged) {
      if (repositoryId) {
        patch.repositoryId = repositoryId;
        patch.repositoryDirectory = folder;
      } else patch.clearDirectoryMapping = true;
    }
    if (localDirectory !== initialLocalDirectory) {
      if (localDirectory) patch.localDirectory = localDirectory;
      else patch.clearLocalDirectory = true;
    }
    return onSave(patch);
  };

  return (
    <Modal
      title="编辑运行时配置"
      visible
      okText="保存"
      cancelText="取消"
      confirmLoading={busy}
      okButtonProps={{
        disabled: !name.trim() || !validDirectory,
      }}
      maskClosable={false}
      focusLock
      autoFocus
      onOk={save}
      onCancel={() => !busy && onClose()}
    >
      {error && <Alert type="error" content={error} />}
      <Form
        form={form}
        layout="vertical"
        initialValues={{
          localDirectory: initialLocalDirectory,
          maxConcurrency: runtime.maxConcurrency ?? 1,
        }}
        onValuesChange={(changed) => {
          if ('maxConcurrency' in changed) onDirty();
        }}
      >
        <Form.Item label="运行时名称" required>
          <Input
            aria-label="运行时名称"
            value={name}
            maxLength={120}
            disabled={busy}
            onChange={(value) => {
              setName(value);
              onDirty();
            }}
          />
        </Form.Item>
        <MaxConcurrencyField
          disabled={busy}
          supported={runtime.maxConcurrency != null}
        />
        <Form.Item label="文件存储库">
          <Select
            aria-label="文件存储库"
            placeholder="选择已有的文件存储库"
            allowClear
            disabled={busy || Boolean(repositories.error)}
            loading={!repositories.data && !repositories.error}
            value={repositoryId || undefined}
            options={(repositories.data || []).map(({ id, name: label }) => ({
              value: id,
              label,
            }))}
            onChange={(value) => {
              setRepositoryId(value || '');
              setFolder('');
              onDirty();
            }}
          />
          {repositories.error && (
            <Alert type="warning" content={repositories.error} />
          )}
        </Form.Item>
        {repositoryId && (
          <Form.Item label="存储库内目录">
            <RepositoryDirectory
              repositoryId={repositoryId}
              folder={folder}
              disabled={busy}
              onChange={(value) => {
                setFolder(value);
                onDirty();
              }}
            />
          </Form.Item>
        )}
        <Form.Item
          label="运行时本机目录"
          field="localDirectory"
          required={Boolean(repositoryId)}
        >
          <Input
            placeholder="例如 /srv/summer/projects 或 D:\Projects"
            maxLength={4096}
            required={Boolean(repositoryId)}
            disabled={busy}
            onChange={onDirty}
          />
        </Form.Item>
      </Form>
    </Modal>
  );
}
