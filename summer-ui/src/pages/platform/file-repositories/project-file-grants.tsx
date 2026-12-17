import React, { useEffect, useState } from 'react';
import {
  Alert,
  Button,
  Form,
  Input,
  Modal,
  Select,
  Space,
  Table,
} from '@arco-design/web-react';
import { call } from '../../permissions/api';
import { base, useDirectory } from '../directory';

type Member = { username: string; access: 'READ' | 'WRITE' };
type Binding = {
  tenantId: string;
  runtimeId: string;
  projectId: string;
  version: number;
  members: Member[];
};
type Choice = { id: string; name: string; customerType?: 'PERSONAL' | 'ENTERPRISE' | 'FAMILY' };
type Options = { enterprises: Choice[]; runtimes: Choice[]; members: string[] };
const empty: Binding = {
  tenantId: '',
  runtimeId: '',
  projectId: '',
  version: 0,
  members: [],
};
const uuid = '[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}';

export default function ProjectFileGrants({
  repository,
  editable,
  onClose,
}: {
  repository: { id: string; name: string };
  editable: boolean;
  onClose: () => void;
}) {
  const path =
    '/file-repositories/' +
    encodeURIComponent(repository.id) +
    '/project-files';
  const { data, error, reload } = useDirectory<Binding[]>(path);
  const [editing, setEditing] = useState<Binding>();
  const [saving, setSaving] = useState(false);
  const [notice, setNotice] = useState('');
  const close = () => {
    if (!saving) onClose();
  };

  return (
    <Modal
      title={'项目文件授权 · ' + repository.name}
      visible
      style={{ width: 'min(880px, calc(100vw - 32px))' }}
      footer={null}
      onCancel={close}
      maskClosable={false}
    >
      <div role="status">{notice}</div>
      {editing ? (
        <GrantForm
          binding={editing}
          path={path}
          saving={saving}
          setSaving={setSaving}
          onCancel={() => setEditing(undefined)}
          onSaved={async () => {
            setEditing(undefined);
            setNotice('项目文件授权已保存');
            await reload();
          }}
        />
      ) : (
        <>
          {error && <Alert type="error" content={error} />}
          <Space style={{ marginBottom: 12 }}>
            <Button onClick={reload}>刷新授权</Button>
            {editable && (
              <Button
                type="primary"
                onClick={() => {
                  setNotice('');
                  setEditing(empty);
                }}
              >
                新增授权
              </Button>
            )}
          </Space>
          <Table
            data={data || []}
            rowKey={(row) => row.runtimeId + row.projectId}
            loading={!data && !error}
            scroll={{ x: 720 }}
            columns={[
              { title: '租户 ID', dataIndex: 'tenantId' },
              { title: '运行时 ID', dataIndex: 'runtimeId' },
              { title: '项目 ID', dataIndex: 'projectId' },
              { title: '授权成员', render: (_, row) => row.members.length },
              ...(editable
                ? [
                    {
                      title: '操作',
                      render: (_, row: Binding) => (
                        <Button
                          type="text"
                          onClick={() => {
                            setNotice('');
                            setEditing(row);
                          }}
                        >
                          编辑授权
                        </Button>
                      ),
                    },
                  ]
                : []),
            ]}
          />
        </>
      )}
    </Modal>
  );
}

function GrantForm({
  binding,
  path,
  saving,
  setSaving,
  onCancel,
  onSaved,
}: {
  binding: Binding;
  path: string;
  saving: boolean;
  setSaving: (saving: boolean) => void;
  onCancel: () => void;
  onSaved: () => Promise<void>;
}) {
  const existing = binding.version > 0;
  const [draft, setDraft] = useState(binding);
  const [failure, setFailure] = useState('');
  const [revision, retryOptions] = useState(0);
  const [catalog, setCatalog] =
    useState<{ tenantId: string; options?: Options; error?: string }>();
  const tenantId = draft.tenantId;
  const options =
    catalog?.tenantId === tenantId ? catalog.options : undefined;
  const optionError =
    catalog?.tenantId === tenantId ? catalog.error : undefined;

  useEffect(() => {
    let current = true;
    if (!tenantId) return;
    const query = '?tenantId=' + encodeURIComponent(tenantId);
    call<Options>(base, path + '/options' + query)
      .then((result) => {
        if (current) setCatalog({ tenantId, options: result });
      })
      .catch((e) => {
        if (current)
          setCatalog({
            tenantId,
            error: e.message || '无法读取运行时和成员',
          });
      });
    return () => {
      current = false;
    };
  }, [tenantId, path, revision]);

  const readers = draft.members
    .filter((member) => member.access === 'READ')
    .map((member) => member.username);
  const writers = draft.members
    .filter((member) => member.access === 'WRITE')
    .map((member) => member.username);
  const accounts = Array.from(
    new Set([...(options?.members || []), ...readers, ...writers])
  );

  function setMembers(usernames: string[], access: Member['access']) {
    setDraft((current) => ({
      ...current,
      members: [
        ...current.members.filter(
          (member) =>
            member.access !== access && !usernames.includes(member.username)
        ),
        ...usernames.map((username) => ({ username, access })),
      ],
    }));
  }

  async function save() {
    if (saving) return;
    if (!tenantId || !draft.runtimeId) {
      setFailure('请选择客户和运行时');
      return;
    }
    setSaving(true);
    setFailure('');
    const { version, members, ...input } = draft;
    try {
      await call<Binding>(base, path, 'PUT', {
        ...input,
        ...(members.length ? { members } : {}),
        expectedVersion: version,
      });
      await onSaved();
    } catch (e) {
      setFailure(e.message || '保存失败，请重试');
    } finally {
      setSaving(false);
    }
  }

  return (
    <Form layout="vertical" onSubmit={save} aria-label="项目文件授权表单">
      {existing ? (
        <p>
          项目 {draft.projectId} · 租户 {tenantId} · 运行时{' '}
          {draft.runtimeId}
        </p>
      ) : (
        <>
          <CustomerPicker
            path={path}
            value={tenantId}
            disabled={saving}
            onChange={(value) => {
              setCatalog(undefined);
              setDraft({
                ...empty,
                tenantId: value,
                projectId: draft.projectId,
              });
            }}
          />
          <Form.Item
            label={<span id="grant-runtime-label">运行时</span>}
            required
          >
            <Select
              aria-labelledby="grant-runtime-label"
              aria-required="true"
              value={draft.runtimeId || undefined}
              showSearch
              loading={Boolean(tenantId && !catalog)}
              disabled={!options || saving}
              options={options?.runtimes.map(({ name, id }) => ({
                label: name + ' · ' + id,
                value: id,
              }))}
              onChange={(runtimeId) => setDraft({ ...draft, runtimeId })}
            />
          </Form.Item>
          <Form.Item
            label={<span id="grant-project-label">项目 ID</span>}
            required
            extra="填写任务开发服务使用的项目 UUID"
          >
            <Input
              id="grant-project-id"
              name="projectId"
              aria-labelledby="grant-project-label"
              value={draft.projectId}
              required
              pattern={uuid}
              maxLength={36}
              disabled={saving}
              spellCheck={false}
              autoCapitalize="none"
              autoCorrect="off"
              onChange={(projectId) =>
                setDraft({ ...draft, projectId: projectId.toLowerCase() })
              }
            />
          </Form.Item>
        </>
      )}
      {optionError && (
        <Space>
          <Alert type="error" content={optionError} />
          <Button
            htmlType="button"
            onClick={() => {
              setCatalog(undefined);
              retryOptions(revision + 1);
            }}
          >
            重试
          </Button>
        </Space>
      )}
      <Form.Item label={<span id="grant-readers-label">只读成员</span>}>
        <Select
          aria-labelledby="grant-readers-label"
          mode="multiple"
          showSearch
          value={readers}
          options={accounts}
          disabled={!options || saving}
          onChange={(value) => setMembers(value, 'READ')}
        />
      </Form.Item>
      <Form.Item label={<span id="grant-writers-label">可读写成员</span>}>
        <Select
          aria-labelledby="grant-writers-label"
          mode="multiple"
          showSearch
          value={writers}
          options={accounts}
          disabled={!options || saving}
          onChange={(value) => setMembers(value, 'WRITE')}
        />
      </Form.Item>
      {existing && <p>清空成员后，此项目将拒绝文件访问，原有云端文件保留。</p>}
      {failure && (
        <div role="alert">
          <Alert type="error" content={failure} />
        </div>
      )}
      <Space>
        <Button htmlType="button" onClick={onCancel} disabled={saving}>
          取消
        </Button>
        <Button htmlType="submit" type="primary" loading={saving}>
          保存授权
        </Button>
      </Space>
    </Form>
  );
}

function CustomerPicker({
  path,
  value,
  disabled,
  onChange,
}: {
  path: string;
  value: string;
  disabled: boolean;
  onChange: (value: string) => void;
}) {
  const { data, error, reload } = useDirectory<Options>(path + '/options');
  return (
    <Form.Item label={<span id="grant-customer-label">客户</span>} required>
      <Select
        aria-labelledby="grant-customer-label"
        aria-required="true"
        value={value || undefined}
        loading={!data && !error}
        disabled={disabled}
        options={data?.enterprises
          .filter(({ customerType }) =>
            !customerType || customerType === 'PERSONAL' || customerType === 'ENTERPRISE'
          )
          .map(({ name, id, customerType }) => ({
            label: (customerType === 'PERSONAL' ? '个人客户' : '企业客户') + ' · ' + name + ' · ' + id,
            value: id,
          }))}
        showSearch
        onChange={onChange}
      />
      {error && (
        <Space>
          <Alert type="error" content={error} />
          <Button htmlType="button" onClick={reload}>
            重试
          </Button>
        </Space>
      )}
    </Form.Item>
  );
}
