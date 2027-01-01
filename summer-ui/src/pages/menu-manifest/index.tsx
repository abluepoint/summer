import AppLoading from '@/components/AppLoading';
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
  Message,
  Modal,
  Space,
  Table,
  TableColumnProps,
  Typography,
  Tag,
} from '@arco-design/web-react';
import { useHistory } from 'react-router-dom';
import { useSelector } from 'react-redux';
import { isAuthRedirecting } from '@/auth/oidc';
import { useInterfaceOperations } from '@/auth/useInterfaceOperations';
import {
  PinnedListFilter,
  usePinnedListFilter,
} from '@/components/PinnedListFilter';
import { MenuManifest, VisibleMenuItem } from '@/menu/api';
import useMobileViewport from '@/hooks/useMobileViewport';
import { menuTitleKey } from '@/menu/access';
import type { MenuGroup } from '@/menu/manifest';
import { businessMenuClientCode, menuClientCode } from '@/menu/client';
import { resolveMenuIcon } from '@/menu/icons';
import { GlobalState } from '@/store';
import { getPlatformManifest, MenuError, savePlatformManifest } from './api';

import useActiveEnterprise, {
  activeEnterpriseSelection,
} from '@/hooks/useActiveEnterprise';
import { requestMenuRefresh } from '@/menu/refresh';
import useLocale from '@/utils/useLocale';
import { menuTree, MenuNode } from '@/menu/tree';
import { GroupForm, MenuFields, MenuForm } from './MenuForm';
import {
  CatalogRow,
  expandedMenuKeys,
  menuCatalog,
  revealMenu,
} from './catalog';
import styles from './style.module.less';

type Editor =
  | {
      kind: 'group';
      original?: MenuGroup;
      initial: MenuGroup;
      draft: MenuGroup;
    }
  | {
      kind: 'menu';
      original?: VisibleMenuItem;
      initial: MenuFields;
      draft: MenuFields;
    };
export default function MenuManifestPage() {
  const router = useHistory();
  const mobile = useMobileViewport();
  const subject = useSelector((state: GlobalState) => state.userInfo?.subject);
  const { setBusy, setDirty } = useActiveEnterprise();
  const { actions: operations, pending: checking } = useInterfaceOperations({ kind: 'PLATFORM' }, [
    'menu.manifest.write',
  ]);
  const canPublish = operations['menu.manifest.write'] === true;
  const [manifest, setManifest] = useState<MenuManifest | null>(null);
  const [collapsed, setCollapsed] = useState(() => new Set<string>());
  const [error, setError] = useState<MenuError | null>(null);
  const [loading, setLoading] = useState(false);
  const [saving, setSaving] = useState(false);
  const request = useRef(0);
  const mutation = useRef<{ payload: string; key: string } | null>(null);
  const [editor, setEditor] = useState<Editor | null>(null);
  const [deleting, setDeleting] = useState<VisibleMenuItem | MenuGroup | null>(
    null
  );
  const locale = useLocale();
  const menuName = (item: VisibleMenuItem): string => {
    const key = menuTitleKey(item);
    return typeof locale[key] === 'string' ? locale[key] : key;
  };
  const editorDirty =
    editor && JSON.stringify(editor.draft) !== JSON.stringify(editor.initial);
  const dirty = Boolean(editorDirty);
  useEffect(() => setDirty(Boolean(dirty)), [dirty, setDirty]);
  useEffect(() => setBusy(saving), [saving, setBusy]);
  useEffect(() => {
    if (!dirty && !saving) return undefined;
    const unblock = router.block(() =>
      isAuthRedirecting()
        ? undefined
        : saving
        ? false
        : '菜单有未保存修改，确认离开？'
    );
    const guard = (event: BeforeUnloadEvent) => {
      if (!isAuthRedirecting()) {
        event.preventDefault();
        event.returnValue = '';
      }
    };
    window.addEventListener('beforeunload', guard);
    return () => {
      unblock();
      window.removeEventListener('beforeunload', guard);
    };
  }, [dirty, saving, router]);
  const load = useCallback(() => {
    const id = ++request.current;
    setError(null);
    setLoading(true);
    return getPlatformManifest()
      .then((data) => {
        if (id !== request.current) return;
        setManifest(data);
      })
      .catch((failure) => {
        if (id === request.current) {
          setManifest(null);
          setError(failure);
        }
      })
      .finally(() => {
        if (id === request.current) setLoading(false);
      });
  }, []);
  useEffect(() => {
    const generation = request;
    setManifest(null);
    load();
    return () => {
      generation.current++;
    };
  }, [load]);
  const discard = (action: () => void) => {
    if (saving) return;
    if (!dirty) action();
    else
      Modal.confirm({
        title: '放弃未保存的菜单修改？',
        okText: '放弃修改',
        cancelText: '继续编辑',
        onOk: action,
      });
  };
  function keyFor(payload: unknown) {
    const text = JSON.stringify(payload);
    if (mutation.current?.payload !== text)
      mutation.current = {
        payload: text,
        key: `menu-${Date.now()}-${Math.random().toString(36).slice(2)}`,
      };
    return mutation.current.key;
  }
  async function persist(
    items: VisibleMenuItem[],
    message: string,
    nextGroups = manifest?.groups
  ) {
    if (!canPublish || !manifest || saving || loading) return;
    const version = manifest.manifestVersion;
    const body = {
      manifestVersion: version + 1,
      groups: nextGroups,
      layoutVersions: Object.fromEntries(
        manifest.items.map((item) => [item.menuId, item.version])
      ),
      items: items.map(
        ({
          menuId,
          parentMenuId,
          path,
          titleKey,
          iconKey,
          sortOrder,
          clientCode,
          groupId,
          enabled,
          capabilityCode,
        }) => ({
          menuId,
          parentMenuId,
          path,
          titleKey,
          iconKey,
          sortOrder,
          clientCode,
          groupId,
          enabled,
          ...(capabilityCode ? { capabilityCode } : {}),
        })
      ),
    };
    const generation = request.current;
    const context = activeEnterpriseSelection.getSnapshot().contextVersion;
    setSaving(true);
    setError(null);
    try {
      const saved = await savePlatformManifest(
        body,
        version,
        keyFor([version, body])
      );
      if (request.current !== generation) return;
      setManifest({
        ...saved,
        clientOptions: saved.clientOptions ?? manifest.clientOptions,
      });
      if (editor?.kind === 'menu') {
        const id = editor.draft.menuId.trim();
        setCollapsed((prev) => revealMenu(saved.items, id, prev));
      }
      requestMenuRefresh(context);
      setEditor(null);
      setDeleting(null);
      Message.success(message);
    } catch (failure) {
      if (request.current === generation) setError(failure);
    } finally {
      if (request.current === generation) setSaving(false);
    }
  }
  function openEditor(original?: VisibleMenuItem) {
    setError(null);
    const initial: MenuFields = original
      ? {
          menuId: original.menuId,
          titleKey: menuName(original),
          parentMenuId: original.parentMenuId,
          groupId: original.groupId,
          iconKey: original.iconKey ?? '',
          clientCode: original.clientCode || menuClientCode,
          enabled: original.enabled,
          sortOrder: original.sortOrder,
        }
      : {
          menuId: '',
          titleKey: '',
          parentMenuId: '',
          groupId: null,
          iconKey: '',
          enabled: true,
          sortOrder: 0,
          clientCode: defaultClient,
        };
    setEditor({ kind: 'menu', original, initial, draft: initial });
  }
  function openGroup(original?: MenuGroup) {
    setError(null);
    const initial = original || {
      groupId: crypto.getRandomValues(new Uint32Array(4)).join('-'),
      clientCode: defaultClient,
      name: '',
      sortOrder: 0,
    };
    setEditor({ kind: 'group', original, initial, draft: initial });
  }
  function invalid(message: string) {
    setError({ status: 0, code: 'INVALID_INPUT', requestId: '', message });
  }
  function saveGroup(draft: MenuGroup, existing: boolean) {
    const name = draft.name.trim();
    if (!name) return invalid('请填写分组名称');
    if (!draft.clientCode) return invalid('请选择所属客户端');
    if (!Number.isSafeInteger(draft.sortOrder) || draft.sortOrder < 0)
      return invalid('排序必须是非负整数');
    if (
      groups.some(
        (group) =>
          group.groupId !== draft.groupId &&
          group.clientCode === draft.clientCode &&
          group.name.toLowerCase() === name.toLowerCase()
      )
    )
      return invalid('同一客户端的分组名称不能重复');
    const saved = { ...draft, name };
    const updated = existing
      ? groups.map((group) => (group.groupId === saved.groupId ? saved : group))
      : [...groups, saved];
    persist(items, existing ? '分组已修改' : '分组已新增', updated);
  }
  function submitEditor() {
    if (editor.kind === 'group')
      return saveGroup(editor.draft, !!editor.original);
    const { draft, original, initial } = editor;
    const id = draft.menuId.trim();
    const title = draft.titleKey.trim();
    let message = '';
    if (!title) message = '请填写菜单名称';
    else if (
      !/^[A-Za-z0-9._:-]+(?:\/[A-Za-z0-9._:-]+)*$/.test(id) ||
      id.split('/').includes('..')
    )
      message = '请填写有效的菜单 ID';
    else if (!original && manifest.items.some((item) => item.menuId === id))
      message = '菜单 ID 已存在';
    else if (!draft.clientCode) message = '请选择所属客户端';
    else if (!Number.isSafeInteger(draft.sortOrder) || draft.sortOrder < 0)
      message = '排序必须是非负整数';
    if (message) return invalid(message);
    const item: VisibleMenuItem = {
      version: 1,
      actions: [],
      ...original,
      ...draft,
      menuId: id,
      path: '/' + id,
      titleKey:
        original && title === initial.titleKey ? original.titleKey : title,
      iconKey: showIcon(draft) ? draft.iconKey : initial.iconKey,
      parentMenuId: draft.parentMenuId || undefined,
    };
    const nextItems = original
      ? manifest.items.map((row) => (row.menuId === id ? item : row))
      : [...manifest.items, item];
    persist(nextItems, original ? '菜单已修改' : '菜单已新建');
  }
  function closeEditor() {
    if (saving) return;
    const close = () => {
      setEditor(null);
      setError(null);
    };
    if (editorDirty)
      Modal.confirm({
        title: '放弃本次菜单修改？',
        okText: '放弃修改',
        cancelText: '继续编辑',
        onOk: close,
      });
    else close();
  }
  const failure =
    error &&
    `${
      error.code === 'DOMAIN_NOT_MANAGED'
        ? error.message
        : error.status === 403
        ? '无权管理菜单'
        : error.status === 409 || error.status === 412
        ? '菜单已被修改，请重新加载后重试'
        : error.message || '菜单清单加载失败'
    }${error.requestId ? ` (${error.requestId})` : ''}`;
  const clients = manifest?.clientOptions || [];
  const items = manifest?.items || [];
  const groups = manifest?.groups || [];
  const clientLabels = new Map(
    clients.map(({ value, label }) => [value, label])
  );
  for (const item of [...items, ...groups]) {
    const code = item.clientCode || menuClientCode;
    if (!clientLabels.has(code)) clientLabels.set(code, code);
  }
  const clientName = (record: VisibleMenuItem | MenuGroup) =>
    clientLabels.get(record.clientCode || menuClientCode);
  const { active: activeClient, toolbar } = usePinnedListFilter(
    Array.from(clientLabels, ([id, name]) => ({ id, name })),
    subject ? `platform.menuManifest.visibleClients.${subject}` : undefined,
    '全部客户端'
  );
  const defaultClient =
    clients.find((c) => c.enabled && c.value === activeClient?.id)?.value ||
    clients.find((c) => c.enabled)?.value;
  const catalog = useMemo(
    () =>
      menuCatalog(
        manifest?.items || [],
        manifest?.groups || [],
        activeClient?.id
      ),
    [manifest, activeClient?.id]
  );
  const byId = new Map(items.map((item) => [item.menuId, item]));
  const root = (item: MenuFields) =>
    !item.parentMenuId ||
    (byId.get(item.parentMenuId)?.clientCode || menuClientCode) !==
      (item.clientCode || menuClientCode);
  const showIcon = (item: MenuFields) =>
    root(item) ||
    (!!businessMenuClientCode && item.clientCode === businessMenuClientCode);
  const hasMenus = (group: MenuGroup) =>
    items.some((item) => item.groupId === group.groupId);
  const parents: { label: string; value: string }[] = [];
  function collectParents(nodes: MenuNode<VisibleMenuItem>[]) {
    for (const node of nodes) {
      if (editor.kind !== 'menu' || node.menuId === editor.original?.menuId)
        continue;
      if (
        (node.clientCode || menuClientCode) === editor.draft.clientCode ||
        node.menuId === editor.draft.parentMenuId
      )
        parents.push({ value: node.menuId, label: menuName(node) });
      if (node.children) collectParents(node.children);
    }
  }
  if (editor?.kind === 'menu') collectParents(menuTree(items));
  function confirmDelete(row: CatalogRow) {
    if (row.heading && hasMenus(row.heading)) {
      Message.warning('请先移出分组中的菜单');
      return;
    }
    if (
      row.item &&
      items.some((item) => item.parentMenuId === row.item.menuId)
    ) {
      Message.warning('请先移动或删除子菜单');
      return;
    }
    setError(null);
    setDeleting(row.heading || row.item);
  }
  function remove() {
    if ('menuId' in deleting)
      persist(
        items.filter((item) => item.menuId !== deleting.menuId),
        '菜单已删除'
      );
    else
      persist(
        items,
        '分组已删除',
        groups.filter((group) => group.groupId !== deleting.groupId)
      );
  }

  const recover = () =>
    discard(() => {
      setEditor(null);
      setDeleting(null);
      load();
    });
  const errorNotice = failure && (
    <Alert
      type="error"
      content={failure}
      style={{ marginBottom: 16 }}
      action={
        error.status === 409 || error.status === 412 || !manifest ? (
          <Button size="small" onClick={recover}>
            重新加载
          </Button>
        ) : undefined
      }
    />
  );
  const columns: TableColumnProps<CatalogRow>[] = [
    {
      key: 'name',
      title: '菜单名称',
      width: mobile ? undefined : 232,
      render: (_, { item, heading }) => {
        const showClient = mobile && !activeClient && clientLabels.size > 1;
        if (heading)
          return (
            <>
              <h2 id={'group-label-' + heading.groupId}>{heading.name}</h2>
              {showClient && (
                <small className={styles.client}>{clientName(heading)}</small>
              )}
            </>
          );
        const Icon =
          showIcon(item) && resolveMenuIcon(item.menuId, item.iconKey);
        return (
          <span className={styles.name}>
            {Icon && <Icon className={styles.icon} aria-hidden="true" />}
            <span>
              <span id={`menu-label-${item.menuId}`}>{menuName(item)}</span>
              {showClient && root(item) && !item.groupId && (
                <small className={styles.client}>{clientName(item)}</small>
              )}
            </span>
            {mobile && !item.enabled && <Tag>停用</Tag>}
          </span>
        );
      },
    },
    {
      title: '所属客户端',
      width: 134,
      render: (_, { item, heading }) => clientName(item || heading),
    },
    { title: '菜单 ID', dataIndex: 'item.menuId', ellipsis: true },
    { title: '路径', dataIndex: 'item.path', ellipsis: true },
    {
      title: '排序',
      render: (_, { item, heading }) => (item || heading).sortOrder,
      width: 72,
    },
    {
      title: '状态',
      width: 76,
      render: (_, { item }) =>
        item && (
          <Tag
            className={item.enabled ? styles.enabled : undefined}
            color={item.enabled ? 'green' : 'gray'}
          >
            {item.enabled ? '启用' : '停用'}
          </Tag>
        ),
    },
    {
      key: 'actions',
      title: '操作',
      width: mobile ? 98 : 166,
      render: (_, row) => {
        const reference = row.heading
          ? 'group-label-' + row.heading.groupId
          : 'menu-label-' + row.item.menuId;
        return (
          <Space size={mobile ? 0 : 8}>
            <Button
              type={mobile ? 'text' : 'secondary'}
              className={styles.action}
              aria-describedby={reference}
              disabled={!canPublish || saving || loading}
              onClick={() =>
                row.heading ? openGroup(row.heading) : openEditor(row.item)
              }
            >
              编辑
            </Button>
            <Button
              type={mobile ? 'text' : 'secondary'}
              className={styles.action}
              aria-describedby={reference}
              status="danger"
              disabled={!canPublish || saving || loading}
              onClick={() => confirmDelete(row)}
            >
              删除
            </Button>
          </Space>
        );
      },
    },
  ];
  if (checking || (!manifest && !error)) return <AppLoading fullScreen={false} />;
  return (
    <Card className={styles.catalog} title={<h1>菜单管理</h1>}>
      {!editor && !deleting && errorNotice}
      {manifest && (
        <PinnedListFilter
          kind="客户端"
          actionsLabel="菜单操作"
          selectProps={mobile ? { placeholder: '客户端' } : undefined}
          {...toolbar}
        >
          <Button
            disabled={!canPublish || saving || loading}
            onClick={() => openGroup()}
          >
            新增分组
          </Button>
          <Button
            type="primary"
            disabled={!canPublish || saving || loading}
            onClick={() => openEditor()}
          >
            新建菜单
          </Button>
        </PinnedListFilter>
      )}
      <Table<CatalogRow>
        key={manifest ? 'loaded:' + (activeClient?.id || '') : 'loading'}
        rowKey="key"
        rowClassName={(row) => (row.heading ? styles.heading : '')}
        loading={loading}
        data={catalog}
        expandedRowKeys={expandedMenuKeys(catalog, collapsed)}
        onExpand={(row, expanded) =>
          setCollapsed((prev) => {
            const next = new Set(prev);
            if (expanded) next.delete(row.key);
            else next.add(row.key);
            return next;
          })
        }
        indentSize={mobile ? 16 : 27}
        scroll={mobile ? undefined : { x: 1080 }}
        pagination={false}
        columns={
          mobile
            ? columns.filter(({ key }) => key === 'name' || key === 'actions')
            : columns
        }
      />
      {editor && (
        <Modal
          visible
          title={
            editor.kind === 'group'
              ? editor.original
                ? '编辑分组'
                : '新增分组'
              : editor.original
              ? '编辑菜单'
              : '新建菜单'
          }
          okText="保存"
          cancelText="取消"
          confirmLoading={saving}
          onOk={submitEditor}
          onCancel={closeEditor}
          style={{
            width: editor.kind === 'group' ? 460 : 720,
            maxWidth: 'calc(100vw - 32px)',
          }}
          maskClosable={!saving}
          closable={!saving}
          okButtonProps={{ disabled: !canPublish }}
          cancelButtonProps={{ disabled: saving }}
        >
          {errorNotice}
          <div style={{ maxHeight: '70vh', overflowY: 'auto' }}>
            {editor.kind === 'group' ? (
              <GroupForm
                value={editor.draft}
                clients={clients}
                hasMenus={hasMenus(editor.draft)}
                disabled={saving}
                onChange={(draft) => setEditor({ ...editor, draft })}
              />
            ) : (
              <>
                {editor.original?.menuId === 'roles' && (
                  <Typography.Paragraph>
                    平台角色管理和租户角色管理共用此菜单配置。
                  </Typography.Paragraph>
                )}
                <MenuForm
                  value={editor.draft}
                  existing={!!editor.original}
                  parents={parents}
                  groups={groups}
                  root={root(editor.draft)}
                  clients={clients}
                  showIcon={showIcon(editor.draft)}
                  disabled={saving}
                  onChange={(draft) => setEditor({ ...editor, draft })}
                />
              </>
            )}
          </div>
        </Modal>
      )}
      {deleting && (
        <Modal
          visible
          title={'menuId' in deleting ? '删除菜单' : '删除分组'}
          okText="删除"
          cancelText="取消"
          confirmLoading={saving}
          okButtonProps={{ status: 'danger', disabled: !canPublish }}
          cancelButtonProps={{ disabled: saving }}
          onCancel={() => {
            if (!saving) {
              setDeleting(null);
              setError(null);
            }
          }}
          onOk={remove}
        >
          {errorNotice}确认删除「
          {'menuId' in deleting ? menuName(deleting) : deleting.name}」？
          {'menuId' in deleting &&
            deleting.menuId === 'roles' &&
            '平台和租户的角色菜单入口将一并移除。'}
        </Modal>
      )}
    </Card>
  );
}
