import AppLoading from '@/components/AppLoading';
import React, { useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Form,
  Input,
  Message,
  Modal,
  Space,
  Spin,
  Table,
  Tag,
} from '@arco-design/web-react';
import { useInterfaceOperations } from '@/auth/useInterfaceOperations';
import { call } from '../../permissions/api';
import { getAuthenticatedUser } from '@/auth/oidc';
import { PersonPicker, useDirectory } from '../directory';
import '../enterprise-information/style.less';

const base = '/api/v1/platform/family-information';
const labels = { OWNER: '所有者', ADMIN: '管理员', MEMBER: '普通成员' };
type Member = {
  username: string;
  person: {
    id: string;
    name: string;
    role: keyof typeof labels;
    active: boolean;
  };
};
type Row = {
  tenantId: string;
  name: string;
  owner: string;
  ownerName: string;
  ownerActive: boolean;
  status: 'ACTIVE' | 'DISABLED';
  memberCount: number;
  version: number;
  createdAt: string;
};
type Edit =
  | { mode: 'create' }
  | { mode: 'edit' | 'status' | 'members'; row: Row };

function Editor({
  edit,
  canChangeOwner,
  close,
  saved,
}: {
  edit: Edit;
  canChangeOwner: boolean;
  close: () => void;
  saved: () => Promise<void>;
}) {
  const row = edit.mode === 'create' ? undefined : edit.row;
  const path = row ? '/' + encodeURIComponent(row.tenantId) : '';
  const [name, setName] = useState(row?.name || '');
  const [owner, setOwner] = useState('');
  const [target, setTarget] = useState<Member>();
  const [key] = useState(() =>
    crypto.getRandomValues(new Uint32Array(4)).join('-')
  );
  const [saving, setSaving] = useState(false);
  const [failure, setFailure] = useState('');
  const { data, error } = useDirectory<Member[]>(
    edit.mode === 'members' ? path + '/members' : '',
    base
  );
  const toggle = row?.status === 'ACTIVE' ? '停用' : '启用';
  const title = {
    create: '新增家庭',
    edit: '编辑家庭',
    status: toggle + '家庭',
    members: '家庭成员与所有者',
  }[edit.mode];

  async function submit() {
    if (saving) return;
    setSaving(true);
    setFailure('');
    try {
      if (!row) {
        await call(
          base,
          '',
          'POST',
          { name: name.trim(), owner },
          undefined,
          key
        );
      } else if (target) {
        await call(base, path + '/owner', 'PUT', {
          version: row.version,
          memberId: target.person.id,
        });
      } else {
        const status =
          edit.mode === 'status'
            ? row.status === 'ACTIVE'
              ? 'DISABLED'
              : 'ACTIVE'
            : row.status;
        await call(base, path, 'PUT', {
          name: name.trim(),
          status,
          version: row.version,
        });
      }
      Message.success(target ? '家庭所有者已更换' : '家庭信息已保存');
      await saved();
    } catch (e) {
      setFailure(e.message || '保存失败，请重试');
    } finally {
      setSaving(false);
    }
  }

  const browsing = edit.mode === 'members' && !target;
  return (
    <Modal
      visible
      title={target ? '更换家庭所有者' : title}
      maskClosable={false}
      closable={!saving}
      confirmLoading={saving}
      style={{ width: browsing ? 'min(720px,94vw)' : 'min(460px,94vw)' }}
      okText={
        target ? '确认更换' : edit.mode === 'status' ? '确认' + toggle : '保存'
      }
      okButtonProps={{
        disabled: !name.trim() || (!row && !owner),
        status:
          target || (edit.mode === 'status' && row?.status === 'ACTIVE')
            ? 'danger'
            : undefined,
      }}
      footer={browsing ? null : undefined}
      onCancel={() => {
        if (!saving) {
          setFailure('');
          if (target) setTarget(undefined);
          else close();
        }
      }}
      onOk={submit}
    >
      {failure && (
        <Alert type="error" content={failure} style={{ marginBottom: 12 }} />
      )}
      {target ? (
        <p>
          将「{row.name}」的所有者从 {row.owner} 更换为 {target.username}
          ？原所有者将转为普通成员，待处理的移交及原所有者的邀请会撤销。
        </p>
      ) : browsing ? (
        <>
          <strong>{row.name}</strong>
          {error ? (
            <Alert type="error" content={error} />
          ) : !data ? (
            <Spin />
          ) : (
            <Table
              rowKey="username"
              data={data}
              pagination={{ pageSize: 8 }}
              scroll={{ x: 540 }}
              columns={[
                { title: '账号', dataIndex: 'username' },
                { title: '家庭昵称', render: (_, m) => m.person.name },
                { title: '身份', render: (_, m) => labels[m.person.role] },
                {
                  title: '账号状态',
                  render: (_, m) => (m.person.active ? '启用' : '停用'),
                },
                {
                  title: '操作',
                  render: (_, m) =>
                    m.person.role === 'OWNER' ? (
                      '当前所有者'
                    ) : canChangeOwner && m.person.active ? (
                      <Button
                        type="text"
                        size="small"
                        onClick={() => setTarget(m)}
                      >
                        设为所有者
                      </Button>
                    ) : (
                      '—'
                    ),
                },
              ]}
            />
          )}
        </>
      ) : edit.mode === 'status' ? (
        <p>
          {toggle}「{row.name}」后，家庭成员将
          {row.status === 'ACTIVE' ? '暂停' : '恢复'}
          访问该家庭，原有成员和授权保留。
        </p>
      ) : (
        <Form layout="vertical">
          <Form.Item label="家庭名称" required>
            <Input
              aria-label="家庭名称"
              maxLength={80}
              value={name}
              onChange={setName}
              disabled={saving}
            />
          </Form.Item>
          <Form.Item label="家庭所有者" required={!row}>
            {row ? (
              row.owner
            ) : (
              <PersonPicker
                apiBase={base}
                path="/candidates"
                value={owner}
                onChange={setOwner}
              />
            )}
          </Form.Item>
        </Form>
      )}
    </Modal>
  );
}

export default function PlatformFamilies() {
  const { data, error, reload } = useDirectory<Row[]>(base, '');
  const [edit, setEdit] = useState<Edit>();
  const [query, setQuery] = useState('');
  const { actions: rights, pending: checking } = useInterfaceOperations({ kind: 'PLATFORM' }, [
    'platformFamilies.create',
    'platformFamilies.update',
    'platformFamilies.owner',
  ]);
  const search = query.trim().toLowerCase();
  function column(title: string, render: (r: Row) => React.ReactNode) {
    return {
      title,
      render: (_, r: Row) => ({
        props: { 'data-label': title },
        children: render(r),
      }),
    };
  }
  if (checking || (!data && !error)) return <AppLoading fullScreen={false} />;
  return (
    <Card
      className="enterprise-info-page"
      title="平台家庭管理"
      extra={
        <Space>
          <Button onClick={reload}>刷新</Button>
          {rights['platformFamilies.create'] && (
            <Button type="primary" onClick={() => setEdit({ mode: 'create' })}>
              新增家庭
            </Button>
          )}
        </Space>
      }
    >
      <Input.Search
        aria-label="搜索家庭"
        placeholder="搜索家庭名称、所有者账号或昵称"
        value={query}
        onChange={setQuery}
        style={{ width: 320, maxWidth: '100%', marginBottom: 16 }}
        allowClear
      />
      {error && <Alert type="error" content={error} />}
      <Table
        rowKey="tenantId"
        loading={!data && !error}
        pagination={{ pageSize: 10, showTotal: true }}
        data={
          data?.filter((r) =>
            [r.name, r.owner, r.ownerName].some((v) =>
              v.toLowerCase().includes(search)
            )
          ) || []
        }
        columns={[
          column('家庭名称', (r) => r.name),
          column('所有者账号', (r) => (
            <>
              {r.owner}
              {!r.ownerActive && <Tag color="red">账号已停用</Tag>}
            </>
          )),
          column('成员数', (r) => r.memberCount),
          column('状态', (r) => (
            <Tag color={r.status === 'ACTIVE' ? 'green' : 'gray'}>
              {r.status === 'ACTIVE' ? '启用' : '停用'}
            </Tag>
          )),
          column('创建时间', (r) => new Date(r.createdAt).toLocaleDateString()),
          column('操作', (r) => (
            <div className="enterprise-info-row-actions">
              <Button
                size="small"
                onClick={() => setEdit({ mode: 'members', row: r })}
              >
                成员与所有者
              </Button>
              {rights['platformFamilies.update'] && (
                <>
                  <Button
                    size="small"
                    onClick={() => setEdit({ mode: 'edit', row: r })}
                  >
                    编辑
                  </Button>
                  <Button
                    size="small"
                    onClick={() => setEdit({ mode: 'status', row: r })}
                  >
                    {r.status === 'ACTIVE' ? '停用' : '启用'}
                  </Button>
                </>
              )}
            </div>
          )),
        ]}
      />
      {edit && (
        <Editor
          edit={edit}
          canChangeOwner={rights['platformFamilies.owner']}
          close={() => setEdit(undefined)}
          saved={async () => {
            setEdit(undefined);
            await reload();
            await getAuthenticatedUser(true).catch(() =>
              Message.warning('家庭已更新，请刷新页面')
            );
          }}
        />
      )}
    </Card>
  );
}
