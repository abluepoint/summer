import AppLoading from '@/components/AppLoading';
import { useBusinessDictionary } from '@/pages/dictionary/business';
import {
  GroupPermissionCheckbox,
  indexGroupPermissions,
} from '../permissions/components/GroupPermissionCheckbox';
import { useInterfaceOperations } from '@/auth/useInterfaceOperations';
import React, {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import {
  Alert,
  Button,
  Card,
  Checkbox,
  Input,
  Message,
  Modal,
  Select,
  Space,
  Table,
  Typography,
} from '@arco-design/web-react';
import { Prompt } from 'react-router-dom';
import useActiveEnterprise from '@/hooks/useActiveEnterprise';
import RolePermissionDetails from './RolePermissionDetails';
import RoleTable, { RolePanel } from './RoleTable';
import PermissionGroupTree from '../permissions/components/PermissionGroupTree';
import treeStyles from '../permissions/components/permission-group-tree.module.less';
import { Group, Permission } from '../permissions/api';
import {
  personalRoleBase,
  familyRoleBase,
  AuthorizationApiError,
  AuthorizationRole,
  createRole,
  getRole,
  updateRole,
  deleteRole,
  listPermissionChoices,
  listPermissionGroups,
  listRoles,
  saveRolePermissions,
} from './api';

// Role details remain readable when the viewer lacks either catalog permission.
async function readRoleCatalog<T>(
  next: RolePanel,
  read: () => Promise<T[]>
): Promise<T[]> {
  try {
    return await read();
  } catch (e) {
    if (next === 'detail' && (e as AuthorizationApiError).status === 403)
      return [];
    throw e;
  }
}

export default function RolesPage({
  platform = false,
  personal = false,
  family = false,
}: {
  platform?: boolean;
  personal?: boolean;
  family?: boolean;
}) {
  const tenant = useActiveEnterprise();
  return (
    <>
      <Prompt
        when={tenant.dirty || tenant.busy}
        message={() => (tenant.busy ? false : '有未保存的授权，确定离开？')}
      />
      {platform || tenant.tenantId ? (
        <RolesContent
          key={
            platform ? 'PLATFORM:platform' : `TENANT:${tenant.tenantId}`
          }
          base={
            platform
              ? (family ? familyRoleBase : personal ? personalRoleBase : '/api/v1/platform')
              : `/api/v1/enterprises/${encodeURIComponent(tenant.tenantId)}`
          }
          onDirtyChange={tenant.setDirty}
          onBusyChange={tenant.setBusy}
        />
      ) : (
        tenant.ready && <Alert type="info" content="请先在顶部选择活动租户。" />
      )}
    </>
  );
}
function RolesContent({
  base,
  onDirtyChange,
  onBusyChange,
}: {
  base: string;
  onDirtyChange: (v: boolean) => void;
  onBusyChange: (v: boolean) => void;
}) {
  const personal = base === personalRoleBase;
  const family = base === familyRoleBase;
  const platform = personal || family || base === '/api/v1/platform';
  const catalogBase = personal || family ? '/api/v1/platform' : base;
  const actionPrefix = family ? 'familyRoles' : personal ? 'personalRoles' : 'roles';
  const { actions: qualified, pending: checking } = useInterfaceOperations(
    platform
      ? { kind: 'PLATFORM' }
      : {
          kind: 'TENANT',
          id: decodeURIComponent(base.substring(base.lastIndexOf('/') + 1)),
        },
    ['create', 'permissions.write', 'update', 'delete'].map((action) => actionPrefix + '.' + action)
  );
  const operations = personal || family
    ? Object.fromEntries(Object.entries(qualified).map(([key, value]) => [key.replace(actionPrefix + '.', 'roles.'), value]))
    : qualified;
  const [roles, setRoles] = useState<AuthorizationRole[]>([]);
  const [permissions, setPermissions] = useState<Permission[]>([]);
  const [groups, setGroups] = useState<Group[]>([]);
  const [selectedGroupId, setSelectedGroupId] = useState<string>();
  const [editing, setEditing] = useState<AuthorizationRole>();
  const [permissionIds, setPermissionIds] = useState<string[]>([]);
  const [name, setName] = useState('');
  const [code, setCode] = useState('');
  const [panel, setPanel] = useState<RolePanel>();
  const states = useBusinessDictionary('activation', { ACTIVE: '启用', DISABLED: '停用' });
  const [status, setStatus] = useState('ACTIVE');
  const [dirty, setDirty] = useState(false);
  const [busy, setBusy] = useState(false);
  const [ready, setReady] = useState(false);
  const [error, setError] = useState<AuthorizationApiError>();
  const alive = useRef(true);
  const epoch = useRef(0);
  const writing = useRef(false);
  useEffect(
    () => () => {
      alive.current = false;
      epoch.current++;
      onDirtyChange(false);
      onBusyChange(false);
    },
    [onDirtyChange, onBusyChange]
  );
  useEffect(
    () => onDirtyChange(dirty),
    [dirty, onDirtyChange]
  );
  const fail = useCallback((e: AuthorizationApiError) => {
    if (!alive.current) return;
    if (e.status === 401 || e.status === 403) {
      epoch.current++;
      setReady(false);
      setPanel(undefined);
      setRoles([]);
      setPermissions([]);
      setGroups([]);
      setEditing(undefined);
      setPermissionIds([]);
      setName('');
      setCode('');
      setDirty(false);
    }
    setError(e);
  }, []);
  const load = useCallback(async () => {
    if (writing.current) return;
    const generation = ++epoch.current;
    setBusy(true);
    try {
      const r = await listRoles(base);
      if (!alive.current || generation !== epoch.current) return;
      setRoles(r);
      setReady(true);
      setError(undefined);
    } catch (e) {
      if (generation === epoch.current) fail(e as AuthorizationApiError);
    } finally {
      if (alive.current) setBusy(false);
    }
  }, [base, fail]);
  useEffect(() => {
    load();
  }, [load]);
  const select = (ids: string[], checked: boolean) => {
    const toggled = new Set(ids);
    setPermissionIds((old) =>
      checked
        ? Array.from(new Set([...old, ...ids]))
        : old.filter((id) => !toggled.has(id))
    );
    setDirty(true);
  };
  const permissionsByGroup = useMemo(
    () => indexGroupPermissions(groups, permissions),
    [groups, permissions]
  );
  const write = async (action: () => Promise<void>) => {
    if (writing.current || !ready) return;
    writing.current = true;
    epoch.current++;
    setBusy(true);
    onBusyChange(true);
    try {
      await action();
      if (alive.current) setError(undefined);
    } catch (e) {
      fail(e as AuthorizationApiError);
    } finally {
      writing.current = false;
      if (alive.current) {
        setBusy(false);
        onBusyChange(false);
      }
    }
  };
  const openPanel = async (next: RolePanel, row?: AuthorizationRole) => {
    if (busy || writing.current) return;
    setError(undefined);
    setBusy(true);
    try {
      const withCatalog =
        next === 'detail' ||
        next === 'permissions';
      const [role, choices, choicesGroups] = await Promise.all([
        row ? getRole(base, row.roleId) : undefined,
        withCatalog
          ? readRoleCatalog(next, () => listPermissionChoices(catalogBase))
          : [],
        withCatalog
          ? readRoleCatalog(next, () => listPermissionGroups(catalogBase))
          : [],
      ]);
      if (!alive.current) return;
      setEditing(role);
      setName(role?.name || '');
      setCode(role?.code || '');
      setStatus(role?.status || 'ACTIVE');
      setPermissionIds(role?.permissionIds || []);
      const granted = new Set(role?.permissionIds);
      setPermissions(
        next === 'detail'
          ? choices.filter((p) => granted.has(p.permissionId))
          : choices
      );
      setGroups(choicesGroups);
      setSelectedGroupId(undefined);
      setDirty(false);
      setPanel(next);
    } catch (e) {
      fail(e as AuthorizationApiError);
    } finally {
      if (alive.current) setBusy(false);
    }
  };
  const closePanel = () => {
    if (busy || (dirty && !window.confirm('放弃未保存的角色修改？'))) return;
    setPanel(undefined);
    setDirty(false);
    setError(undefined);
  };
  const canSave =
    operations[
      panel === 'edit'
        ? 'roles.update'
        : editing
        ? 'roles.permissions.write'
        : 'roles.create'
    ] === true;
  const save = () =>
    write(async () => {
      if (!canSave) return;
      const r =
        editing && panel === 'edit'
          ? await updateRole(base, editing, name.trim(), status)
          : editing
          ? await saveRolePermissions(base, editing, permissionIds)
          : await createRole(base, name, code, permissionIds);
      if (!alive.current) return;
      setRoles((items) =>
        editing
          ? items.map((item) => (item.roleId === r.roleId ? r : item))
          : [r, ...items]
      );
      setEditing(r);
      setPanel(undefined);
      setPermissionIds(r.permissionIds);
      setDirty(false);
      Message.success(
        panel === 'edit'
          ? '角色已更新'
          : panel === 'create'
          ? '角色已创建'
          : '角色权限已保存'
      );
    });
  const selectedGroup = groups.find((g) => g.groupId === selectedGroupId);
  const visiblePermissions = selectedGroup
    ? permissionsByGroup.get(selectedGroup.groupId) || []
    : permissions;
  const selectedIds = new Set(permissionIds);
  const selectedInScope = visiblePermissions.filter((p) =>
    selectedIds.has(p.permissionId)
  ).length;
  const legacyFields = !!editing?.legacyPermissions?.length && (
    <Space direction="vertical" style={{ marginTop: 16 }}>
      <Typography.Text>历史授权（可保留或移除）</Typography.Text>
      {editing.legacyPermissions.map((p) => (
        <Checkbox
          key={p.permissionId}
          disabled={busy || !ready || !canSave}
          checked={selectedIds.has(p.permissionId)}
          onChange={(checked) => select([p.permissionId], checked)}
        >
          {p.name}
        </Checkbox>
      ))}
    </Space>
  );
  const permissionFields = (
    <>
      <Checkbox
        disabled={busy || !canSave || !visiblePermissions.length}
        checked={
          visiblePermissions.length > 0 &&
          selectedInScope === visiblePermissions.length
        }
        indeterminate={
          selectedInScope > 0 && selectedInScope < visiblePermissions.length
        }
        onChange={(checked) =>
          select(
            visiblePermissions.map((p) => p.permissionId),
            checked
          )
        }
      >
        {selectedGroup
          ? `全选「${selectedGroup.name}」及子组权限`
          : '全选目录中的权限'}
        （{selectedInScope}/{visiblePermissions.length}）
      </Checkbox>

      <Table<Permission>
        rowKey="permissionId"
        key={selectedGroupId || ''}
        data={visiblePermissions}
        scroll={{ x: 540 }}
        pagination={{
          pageSize: 10,
          showTotal: true,
          hideOnSinglePage: true,
        }}
        style={{ marginTop: 16 }}
        columns={[
          { title: '权限', dataIndex: 'name' },
          { title: '编码', dataIndex: 'code' },
          {
            title: '类型',
            render: (_, p) =>
              p.type === 'DATA' ? '数据范围' : '权限',
          },
          {
            title: '状态',
            render: (_, p) => states.labels[p.status] || p.status,
          },
          {
            title: '授予',
            render: (_, p) => (
              <Checkbox
                aria-label={`授予 ${p.name}`}
                disabled={busy || !ready || !canSave}
                checked={selectedIds.has(p.permissionId)}
                onChange={(checked) => select([p.permissionId], checked)}
              />
            ),
          },
        ]}
      />
      {!selectedGroup && legacyFields}
    </>
  );
  if (checking || (!ready && !error)) return <AppLoading fullScreen={false} />;
  return (
    <Card
      title={family ? '家庭角色管理' : personal ? '个人角色管理' : platform ? '平台角色管理' : '角色管理'}
      extra={
        <Button
          onClick={() => {
            if (
              dirty &&
              !window.confirm('放弃当前未保存的授权并刷新？')
            )
              return;
            setEditing(undefined);
            setPermissionIds([]);
            setName('');
            setCode('');
            setDirty(false);
            load();
          }}
          disabled={busy}
        >
          刷新
        </Button>
      }
    >

      {error && !panel && (
        <Alert
          type="error"
          content={`${error.message}${
            error.status === 412 ? ' 请刷新后重新核对授权。' : ''
          }${error.requestId ? ` (${error.requestId})` : ''}`}
        />
      )}
      <RoleTable
        platform={platform}
        personal={personal}
        family={family}
        roles={roles}
        operations={operations}
        busy={busy}
        ready={ready}
        openPanel={openPanel}
      />
      <Modal
        visible={!!panel}
        title={
          panel &&
          {
            create: '新建角色',
            edit: '编辑角色',
            detail: '角色详情',
            permissions: '配置角色权限',
            delete: '删除角色',
          }[panel]
        }
        onCancel={closePanel}
        style={{
          width:
            panel === 'permissions' ||
            panel === 'detail'
              ? 'min(1120px, 94vw)'
              : 'min(720px, 94vw)',
        }}
        footer={null}
        maskClosable={false}
      >
        {error && (
          <Alert
            type="error"
            content={
              error.status === 412
                ? '角色已变更，请关闭后重新打开。'
                : error.message
            }
          />
        )}
        {panel === 'detail' && editing && (
          <Space wrap size={24}>
            <Typography.Text>角色名称：{editing.name}</Typography.Text>
            <Typography.Text>角色编码：{editing.code}</Typography.Text>
            <Typography.Text>
              状态：{states.labels[editing.status] || editing.status}
            </Typography.Text>
            <Typography.Text>
              已授权限：{editing.permissionIds.length} 项
            </Typography.Text>
          </Space>
        )}
        {(panel === 'create' || panel === 'edit') && (
          <Space direction="vertical" style={{ width: '100%' }}>
            <label>
              角色名称
              <Input
                aria-label="角色名称"
                placeholder="角色名称"
                maxLength={200}
                value={name}
                disabled={busy}
                onChange={(v) => {
                  setName(v);
                  setDirty(true);
                }}
              />
            </label>
            <label>
              角色编码
              <Input
                aria-label="角色编码"
                placeholder="角色编码"
                maxLength={96}
                value={code}
                disabled={busy || panel === 'edit'}
                onChange={(v) => {
                  setCode(v);
                  setDirty(true);
                }}
              />
            </label>
            {panel === 'edit' && (
              <Select
                aria-label="角色状态"
                value={status}
                disabled={busy}
                options={states.options}
                onChange={(v) => {
                  setStatus(v);
                  setDirty(true);
                }}
              />
            )}
          </Space>
        )}
        {(panel === 'permissions' ||
          panel === 'detail') && (
          <>
            {panel === 'permissions' && (
              <Typography.Text>{editing?.name}</Typography.Text>
            )}
            <div style={{ maxHeight: '65vh', overflow: 'auto' }}>
              <div className={treeStyles.workspace}>
                <PermissionGroupTree
                  groups={
                    panel === 'detail'
                      ? groups.filter(
                          (g) => permissionsByGroup.get(g.groupId)?.length
                        )
                      : groups
                  }
                  selected={selectedGroup}
                  onSelect={setSelectedGroupId}
                  renderGroupCheckbox={
                    panel === 'detail'
                      ? undefined
                      : (group) => {
                          return (
                            <GroupPermissionCheckbox
                              group={group}
                              items={
                                permissionsByGroup.get(group.groupId) || []
                              }
                              selectedIds={selectedIds}
                              disabled={busy || !ready || !canSave}
                              onSelect={select}
                            />
                          );
                        }
                  }
                  loading={false}
                />
                <section
                  className={treeStyles.permissionTables}
                  aria-label={panel === 'detail' ? '已授权限' : '可配置权限'}
                >
                  {panel === 'detail' && editing ? (
                    <RolePermissionDetails
                      role={editing}
                      groups={groups}
                      selected={selectedGroup}
                      permissions={visiblePermissions}
                    />
                  ) : (
                    <div>{permissionFields}</div>
                  )}
                </section>
              </div>
            </div>
          </>
        )}
        {panel === 'delete' && (
          <Typography.Paragraph>
            确定删除角色“{editing?.name}”（{editing?.code}
            ）？系统会同时解除所有用户与该角色的关联。此操作无法撤销。
          </Typography.Paragraph>
        )}
        <Space
          style={{
            marginTop: 20,
            display: 'flex',
            justifyContent: 'flex-end',
          }}
        >
          <Button disabled={busy} onClick={closePanel}>
            {panel === 'detail' ? '关闭' : '取消'}
          </Button>
          {panel === 'delete' && editing && (
            <Button
              status="danger"
              type="primary"
              loading={busy}
              disabled={!operations['roles.delete']}
              onClick={() =>
                write(async () => {
                  await deleteRole(base, editing);
                  if (!alive.current) return;
                  setRoles((items) =>
                    items.filter((x) => x.roleId !== editing.roleId)
                  );
                  setPanel(undefined);
                  setEditing(undefined);
                  Message.success('角色已删除');
                })
              }
            >
              确认删除
            </Button>
          )}
          {panel && !['delete', 'detail'].includes(panel) && (
            <Button
              type="primary"
              loading={busy}
              disabled={!canSave || !dirty || !name.trim() || !code.trim()}
              onClick={save}
            >
              {panel === 'create' ? '创建角色' : '保存'}
            </Button>
          )}
        </Space>
      </Modal>
    </Card>
  );
}
