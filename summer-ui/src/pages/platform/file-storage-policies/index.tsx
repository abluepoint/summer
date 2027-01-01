import React, { useCallback, useEffect, useRef, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Form,
  Message,
  Space,
  Table,
  Tag,
} from '@arco-design/web-react';
import { useInterfaceOperations } from '@/auth/useInterfaceOperations';
import { call } from '@/pages/permissions/api';
import { base, useDirectory } from '../directory';
import './style.less';

const path = '/file-storage-policies';
type Policy = { repositoryId: string | null; folder: string; revision: number };
type AttachmentPolicy = Policy & {
  pluginId: string;
  category: string;
  pendingMinutes: number;
  retentionDays: number;
};
type Configuration = {
  pluginAttachments?: AttachmentPolicy[];
  avatar: Policy;
  identityDocument: Policy;
  applicationIcon: Policy;
  systemLogo?: Policy;
  mailTemplateImages?: Policy;
  repositories: { id: string; name: string }[];
};
const settings = [
  {
    key: 'avatar',
    title: '个人用户头像',
    hint: '后续上传的头像将存入所选位置。',
    endpoint: '/avatar',
    operation: 'fileStoragePolicies.saveAvatar',
  },
  {
    key: 'identityDocument',
    title: '实名身份证',
    hint: '实名认证提交的人像面和国徽面将存入所选位置。',
    endpoint: '/identity-document',
    operation: 'fileStoragePolicies.saveIdentityDocument',
  },
  {
    key: 'applicationIcon',
    title: '应用图标',
    hint: '后续上传的应用图标将存入所选位置。',
    endpoint: '/application-icon',
    operation: 'fileStoragePolicies.saveApplicationIcon',
  },
  {
    key: 'systemLogo',
    title: '系统 Logo',
    hint: '下次上传系统 Logo 时使用所选位置。当前 Logo 仍从原位置读取。',
    endpoint: '/system-logo',
    operation: 'fileStoragePolicies.saveSystemLogo',
  },
  {
    key: 'mailTemplateImages',
    title: '邮件模板图片',
    hint: '保存邮件模板时，新图片将存入所选位置。已有图片继续从原位置读取。',
    endpoint: '/mail-template-images',
    operation: 'fileStoragePolicies.saveMailTemplateImages',
  },
] as const;
type Settings = typeof settings[number];
type NativeDialog = HTMLDialogElement & {
  showModal(): void;
  close(): void;
};

export default function FileStoragePolicies() {
  const { data, error, reload } = useDirectory<Configuration>(path);
  const [editing, setEditing] = useState<Settings>();
  const closeEditor = useCallback(() => setEditing(undefined), []);
  const { actions: operations, pending: checking } = useInterfaceOperations(
    { kind: 'PLATFORM' },
    [
      ...settings.map((policy) => policy.operation),
      'fileStoragePolicies.savePluginAttachments',
      'fileStoragePolicies.removePluginAttachments',
    ]
  );
  return (
    <Card title="文件存储策略" loading={checking || (!data && !error)}>
      {error && (
        <Alert
          type="error"
          content={error}
          action={<Button onClick={reload}>重试</Button>}
        />
      )}
      {data && (
        <>
          <div
            className="file-storage-policy-table"
            role="region"
            aria-label="文件存储策略列表"
            tabIndex={0}
          >
            <Table
              rowKey="key"
              pagination={false}
              data={settings.filter((setting) => data[setting.key]).map((setting) => ({
                ...setting,
                ...data[setting.key],
              }))}
              columns={[
                { title: '用途', dataIndex: 'title', width: 138 },
                {
                  title: '文件存储库',
                  render: (_, row) =>
                    data.repositories.find(({ id }) => id === row.repositoryId)
                      ?.name ||
                    row.repositoryId ||
                    '—',
                },
                {
                  title: '文件夹',
                  render: (_, row) =>
                    row.repositoryId
                      ? row.folder
                        ? '/' + row.folder
                        : '根目录 /'
                      : '—',
                },
                {
                  title: '配置状态',
                  width: 108,
                  render: (_, row) =>
                    row.repositoryId ? (
                      <Tag color="green">已配置</Tag>
                    ) : (
                      <Tag>未配置</Tag>
                    ),
                },
                {
                  title: '操作',
                  width: 84,
                  render: (_, row) =>
                    operations[row.operation] ? (
                      <Button
                        type="text"
                        size="small"
                        aria-label={`${row.repositoryId ? '修改' : '配置'}${
                          row.title
                        }`}
                        onClick={() => setEditing(row)}
                      >
                        {row.repositoryId ? '修改' : '配置'}
                      </Button>
                    ) : (
                      '—'
                    ),
                },
              ]}
            />
          </div>
          {data.pluginAttachments && (
            <AttachmentPolicies
              data={data}
              save={operations['fileStoragePolicies.savePluginAttachments'] === true}
              remove={operations['fileStoragePolicies.removePluginAttachments'] === true}
              reload={reload}
            />
          )}
          {editing && (
            <PolicyForm
              setting={editing}
              initial={data[editing.key]}
              repositories={data.repositories}
              close={closeEditor}
              reload={reload}
            />
          )}
        </>
      )}
    </Card>
  );
}

function PolicyForm({
  setting,
  initial,
  repositories,
  close,
  reload,
}: {
  setting: Settings;
  initial: Policy;
  repositories: Configuration['repositories'];
  close: () => void;
  reload: () => Promise<void>;
}) {
  const dialog = useRef<NativeDialog>(null);
  const [repositoryId, setRepository] = useState(initial.repositoryId);
  const [folder, setFolder] = useState(initial.folder);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const [conflict, setConflict] = useState(false);
  const titleId = `${setting.key}-policy-title`;
  const hintId = `${setting.key}-policy-hint`;
  const repositoryLabel = `${setting.key}-repository-label`;
  useEffect(() => {
    const element = dialog.current;
    function onClose() {
      if (!element.hasAttribute('open')) close();
    }
    element.addEventListener('close', onClose);
    element.showModal();
    return () => {
      element.removeEventListener('close', onClose);
      element.close();
    };
  }, [close]);
  useEffect(() => {
    if (!saving) return;
    const element = dialog.current;
    const preventCancel = (event: Event) => event.preventDefault();
    element.addEventListener('cancel', preventCancel);
    return () => element.removeEventListener('cancel', preventCancel);
  }, [saving]);

  async function save() {
    if (saving) return;
    setError('');
    setConflict(false);
    if (!repositoryId) {
      setError('请选择文件存储库');
      return;
    }
    setSaving(true);
    try {
      await call<Policy>(base, path + setting.endpoint, 'PUT', {
        repositoryId,
        folder,
        revision: initial.revision,
      });
      Message.success('存储策略已保存');
      dialog.current?.close();
      void reload();
    } catch (failure) {
      setError(failure.message);
      setConflict(failure.status === 409);
    } finally {
      setSaving(false);
    }
  }

  return (
    <dialog
      ref={dialog}
      className="file-storage-policy-dialog"
      aria-labelledby={titleId}
      aria-describedby={hintId}
    >
      <h1 id={titleId}>配置{setting.title}</h1>
      <p id={hintId}>{setting.hint}</p>
      <Form layout="vertical" onSubmit={save}>
        {repositories.length === 0 && (
          <Alert content="请先在「文件存储库」中登记存储库。" />
        )}
        <Form.Item
          label={<span id={repositoryLabel}>文件存储库</span>}
          required
        >
          <select
            aria-labelledby={repositoryLabel}
            required
            aria-invalid={!!error && !repositoryId}
            aria-describedby={hintId}
            value={repositoryId || ''}
            disabled={saving || !repositories.length}
            onChange={(event) => {
              setRepository(event.currentTarget.value);
              setFolder('');
              setError('');
            }}
          >
            <option value="" disabled>
              选择文件存储库
            </option>
            {repositories.map(({ id, name }) => (
              <option key={id} value={id}>
                {name}
              </option>
            ))}
          </select>
        </Form.Item>
        <Form.Item label="文件夹">
          {repositoryId ? (
            <Space direction="vertical" style={{ width: '100%' }}>
              <Space wrap>
                <span style={{ overflowWrap: 'anywhere' }}>
                  {folder ? '/' + folder : '根目录 /'}
                </span>
                {folder && (
                  <Button
                    disabled={saving}
                    onClick={() => {
                      setFolder(folder.split('/').slice(0, -1).join('/'));
                      setError('');
                    }}
                  >
                    上一级
                  </Button>
                )}
              </Space>
              <Subfolders
                repositoryId={repositoryId}
                folder={folder}
                disabled={saving}
                onOpen={(name) => {
                  setFolder(folder ? folder + '/' + name : name);
                  setError('');
                }}
              />
            </Space>
          ) : (
            <span>请选择存储库</span>
          )}
        </Form.Item>
        {error && <p role="alert">{error}</p>}
        <Space wrap>
          <Button disabled={saving} onClick={() => dialog.current?.close()}>
            取消
          </Button>
          {conflict && (
            <Button
              onClick={() => {
                dialog.current?.close();
                void reload();
              }}
            >
              重新加载
            </Button>
          )}
          <Button
            type="primary"
            htmlType="submit"
            disabled={!repositories.length}
            loading={saving}
          >
            保存
          </Button>
        </Space>
      </Form>
    </dialog>
  );
}

function Subfolders({
  repositoryId,
  folder,
  disabled,
  onOpen,
}: {
  repositoryId: string;
  folder: string;
  disabled: boolean;
  onOpen: (name: string) => void;
}) {
  const { data, error, reload } = useDirectory<string[]>(
    path +
      '/repositories/' +
      encodeURIComponent(repositoryId) +
      '/folders' +
      (folder ? '?' + new URLSearchParams({ folder }) : '')
  );
  if (error) {
    return (
      <Alert
        type="error"
        content={error}
        action={<Button onClick={reload}>重试</Button>}
      />
    );
  }
  return (
    <select
      aria-label="进入子文件夹"
      value=""
      disabled={disabled || !data?.length}
      onChange={(event) => onOpen(event.currentTarget.value)}
    >
      <option value="" disabled>
        {!data
          ? '正在加载文件夹'
          : data.length
          ? '进入子文件夹'
          : '没有子文件夹'}
      </option>
      {(data || []).map((name) => (
        <option key={name} value={name}>
          {name}
        </option>
      ))}
    </select>
  );
}

const attachmentPath = path + '/plugin-attachments';

function AttachmentPolicies({ data, save, remove, reload }: {
  data: Configuration;
  save: boolean;
  remove: boolean;
  reload: () => Promise<void>;
}) {
  const [editing, edit] = useState<{ item?: AttachmentPolicy; deleting?: boolean }>();
  const close = useCallback(() => edit(undefined), []);
  return (
    <section className="plugin-file-policies" aria-label="插件附件">
      <header>
        <h2>插件附件</h2>
        {save && <Button onClick={() => edit({})}>新增附件策略</Button>}
      </header>
      {!data.pluginAttachments.length ? (
        <p>暂无附件策略。未配置的插件和文件分类不可上传附件。</p>
      ) : (
        <div className="file-storage-policy-table" tabIndex={0}>
          <Table
            pagination={false}
            rowKey={(row) => row.pluginId + '/' + row.category}
            data={data.pluginAttachments}
            columns={[
              { title: '插件 ID', dataIndex: 'pluginId' },
              { title: '文件分类', dataIndex: 'category' },
              {
                title: '存储位置',
                render: (_, item) =>
                  (data.repositories.find(r => r.id === item.repositoryId)?.name || '不可用') +
                  '/' + item.folder,
              },
              { title: '未关联', render: (_, item) => item.pendingMinutes + ' 分钟' },
              { title: '关联后', render: (_, item) => item.retentionDays + ' 天' },
              {
                title: '操作', width: 145,
                render: (_, item) => (
                  <Space>
                    {save && <Button type="text" size="small" onClick={() => edit({ item })}>修改</Button>}
                    {remove && <Button type="text" status="danger" size="small" onClick={() => edit({ item, deleting: true })}>移除</Button>}
                    {!save && !remove && '—'}
                  </Space>
                ),
              },
            ]}
          />
        </div>
      )}
      {editing && (
        <AttachmentForm {...editing} data={data} reload={reload} close={close} />
      )}
    </section>
  );
}

function AttachmentForm({ data, item, deleting, reload, close }: {
  data: Configuration;
  item?: AttachmentPolicy;
  deleting?: boolean;
  reload: () => Promise<void>;
  close: () => void;
}) {
  const dialog = useRef<NativeDialog>(null);
  const [repository, setRepository] = useState(item?.repositoryId || '');
  const [folder, setFolder] = useState(item?.folder || '');
  const [error, setError] = useState('');
  const [saving, setSaving] = useState(false);
  const sending = useRef(false);
  useEffect(() => {
    const element = dialog.current;
    const cancel = (e: Event) => { if (sending.current) e.preventDefault(); };
    element.addEventListener('cancel', cancel);
    element.addEventListener('close', close);
    element.showModal();
    return () => {
      element.removeEventListener('cancel', cancel);
      element.removeEventListener('close', close);
      element.close();
    };
  }, [close]);

  const submit = async (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (sending.current) return;
    const values = new FormData(event.currentTarget);
    setError('');
    setSaving(true);
    sending.current = true;
    try {
      if (deleting) {
        const query = new URLSearchParams({
          pluginId: item.pluginId, category: item.category, revision: String(item.revision),
        });
        await call(base, attachmentPath + '?' + query, 'DELETE');
      } else {
        await call(base, attachmentPath, 'PUT', {
          pluginId: values.get('pluginId'), category: values.get('category'),
          pendingMinutes: Number(values.get('pendingMinutes')),
          retentionDays: Number(values.get('retentionDays')),
          repositoryId: repository, folder, revision: item?.revision || 0,
        });
      }
      Message.success(deleting ? '附件策略已移除' : '附件策略已保存');
      close();
      void reload();
    } catch (failure) {
      setError(failure.message || '操作失败，请重新加载策略后再试。');
      sending.current = false;
      setSaving(false);
    }
  };

  return (
    <dialog ref={dialog} className="file-storage-policy-dialog" aria-labelledby="plugin-file-title">
      <h1 id="plugin-file-title">{deleting ? '移除' : item ? '修改' : '新增'}附件策略</h1>
      <form className="plugin-file-settings" onSubmit={submit}>
        {deleting ? (
          <p>移除 {item.pluginId} 的 {item.category} 策略后，该分类将不能上传附件。</p>
        ) : (
          <>
            <p>存储位置和保留期限只用于新上传。未关联文件和已关联附件到期后会被清理。</p>
            <label>插件 ID
              <input name="pluginId" required pattern="[a-z][a-z0-9\-]{2,119}" readOnly={!!item} defaultValue={item?.pluginId} />
            </label>
            <label>文件分类
              <input name="category" required pattern="[a-z][a-z0-9\-]{1,63}" readOnly={!!item} defaultValue={item?.category} />
            </label>
            <label>文件存储库
              <select required value={repository} onChange={e => {setRepository(e.currentTarget.value); setFolder('');}}>
                <option value="" disabled>选择文件存储库</option>
                {data.repositories.map(r => <option key={r.id} value={r.id}>{r.name}</option>)}
              </select>
            </label>
            {repository && (
              <div>
                <Space>
                  <span>文件夹 {folder ? '/' + folder : '根目录 /'}</span>
                  {folder && <Button htmlType="button" onClick={() => setFolder(folder.split('/').slice(0,-1).join('/'))}>上一级</Button>}
                </Space>
                <Subfolders repositoryId={repository} folder={folder} disabled={saving}
                  onOpen={name => setFolder(folder ? folder + '/' + name : name)} />
              </div>
            )}
            <label>未关联保留时间（分钟）
              <input type="number" name="pendingMinutes" required min="1" max="1440" defaultValue={item?.pendingMinutes} />
            </label>
            <label>关联后保留时间（天）
              <input type="number" name="retentionDays" required min="1" max="3650" defaultValue={item?.retentionDays} />
            </label>
          </>
        )}
        {error && <p role="alert">{error}</p>}
        <Space>
          <Button htmlType="button" disabled={saving} onClick={close}>取消</Button>
          <Button type="primary" status={deleting ? 'danger' : 'default'} loading={saving} htmlType="submit">
            {deleting ? '确认移除' : '保存'}
          </Button>
        </Space>
      </form>
    </dialog>
  );
}
