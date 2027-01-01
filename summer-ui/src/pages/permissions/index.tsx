import useInitialLoading from '@/hooks/useInitialLoading';
import AppLoading from '@/components/AppLoading';
import { useBusinessDictionary } from '@/pages/dictionary/business';
import DataInterfacePicker from './components/DataInterfacePicker';
import { useInterfaceOperations } from '@/auth/useInterfaceOperations';
import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Form,
  Input,
  InputNumber,
  Modal,
  Select,
  Space,
  Table,
  TableColumnProps,
  Tabs,
} from '@arco-design/web-react';
import { Prompt } from 'react-router-dom';
import treeStyles from './components/permission-group-tree.module.less';
import PermissionGroupTree from './components/PermissionGroupTree';
import MenuPermissionBindings from './components/MenuPermissionBindings';
import InterfaceAssociationsEditor, {
  InterfaceDraft,
} from './components/InterfaceAssociationsEditor';
import { getOrganizationTree, OrganizationUnit } from '../organization/api';
import useActiveEnterprise from '@/hooks/useActiveEnterprise';
import {
  call,
  Failure,
  Group,
  Page,
  Permission,
  DataScopeDetail,
  PermissionDomain,
} from './api';

const filterLabels: Record<string, string> = {
  status: '状态',
  accessMode: '访问方式',
};

const permissionTypes = ['BUSINESS', 'DATA'] as const;
type PermissionType = typeof permissionTypes[number];

function PermissionTable({
  base,
  type,
  query,
  columns,
  onAccessError,
  onReady,
}: {
  base: string;
  type: PermissionType;
  query: string;
  columns: TableColumnProps<Permission>[];
  onAccessError: (issue: Failure) => void;
  onReady: () => void;
}) {
  const [page, setPage] = useState(1);
  const [result, setResult] = useState<Page<Permission>>();
  const [issue, setIssue] = useState<Failure>();
  const [loading, setLoading] = useState(true);
  useEffect(() => {
    let current = true;
    setLoading(true);
    setIssue(undefined);
    const params = new URLSearchParams(query);
    params.set('type', type);
    params.set('page', String(page));
    params.set('size', '20');
    call<Page<Permission>>(base, `/permissions?${params}`)
      .then((value) => {
        if (current) setResult(value);
      })
      .catch((error: Failure) => {
        if (!current) return;
        setResult(undefined);
        if ([401, 403].includes(error.status)) onAccessError(error);
        else setIssue(error);
      })
      .finally(() => {
        if (!current) return;
        setLoading(false);
        onReady();
      });
    return () => {
      current = false;
    };
  }, [base, type, query, page, onAccessError, onReady]);
  return (
    <>
      {issue && (
        <Alert
          type="error"
          content={`${issue.status || '网络错误'}：${issue.message} ${
            issue.requestId || ''
          }`}
        />
      )}
      <Table
        rowKey="permissionId"
        scroll={{ x: 840 }}
        loading={loading}
        columns={columns}
        data={result?.items || []}
        pagination={{
          current: page,
          pageSize: 20,
          total: result?.total || 0,
          hideOnSinglePage: true,
          onChange: setPage,
        }}
      />
    </>
  );
}

export default function PermissionsPage() {
  const { setDirty, setBusy } = useActiveEnterprise();
  return (
    <Content
      domain={{ kind: 'PLATFORM', id: 'platform' }}
      base="/api/v1/platform"
      dirty={setDirty}
      busy={setBusy}
    />
  );
}
function Content({
  domain,
  base,
  dirty,
  busy,
}: {
  domain: PermissionDomain;
  base: string;
  dirty: (v: boolean) => void;
  busy: (v: boolean) => void;
}) {
  const states = useBusinessDictionary('activation', { ACTIVE: '启用', DISABLED: '停用' });
  const kinds = useBusinessDictionary('permission-kind', { BUSINESS: '权限', DATA: '数据范围' });
  const modes = useBusinessDictionary('permission-access', {
    AUTHORIZED: '授权访问', AUTHENTICATED: '登录访问', PUBLIC: '公开访问',
  });
  const scope = useBusinessDictionary<string>(
    domain.kind === 'PLATFORM' ? 'platform-scope' : 'tenant-scope',
    {
      SELF: '本人',
      TENANT_ALL: '当前租户全部',
      DEPARTMENT: '本部门（当前租户全部有效任职）',
      DEPARTMENT_AND_DESCENDANTS: '本部门及下级部门（当前租户）',
      ...(domain.kind === 'PLATFORM' ? {
        PLATFORM_ALL_DEPARTMENTS: '全部平台部门',
        PLATFORM_PRIMARY_SUBTREE: '本人平台主部门及下级',
        PLATFORM_SPECIFIED_SUBTREES: '指定平台部门及下级',
      } : {}),
    }
  );
  const enumLabels = { ...states.labels, ...kinds.labels, ...modes.labels };
  const enumOptions = (values: string[]) =>
    [...states.options, ...modes.options].filter(({ value }) => values.includes(value));
  const { actions: operations, pending: checking } = useInterfaceOperations(
    domain.kind === 'PLATFORM'
      ? { kind: 'PLATFORM' }
      : { kind: 'TENANT', id: domain.id },
    [
      'groups.create',
      'groups.update',
      'groups.delete',
      'permissions.create',
      'permissions.update',
      'permissions.delete',
      'permissions.interfaces.write',
      'permissions.menus.write',
    ]
  );
  const allowed = (action: string) => operations[action] === true;
  const metadataAction = (group: boolean, exists: boolean, remove = false) =>
    `${group ? 'groups' : 'permissions'}.${
      remove ? 'delete' : exists ? 'update' : 'create'
    }`;
  const canOpen = (group: boolean, row?: Group | Permission) =>
    allowed(metadataAction(group, !!row)) ||
    (!group &&
      !!row &&
      (row as Permission).type !== 'DATA' &&
      (allowed('permissions.menus.write') ||
        allowed('permissions.interfaces.write')));
  const [groups, setGroups] = useState<Group[]>([]);
  const [revision, setRevision] = useState(0);
  const [accessDenied, setAccessDenied] = useState(false);
  const [filter, setFilter] = useState<Record<string, string>>({});
  const [selected, setSelected] = useState<string>();
  const [error, setError] = useState<Failure>();
  const [groupError, setGroupError] = useState<Failure>();
  const [saving, setSaving] = useState(false);
  const [editor, setEditor] =
    useState<{ group: boolean; row?: Group | Permission }>();
  const [editorTab, setEditorTab] = useState('basic');
  const [changed, setChanged] = useState(false);
  const [bindingDirty, setBindingDirty] = useState(false);
  const [menuBusy, setMenuBusy] = useState(false);
  const [interfaceBusy, setInterfaceBusy] = useState(false);
  const bindingBusy = menuBusy || interfaceBusy;
  const [interfaceDraft, setInterfaceDraft] = useState<InterfaceDraft>();
  const hasUnsaved = changed || bindingDirty || !!interfaceDraft;
  const requestBusy = saving || bindingBusy;
  const associationContext = useRef<string>();
  const bindingKey =
    editor?.row && !editor.group
      ? (editor.row as Permission).permissionId
      : undefined;
  const onBindingDirty = useCallback(
    (value: boolean) => {
      if (bindingKey && associationContext.current === bindingKey)
        setBindingDirty(value);
    },
    [bindingKey]
  );
  const onBindingBusy = useCallback(
    (value: boolean) => {
      if (bindingKey && associationContext.current === bindingKey)
        setMenuBusy(value);
    },
    [bindingKey]
  );
  const clearBinding = () => {
    associationContext.current = undefined;
    setInterfaceDraft(undefined);
    setBindingDirty(false);
    setMenuBusy(false);
    setInterfaceBusy(false);
  };
  const [form] = Form.useForm();
  const [activeType, setActiveType] = useState('BUSINESS');
  const [dataType, setDataType] = useState('BUSINESS');
  const [departments, setDepartments] = useState<
    { label: string; value: string }[]
  >([]);
  const [departmentsError, setDepartmentsError] = useState('');
  useEffect(() => {
    let active = true;
    setDepartments([]);
    setDepartmentsError('');
    if (domain.kind === 'TENANT' && editor && !editor.group)
      getOrganizationTree(domain.id)
        .then((tree) => {
          const items: { label: string; value: string }[] = [];
          const visit = (nodes: OrganizationUnit[], parent: string) =>
            nodes.forEach((node) => {
              const label = parent ? `${parent} / ${node.name}` : node.name;
              if (node.status === 'ACTIVE')
                items.push({ label, value: node.id });
              visit(node.children || [], label);
            });
          visit(tree.items, '');
          if (active) setDepartments(items);
        })
        .catch((e) => {
          if (active) setDepartmentsError(e.message || '部门目录读取失败');
        });
    if (
      domain.kind === 'PLATFORM' &&
      editor &&
      !editor.group &&
      dataType === 'DATA'
    )
      call<{ departments: { id: string; name: string }[] }>(
        '/api/v1/platform',
        '/platform-departments'
      )
        .then((result) => {
          if (active)
            setDepartments(
              result.departments.map((n) => ({ label: n.name, value: n.id }))
            );
        })
        .catch((e) => {
          if (active) setDepartmentsError(e.message || '平台部门读取失败');
        });
    return () => {
      active = false;
    };
  }, [domain.kind, domain.id, editor, dataType]);
  const groupGeneration = useRef(0);
  const [loadingGroups, setLoadingGroups] = useState(true);
  const [tableReady, setTableReady] = useState(false);
  const markTableReady = useCallback(() => setTableReady(true), []);
  const alive = useRef(true);
  const pending = useRef<{ fingerprint: string; key: string }>();
  useEffect(
    () => () => {
      alive.current = false;
      groupGeneration.current++;
      dirty(false);
      busy(false);
    },
    [dirty, busy]
  );
  useEffect(() => {
    dirty(hasUnsaved);
    const before = (e: BeforeUnloadEvent) => {
      if (hasUnsaved || requestBusy) {
        e.preventDefault();
        e.returnValue = '';
      }
    };
    window.addEventListener('beforeunload', before);
    return () => window.removeEventListener('beforeunload', before);
  }, [hasUnsaved, requestBusy, dirty]);
  useEffect(() => {
    busy(requestBusy);
  }, [requestBusy, busy]);
  const failure = useCallback((e: Failure) => {
    if (!alive.current) return;
    setError(e);
    if ([401, 403].includes(e.status)) {
      groupGeneration.current++;
      setLoadingGroups(false);
      setGroups([]);
      setSelected(undefined);
      setAccessDenied(true);
      setEditor(undefined);
      clearBinding();
      setChanged(false);
    }
  }, []);
  const loadGroups = useCallback(async () => {
    const ticket = ++groupGeneration.current;
    setLoadingGroups(true);
    setGroupError(undefined);
    try {
      const all: Group[] = [];
      for (let page = 1; ; page++) {
        const result = await call<Page<Group>>(
          base,
          `/permission-groups?page=${page}&size=200`
        );
        if (!alive.current || ticket !== groupGeneration.current) return;
        all.push(...result.items);
        if (all.length >= result.total) break;
        if (!result.items.length)
          throw new Error('权限组目录已变化，请刷新重试');
      }
      setGroups(all);
      setSelected((current) =>
        all.some((group) => group.groupId === current) ? current : undefined
      );
    } catch (e) {
      if (ticket === groupGeneration.current) {
        const issue = e as Failure;
        setGroupError(issue);
        if ([401, 403].includes(issue.status)) failure(issue);
      }
    } finally {
      if (alive.current && ticket === groupGeneration.current)
        setLoadingGroups(false);
    }
  }, [base, failure]);
  useEffect(() => {
    loadGroups();
  }, [loadGroups]);
  const query = new URLSearchParams({
    ...filter,
    ...(selected ? { groupId: selected, includeDescendants: 'true' } : {}),
  }).toString();
  const load = useCallback(() => {
    setError(undefined);
    setAccessDenied(false);
    setRevision((value) => value + 1);
  }, []);
  const open = (group: boolean, row?: Group | Permission) => {
    if (
      requestBusy ||
      !canOpen(group, row) ||
      (editor && hasUnsaved && !window.confirm('放弃未保存修改？'))
    )
      return;
    setInterfaceDraft(undefined);
    setBindingDirty(false);
    setMenuBusy(false);
    setInterfaceBusy(false);
    associationContext.current =
      !group && row ? (row as Permission).permissionId : undefined;
    pending.current = undefined;
    setEditorTab('basic');
    setEditor({ group, row });
    form.resetFields();
    setDataType(row && !group ? (row as Permission).type : activeType);
    form.setFieldsValue(
      row ||
        (group
          ? { parentGroupId: selected, sortOrder: 0 }
          : {
              groupId: selected,
              type: activeType,
              accessMode: 'AUTHORIZED',
              status: 'ACTIVE',
            })
    );
    // Arco emits onValuesChange during reset/set; initialization is not a user edit.
    setChanged(false);
  };
  const creatingWithResources =
    editor &&
    !editor.group &&
    !editor.row &&
    dataType !== 'DATA' &&
    (allowed('permissions.menus.write') ||
      allowed('permissions.interfaces.write'));
  const save = async (remove = false, target = editor) => {
    if (!target || requestBusy || bindingDirty) return;
    const editInterface =
      !remove &&
      !target.group &&
      !!target.row &&
      (target.row as Permission).type !== 'DATA';
    const draft = editInterface ? interfaceDraft : undefined;
    const saveMetadata = !editInterface || changed;
    if (
      (saveMetadata &&
        !allowed(metadataAction(target.group, !!target.row, remove))) ||
      (draft && !allowed('permissions.interfaces.write'))
    )
      return;
    let values: Record<string, unknown> = {};
    if (!remove && saveMetadata) {
      try {
        await form.validate();
        values = form.getFieldsValue();
      } catch {
        setEditorTab('basic');
        return;
      }
    }
    const id =
      target.row &&
      (target.group
        ? (target.row as Group).groupId
        : (target.row as Permission).permissionId);
    if (!target.group && !target.row) values.type = dataType;
    if (!target.group && target.row) {
      delete values.code;
      delete values.type;
    }
    if (!target.group && dataType !== 'DATA') delete values.dataScope;
    if (dataType === 'DATA' && values.dataScope) {
      const detail = values.dataScope as DataScopeDetail;
      if (
        !['SPECIFIED_DEPARTMENTS', 'PLATFORM_SPECIFIED_SUBTREES'].includes(
          detail.scopePreset
        )
      )
        delete detail.departmentIds;
    }
    if (target.group) values.parentGroupId = values.parentGroupId || null;
    else if (
      typeof values.description === 'string' &&
      !values.description.trim()
    )
      values.description = null;
    const path = `/${target.group ? 'permission-groups' : 'permissions'}${
      id ? `/${id}` : ''
    }`;
    const method = remove ? 'DELETE' : id ? 'PATCH' : 'POST';
    const fingerprint = JSON.stringify([
      method,
      path,
      values,
      target.row?.version,
    ]);
    if (pending.current?.fingerprint !== fingerprint)
      pending.current = {
        fingerprint,
        key: `ui-permission-${Date.now()}-${Math.random()
          .toString(36)
          .slice(2)}`,
      };
    setSaving(true);
    setError(undefined);
    let metadataSaved = false;
    try {
      if (saveMetadata) {
        const result = await call<Permission>(
          base,
          path,
          method,
          remove ? undefined : values,
          target.row?.version,
          pending.current.key
        );
        if (!alive.current) return;
        if (!remove && target === editor && creatingWithResources) {
          associationContext.current = result.permissionId;
          pending.current = undefined;
          setEditor({ group: false, row: result });
          form.setFieldsValue(result);
          setChanged(false);
          setEditorTab(
            allowed('permissions.menus.write') ? 'menus' : 'interfaces'
          );
          load();
          return;
        }
        if (draft) {
          metadataSaved = true;
          setEditor({ group: false, row: result });
          setChanged(false);
        }
      }
      if (draft) {
        await call(
          base,
          `${path}/interfaces`,
          'PUT',
          { resourceIds: draft.resourceIds },
          draft.version,
          draft.mutationKey
        );
        if (!alive.current) return;
      }
      setEditor(undefined);
      clearBinding();
      setChanged(false);
      pending.current = undefined;
      if (target.group) await loadGroups();
      if (remove && target.group && id === selected) setSelected(undefined);
      else load();
    } catch (e) {
      if (metadataSaved) load();
      failure(
        metadataSaved
          ? { ...e, message: `权限资料已保存，接口关联保存失败：${e.message}` }
          : e
      );
    } finally {
      if (alive.current) {
        setSaving(false);
      }
    }
  };
  const groupPaths = useMemo(() => {
    const byId = new Map(groups.map((group) => [group.groupId, group]));
    const paths = new Map<string, { name: string; path: string }>();
    for (const group of groups) {
      const names: string[] = [];
      const seen = new Set<string>();
      let current: Group | undefined = group;
      while (current && !seen.has(current.groupId)) {
        seen.add(current.groupId);
        names.unshift(current.name);
        current = byId.get(current.parentGroupId);
      }
      paths.set(group.groupId, { name: group.name, path: names.join(' / ') });
    }
    return paths;
  }, [groups]);
  const options = groups.map((g) => ({
    value: g.groupId,
    label: groupPaths.get(g.groupId)?.path,
  }));
  const listError = error || groupError;
  const selectedGroup = groups.find((group) => group.groupId === selected);
  const columns: TableColumnProps<Permission>[] = [
    { title: '名称', dataIndex: 'name' },
    {
      title: '所属组',
      dataIndex: 'groupId',
      render: (id: string) => {
        const group = groupPaths.get(id);
        return <span title={group?.path}>{group?.name || '—'}</span>;
      },
    },
    { title: '标识', dataIndex: 'code' },
    {
      title: '访问方式',
      dataIndex: 'accessMode',
      render: (v) => enumLabels[v],
    },
    {
      title: '状态',
      dataIndex: 'status',
      render: (v) => enumLabels[v],
    },
    { title: '版本', dataIndex: 'version' },
    {
      title: '操作',
      render: (_, row: Permission) => (
        <Space>
          <Button
            disabled={!canOpen(false, row)}
            onClick={() => open(false, row)}
          >
            编辑
          </Button>
          <Button
            disabled={!allowed('permissions.delete')}
            status="danger"
            onClick={() =>
              Modal.confirm({
                title: '删除权限？',
                content: '仍被引用的权限不可删除。',
                onOk: () => save(true, { group: false, row }),
              })
            }
          >
            删除
          </Button>
        </Space>
      ),
    },
  ];
  const basicForm = (
    <Form
      form={form}
      disabled={
        requestBusy ||
        !editor ||
        !allowed(metadataAction(editor.group, !!editor.row))
      }
      layout="vertical"
      onValuesChange={() => setChanged(true)}
    >
      <Form.Item
        label="名称"
        field="name"
        rules={[{ required: true, maxLength: 200 }]}
      >
        <Input />
      </Form.Item>
      {editor?.group ? (
        <>
          <Form.Item label="父组" field="parentGroupId">
            <Select
              showSearch
              allowClear
              options={options.filter(
                (x) => x.value !== (editor.row as Group)?.groupId
              )}
            />
          </Form.Item>
          <Form.Item
            label="排序"
            field="sortOrder"
            rules={[{ required: true }]}
          >
            <InputNumber precision={0} />
          </Form.Item>
        </>
      ) : (
        <>
          <Form.Item
            label="稳定标识"
            field="code"
            rules={[
              {
                required: true,
                match: /^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$/,
              },
            ]}
          >
            <Input disabled={!!editor?.row} />
          </Form.Item>
          <Form.Item label="说明" field="description">
            <Input.TextArea maxLength={2000} />
          </Form.Item>
          {dataType === 'DATA' && (
            <>
              <Form.Item
                label="适用权限"
                field="dataScope.interfacePermissionIds"
                rules={[
                  {
                    required: true,
                    type: 'array',
                    minLength: 1,
                    message: '请选择至少一个权限',
                  },
                ]}
              >
                <DataInterfacePicker
                  base={base}
                  groups={groups}
                  disabled={
                    requestBusy ||
                    !allowed(metadataAction(false, !!editor?.row))
                  }
                />
              </Form.Item>
              <Form.Item
                label="记录范围"
                field="dataScope.scopePreset"
                rules={[{ required: true }]}
              >
                <Select
                  options={scope.options}
                />
              </Form.Item>
              <Form.Item noStyle shouldUpdate>
                {() =>
                  [
                    'SPECIFIED_DEPARTMENTS',
                    'PLATFORM_SPECIFIED_SUBTREES',
                  ].includes(form.getFieldValue('dataScope.scopePreset')) && (
                    <>
                      {departmentsError && (
                        <Alert type="error" content={departmentsError} />
                      )}
                      <Form.Item
                        label="指定部门"
                        field="dataScope.departmentIds"
                        rules={[
                          {
                            required: true,
                            type: 'array',
                            minLength: 1,
                            message: '至少选择一个有效部门',
                          },
                          {
                            validator: (ids, callback) => {
                              if (
                                !Array.isArray(ids) ||
                                ids.some(
                                  (id) =>
                                    !departments.some((d) => d.value === id)
                                )
                              )
                                callback('请移除不可用的部门并重新选择');
                              else callback();
                            },
                          },
                        ]}
                      >
                        <Select
                          mode="multiple"
                          options={departments}
                          disabled={requestBusy || !!departmentsError}
                          allowClear
                          placeholder="仅授权选中节点，不自动包含下级"
                        />
                      </Form.Item>
                    </>
                  )
                }
              </Form.Item>
            </>
          )}
          <Form.Item
            label="所属组"
            field="groupId"
            rules={[{ required: true }]}
          >
            <Select showSearch options={options} />
          </Form.Item>
          <Form.Item
            label="访问方式"
            field="accessMode"
            rules={[{ required: true }]}
          >
            <Select
              disabled={
                dataType === 'DATA' &&
                (!editor?.row ||
                  (editor.row as Permission).accessMode === 'AUTHORIZED')
              }
              options={enumOptions(
                dataType === 'DATA'
                  ? Array.from(
                      new Set([
                        'AUTHORIZED',
                        (editor?.row as Permission)?.accessMode || 'AUTHORIZED',
                      ])
                    )
                  : ['AUTHORIZED', 'AUTHENTICATED', 'PUBLIC']
              )}
            />
          </Form.Item>
          <Form.Item label="状态" field="status" rules={[{ required: true }]}>
            <Select options={enumOptions(['ACTIVE', 'DISABLED'])} />
          </Form.Item>
        </>
      )}
    </Form>
  );
  // Mount the first tab immediately so its rows load alongside groups and grants.
  const initializing = useInitialLoading(
    checking || loadingGroups || (!tableReady && !accessDenied)
  );
  const content = (
    <Card title="权限管理" style={initializing ? { display: 'none' } : undefined}>
      <Prompt
        when={hasUnsaved || requestBusy}
        message={() => (requestBusy ? false : '放弃未保存修改？')}
      />
      {listError && (
        <Alert
          type="error"
          content={`${listError.status || '网络错误'}：${listError.message} ${
            listError.requestId || ''
          }`}
          style={{ marginBottom: 16 }}
        />
      )}
      <Space wrap>
        <Button
          type="primary"
          onClick={() => open(false)}
          disabled={
            requestBusy || !groups.length || !allowed('permissions.create')
          }
        >
          {activeType === 'DATA' ? '新建数据范围' : '新建权限'}
        </Button>
        <Button
          onClick={() => {
            setError(undefined);
            loadGroups();
            load();
          }}
          disabled={requestBusy}
        >
          刷新
        </Button>
        <Input
          aria-label="权限名称筛选"
          placeholder="权限名称"
          onChange={(v) => setFilter((q) => ({ ...q, name: v }))}
        />
        {['status', 'accessMode'].map((k) => (
          <Select
            key={k}
            aria-label={filterLabels[k]}
            placeholder={filterLabels[k]}
            allowClear
            style={{ width: 160 }}
            options={k === 'status' ? states.options : modes.options}
            onChange={(v) =>
              setFilter((q) => {
                const n = { ...q };
                if (v) n[k] = v;
                else delete n[k];
                return n;
              })
            }
          />
        ))}
      </Space>
      <div className={treeStyles.workspace}>
        <PermissionGroupTree
          groups={groups}
          selected={selectedGroup}
          onSelect={setSelected}
          management={{
            onCreate: () => open(true),
            canCreate: !requestBusy && allowed('groups.create'),
          }}
          loading={loadingGroups}
        />
        <div className={treeStyles.permissionTables}>
          {selectedGroup && (
            <header className={treeStyles.groupHeader}>
              <h3 title={selectedGroup.name}>{selectedGroup.name}</h3>
              <Button
                size="mini"
                disabled={requestBusy || !allowed('groups.update')}
                onClick={() => open(true, selectedGroup)}
              >
                编辑组
              </Button>
              <Button
                size="mini"
                status="danger"
                disabled={requestBusy || !allowed('groups.delete')}
                onClick={() =>
                  Modal.confirm({
                    title: '删除空权限组？',
                    content: selectedGroup.name,
                    onOk: () => save(true, { group: true, row: selectedGroup }),
                  })
                }
              >
                删除组
              </Button>
            </header>
          )}
          {!accessDenied && (
            <Tabs activeTab={activeType} onChange={setActiveType}>
              {permissionTypes.map((type) => (
                <Tabs.TabPane key={type} title={enumLabels[type]}>
                  <PermissionTable
                    key={JSON.stringify([base, query, revision])}
                    base={base}
                    type={type}
                    query={query}
                    columns={columns}
                    onAccessError={failure}
                    onReady={markTableReady}
                  />
                </Tabs.TabPane>
              ))}
            </Tabs>
          )}
        </div>
      </div>
      <Modal
        style={{
          width:
            dataType === 'DATA' || (!editor?.group && !!editor?.row)
              ? 1040
              : 720,
          maxWidth: 'calc(100vw - 32px)',
        }}
        title={
          editor?.group ? '权限组' : dataType === 'DATA' ? '数据范围' : '权限'
        }
        visible={!!editor}
        okText={creatingWithResources ? '保存并配置资源' : undefined}
        confirmLoading={saving}
        okButtonProps={{
          disabled:
            bindingBusy ||
            bindingDirty ||
            !editor ||
            (!allowed(metadataAction(editor.group, !!editor.row)) &&
              !(interfaceDraft && allowed('permissions.interfaces.write'))),
        }}
        cancelButtonProps={{ disabled: requestBusy }}
        maskClosable={!requestBusy}
        closable={!requestBusy}
        onOk={() => save()}
        onCancel={() => {
          if (
            !requestBusy &&
            (!hasUnsaved || window.confirm('放弃未保存修改？'))
          ) {
            setEditor(undefined);
            clearBinding();
            setChanged(false);
          }
        }}
        unmountOnExit
      >
        <div style={{ maxHeight: '70vh', overflowY: 'auto' }}>
          {error && (
            <Alert
              type="error"
              content={`${error.status}：${error.message}`}
              style={{ marginBottom: 12 }}
            />
          )}
          {bindingDirty && (
            <Alert
              content="请先在“菜单资源”页保存或还原勾选，再确认权限修改。"
              style={{ marginBottom: 12 }}
            />
          )}
          {editor && !editor.group && dataType !== 'DATA' ? (
            <Tabs
              activeTab={editorTab}
              onChange={setEditorTab}
              lazyload
              destroyOnHide={false}
            >
              <Tabs.TabPane key="basic" title="基本信息">
                {basicForm}
              </Tabs.TabPane>
              <Tabs.TabPane key="menus" title="菜单资源" disabled={!bindingKey}>
                {bindingKey && (
                  <MenuPermissionBindings
                    key={bindingKey}
                    domain={domain}
                    permissionId={bindingKey}
                    version={editor.row.version}
                    onSaved={load}
                    onDirtyChange={onBindingDirty}
                    onBusyChange={onBindingBusy}
                    disabled={saving || !allowed('permissions.menus.write')}
                  />
                )}
              </Tabs.TabPane>
              <Tabs.TabPane
                key="interfaces"
                title="接口资源"
                disabled={!bindingKey}
              >
                {bindingKey && (
                  <InterfaceAssociationsEditor
                    key={bindingKey}
                    domain={domain}
                    permissionId={bindingKey}
                    draft={interfaceDraft}
                    onChange={setInterfaceDraft}
                    onBusyChange={setInterfaceBusy}
                    disabled={
                      saving || !allowed('permissions.interfaces.write')
                    }
                  />
                )}
              </Tabs.TabPane>
            </Tabs>
          ) : (
            basicForm
          )}
        </div>
      </Modal>
    </Card>
  );
  return (
    <>
      {initializing && <AppLoading fullScreen={false} />}
      {content}
    </>
  );
}
