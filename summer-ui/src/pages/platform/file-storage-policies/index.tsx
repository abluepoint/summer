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
type Configuration = {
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
  const operations = useInterfaceOperations(
    { kind: 'PLATFORM' },
    settings.map((policy) => policy.operation)
  );
  return (
    <Card title="文件存储策略" loading={!data && !error}>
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
