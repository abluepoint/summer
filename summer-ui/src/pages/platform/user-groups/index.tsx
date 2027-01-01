import AppLoading from '@/components/AppLoading';
import { useBusinessDictionary } from '@/pages/dictionary/business';
import React, { useEffect, useState } from 'react';
import listStyles from '@/pages/platform/list-scroll.module.less';
import {
  Alert,
  Button,
  Checkbox,
  Card,
  Descriptions,
  Form,
  Input,
  Modal,
  Space,
  Table,
} from '@arco-design/web-react';
import { useInterfaceOperations } from '@/auth/useInterfaceOperations';
import { call } from '../../permissions/api';
import { base, useDirectory } from '../directory';

type Group = {
  id: string;
  name: string;
  description: string;
  defaultGroup?: boolean;
  roles: string[];
};
type Catalog = {
  version: number;
  groups: Group[];
  roles: { id: string; name: string; active: boolean }[];
};
type Draft = Group & {
  action: 'create' | 'detail' | 'edit' | 'roles' | 'delete';
  version: number;
};

type Candidate = { id: string; name: string; active: boolean };
function RoleTable({
  rows,
  selected,
  onChange,
}: {
  rows: Candidate[];
  selected: string[];
  onChange: (keys: string[]) => void;
}) {
  const states = useBusinessDictionary('activation', { ACTIVE: '启用', DISABLED: '停用' });
  const [search, setSearch] = useState('');
  const [page, setPage] = useState(1);
  const term = search.trim().toLowerCase();
  const matches = rows.filter((r) => r.name.toLowerCase().includes(term));
  return (
    <Space direction="vertical" style={{ width: '100%' }}>
      <Input.Search
        aria-label="搜索角色名称"
        placeholder="搜索角色名称"
        value={search}
        allowClear
        onChange={(value) => {
          setSearch(value);
          setPage(1);
        }}
      />
      <span role="status">已选 {selected.length} 项</span>
      <Table
        size="small"
        rowKey="id"
        data={matches}
        columns={[
          { title: '角色名称', dataIndex: 'name' },
          {
            title: '状态',
            render: (_, row: Candidate) => (row.active ? states.labels.ACTIVE : states.labels.DISABLED),
          },
        ]}
        rowSelection={{
          type: 'checkbox',
          selectedRowKeys: selected,
          checkCrossPage: true,
          preserveSelectedRowKeys: true,
          checkboxProps: (row) => ({
            'aria-label': '选择 ' + row.name,
          }),
          onChange: (keys) => onChange(keys.map(String)),
        }}
        pagination={{ current: page, pageSize: 10, onChange: setPage }}
      />
    </Space>
  );
}

export default function UserGroups({ personal = false, family = false, enterprise, onDirty, onBusy }: {
  personal?: boolean;
  family?: boolean;
  enterprise?: string;
  onDirty?: (dirty: boolean) => void;
  onBusy?: (busy: boolean) => void;
}) {
  const apiBase = enterprise ? '/api/v1/enterprises/' + encodeURIComponent(enterprise) : base;
  const defaults = personal || family;
  const defaultLabel = family ? '默认家庭用户组' : '默认个人用户组';
  const title = family ? '家庭用户组管理' : enterprise ? '用户组管理' : personal ? '个人用户组管理' : '平台用户组管理';
  const path = family ? '/family-user-groups' : personal ? '/personal-user-groups' : '/user-groups';
  const actions = family ? 'familyGroups' : personal ? 'personalGroups' : 'userGroups';
  const { data, error, reload } = useDirectory<Catalog>(path, apiBase);
  const { actions: ops, pending: checking } = useInterfaceOperations(enterprise ? { kind: 'TENANT', id: enterprise } : { kind: 'PLATFORM' }, [
    ...(enterprise ? ['enterpriseGroups.roles'] : []),
    actions + '.create',
    actions + '.edit',
    actions + '.delete',
  ]);
  const [query, setQuery] = useState('');
  const [draft, setDraft] = useState<Draft>();
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState('');
  const roleNames = new Map(data?.roles.map((r) => [r.id, r.name]));
  const original = data?.groups.find((group) => group.id === draft?.id);
  const initial = original || { name: '', description: '', roles: [] };
  const dirty = draft && (draft.name !== initial.name || draft.description !== initial.description ||
    !!draft.defaultGroup !== !!original?.defaultGroup || draft.roles.join(',') !== initial.roles.join(','));
  useEffect(() => { onDirty?.(!!dirty); return () => onDirty?.(false); }, [onDirty, dirty]);
  useEffect(() => { onBusy?.(busy); return () => onBusy?.(false); }, [onBusy, busy]);
  const canBind = ops[enterprise ? 'enterpriseGroups.roles' : actions + '.edit'];
  function boundRoles(group: Group) {
    return group.roles.map((id) => roleNames.get(id) || id).join('、') || '—';
  }
  function open(
    action: Draft['action'],
    row: Group = { id: '', name: '', description: '', roles: [] }
  ) {
    if (!data) return;
    setDraft({ ...row, action, version: data.version });
    setFailure('');
  }
  async function save() {
    if (!draft || draft.action === 'detail' || busy) return;
    setBusy(true);
    setFailure('');
    try {
      let body;
      if (draft.action === 'roles') {
        body = {
          ...(!enterprise && { operation: 'ROLES' }),
          ...(draft.roles.length && {
            roles: draft.roles.map((roleId) => ({ roleId })),
          }),
        };
      } else if (draft.action !== 'delete') {
        body = {
          name: draft.name.trim(),
          description: draft.description.trim(),
          ...(defaults && { defaultGroup: !!draft.defaultGroup }),
          ...(!enterprise && draft.action === 'edit' && { operation: 'DETAILS' }),
        };
      }
      const target = draft.id
        ? path + '/' + encodeURIComponent(draft.id) + (enterprise && draft.action === 'roles' ? '/roles' : '')
        : path;
      const method =
        draft.action === 'create'
          ? 'POST'
          : draft.action === 'delete'
          ? 'DELETE'
          : 'PUT';
      await call(apiBase, target, method, body, draft.version);
      await reload();
      setDraft(undefined);
    } catch (e) {
      setFailure(e.message || '操作失败，请重试');
    } finally {
      setBusy(false);
    }
  }
  if (checking || (!data && !error)) return <AppLoading fullScreen={false} />;
  return (
    <Card
      title={title}
      extra={
        <Button onClick={reload} disabled={busy}>
          刷新
        </Button>
      }
    >
      {error && <Alert type="error" content={error} />}
      <Space wrap style={{ marginBottom: 16 }}>
        <Input
          aria-label="搜索用户组名称"
          placeholder="搜索用户组名称"
          allowClear
          value={query}
          onChange={setQuery}
        />
        <Button
          type="primary"
          disabled={!data || !ops[actions + '.create'] || busy}
          onClick={() => open('create')}
        >
          新增用户组
        </Button>
      </Space>
      <div
        role="region"
        aria-label={family ? '家庭用户组列表' : enterprise ? '企业用户组列表' : personal ? '个人用户组列表' : '平台用户组列表'}
        tabIndex={0}
        className={listStyles.listScroll}
        style={{ overflowX: 'auto' }}
      >
        <Table
          style={{ minWidth: 720 }}
          pagination={{ pageSize: 10, showTotal: true }}
          rowKey="id"
          loading={!data && !error}
          data={
            data?.groups.filter((g) =>
              g.name.toLowerCase().includes(query.trim().toLowerCase())
            ) || []
          }
          columns={[
            { title: '用户组名称', dataIndex: 'name' },
            ...(defaults ? [{
              title: defaultLabel,
              render: (_, group: Group) => group.defaultGroup ? '是' : '否',
            }] : []),
            {
              title: '用户组说明',
              render: (_, group: Group) => group.description || '—',
            },
            {
              title: '绑定角色',
              render: (_, g: Group) => boundRoles(g),
            },
            {
              title: '操作',
              render: (_, g: Group) => (
                <Space wrap size={4}>
                  <Button onClick={() => open('detail', g)}>查看</Button>
                  <Button
                    disabled={!ops[actions + '.edit']}
                    onClick={() => open('edit', g)}
                  >
                    编辑
                  </Button>
                  <Button
                    disabled={!canBind}
                    onClick={() => open('roles', g)}
                  >
                    绑定角色
                  </Button>
                  <Button
                    status="danger"
                    disabled={!ops[actions + '.delete']}
                    onClick={() => open('delete', g)}
                  >
                    删除
                  </Button>
                </Space>
              ),
            },
          ]}
        />
      </div>
      <Modal
        visible={!!draft}
        title={
          draft &&
          {
            create: '新增用户组',
            detail: '用户组详情',
            edit: '编辑用户组',
            roles: '绑定角色 · ' + draft.name,
            delete: '删除用户组',
          }[draft.action]
        }
        maskClosable={false}
        style={{
          width:
            draft?.action === 'roles' || draft?.action === 'detail'
              ? 'min(1120px, 94vw)'
              : 'min(720px, 94vw)',
        }}
        footer={
          draft?.action === 'detail' ? (
            <Button onClick={() => setDraft(undefined)}>关闭</Button>
          ) : undefined
        }
        onCancel={() => !busy && setDraft(undefined)}
        onOk={save}
        confirmLoading={busy}
        okButtonProps={{
          disabled: !draft?.name.trim(),
          status: draft?.action === 'delete' ? 'danger' : 'default',
        }}
      >
        {draft &&
          (draft.action === 'detail' ? (
            <Descriptions
              column={1}
              data={[
                { label: '用户组名称', value: draft.name },
                { label: '用户组说明', value: draft.description || '—' },
                ...(defaults ? [{ label: defaultLabel, value: draft.defaultGroup ? '是' : '否' }] : []),
                { label: '绑定角色', value: boundRoles(draft) },
              ]}
            />
          ) : draft.action === 'delete' ? (
            <p>删除“{draft.name}”？</p>
          ) : draft.action === 'roles' ? (
            <RoleTable
              rows={(data?.roles || []).filter(
                (role) => role.active || original?.roles.includes(role.id)
              )}
              selected={draft.roles}
              onChange={(roles) => setDraft({ ...draft, roles })}
            />
          ) : (
            <Form layout="vertical">
              <Form.Item label="用户组名称" required>
                <Input
                  aria-label="用户组名称"
                  maxLength={200}
                  value={draft.name}
                  onChange={(name) => setDraft({ ...draft, name })}
                />
              </Form.Item>
              {defaults && (
                <Form.Item>
                  <Checkbox
                    checked={!!draft.defaultGroup}
                    onChange={(defaultGroup) => setDraft({ ...draft, defaultGroup })}
                  >
                    {family ? '设为默认家庭用户组（所有家庭的有效成员在所属家庭内自动继承本组角色）'
                      : '设为默认个人用户组（所有个人账号自动继承本组角色）'}
                  </Checkbox>
                </Form.Item>
              )}
              <Form.Item label="用户组说明">
                <Input.TextArea
                  aria-label="用户组说明"
                  maxLength={500}
                  showWordLimit
                  value={draft.description}
                  onChange={(description) =>
                    setDraft({ ...draft, description })
                  }
                />
              </Form.Item>
            </Form>
          ))}
        {failure && <Alert type="error" content={failure} />}
      </Modal>
    </Card>
  );
}
