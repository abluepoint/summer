import { activeEnterpriseSelection } from '@/hooks/useActiveEnterprise';
import { requestMenuRefresh } from '@/menu/refresh';
import React, { useEffect, useMemo, useRef, useState } from 'react';
import { Alert, Button, Space, Tree } from '@arco-design/web-react';
import treeStyles from './permission-group-tree.module.less';
import { menuTree } from '@/menu/tree';
import useLocale from '@/utils/useLocale';
import { call, PermissionAssociationProps } from '../api';

type Binding = { resourceIds: string[]; version: number };
type Menu = { menuId: string; parentMenuId?: string; titleKey: string };
function indexMenuBranches(menus: Menu[]) {
  const byId = new Map(menus.map((menu) => [menu.menuId, menu]));
  const branches = new Map(menus.map((menu) => [menu.menuId, [] as string[]]));
  for (const menu of menus) {
    const visited = new Set<string>();
    let node = menu;
    while (node && !visited.has(node.menuId)) {
      visited.add(node.menuId);
      branches.get(node.menuId).push(menu.menuId);
      node = byId.get(node.parentMenuId);
    }
  }
  return { byId, branches };
}

/** The relationship ETag is independent of the parent permission's version. */
export default function MenuPermissionBindings({
  domain,
  permissionId,
  version,
  onSaved,
  onDirtyChange,
  onBusyChange,
  disabled = false,
}: PermissionAssociationProps) {
  const locale = useLocale();
  const base =
    domain.kind === 'PLATFORM'
      ? '/api/v1/platform'
      : `/api/v1/enterprises/${encodeURIComponent(domain.id)}`;
  const [menus, setMenus] = useState<Menu[]>([]);
  const [selected, setSelected] = useState<string[]>([]);
  const { byId, branches } = useMemo(() => indexMenuBranches(menus), [menus]);
  const selectedIds = new Set(selected);

  function selectBranch(menu: Menu, select: boolean) {
    setSelected((current) => {
      const next = new Set(current);
      for (const id of branches.get(menu.menuId)) {
        if (select) next.add(id);
        else next.delete(id);
      }
      let parent = byId.get(menu.parentMenuId);
      const visited = new Set<string>();
      while (parent && !visited.has(parent.menuId)) {
        const id = parent.menuId;
        visited.add(id);
        if (select) next.add(id);
        else if (
          !branches.get(id).some((child) => child !== id && next.has(child))
        )
          next.delete(id);
        parent = byId.get(parent.parentMenuId);
      }
      return Array.from(next);
    });
  }

  const baseline = useRef('[]');
  const [etag, setEtag] = useState<number>();
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const generation = useRef(0);
  const contextVersion = activeEnterpriseSelection.getSnapshot().contextVersion;
  const mutation = useRef<{ fingerprint: string; key: string }>();
  useEffect(() => {
    const current = ++generation.current;
    baseline.current = '[]';
    mutation.current = undefined;
    setMenus([]);
    setSelected([]);
    setEtag(undefined);
    setError('');
    setBusy(true);
    Promise.all([
      call<{ items: Menu[] }>(base, '/authorization/menu-directory'),
      call<Binding>(
        base,
        `/permissions/${encodeURIComponent(permissionId)}/menus`
      ),
    ])
      .then(([directory, binding]) => {
        if (
          current !== generation.current ||
          contextVersion !==
            activeEnterpriseSelection.getSnapshot().contextVersion
        )
          return;
        setMenus([
          ...directory.items,
          ...binding.resourceIds
            .filter((id) => !directory.items.some((item) => item.menuId === id))
            .map((menuId) => ({
              menuId,
              titleKey: '不在当前清单（可取消关联）',
            })),
        ]);
        baseline.current = JSON.stringify([...binding.resourceIds].sort());
        setSelected(binding.resourceIds);
        setEtag(binding.version);
      })
      .catch((e) => {
        if (current === generation.current)
          setError(e.message || '菜单关联读取失败');
      })
      .finally(() => {
        if (
          current === generation.current &&
          contextVersion ===
            activeEnterpriseSelection.getSnapshot().contextVersion
        )
          setBusy(false);
      });
    return () => {
      generation.current++;
    };
  }, [base, permissionId, version, contextVersion]);
  useEffect(() => {
    onDirtyChange?.(JSON.stringify([...selected].sort()) !== baseline.current);
  }, [selected, onDirtyChange]);
  useEffect(() => {
    onBusyChange?.(busy);
  }, [busy, onBusyChange]);
  useEffect(
    () => () => {
      onDirtyChange?.(false);
      onBusyChange?.(false);
    },
    [onDirtyChange, onBusyChange]
  );
  async function save() {
    if (disabled || busy || etag === undefined) return;
    const current = generation.current;
    const contextVersion =
      activeEnterpriseSelection.getSnapshot().contextVersion;
    const fingerprint = JSON.stringify([
      base,
      permissionId,
      etag,
      [...selected].sort(),
    ]);
    if (mutation.current?.fingerprint !== fingerprint)
      mutation.current = {
        fingerprint,
        key: `menu-bind-${Date.now()}-${Math.random().toString(36).slice(2)}`,
      };
    setBusy(true);
    setError('');
    try {
      const result = await call<Binding>(
        base,
        `/permissions/${encodeURIComponent(permissionId)}/menus`,
        'PUT',
        { menuIds: selected },
        etag,
        mutation.current.key
      );
      if (
        current !== generation.current ||
        contextVersion !==
          activeEnterpriseSelection.getSnapshot().contextVersion
      )
        return;
      baseline.current = JSON.stringify([...result.resourceIds].sort());
      setSelected(result.resourceIds);
      setEtag(result.version);
      mutation.current = undefined;
      requestMenuRefresh(contextVersion);
      onSaved();
    } catch (e) {
      if (current === generation.current)
        setError(e.message || '菜单关联保存失败');
    } finally {
      if (
        current === generation.current &&
        contextVersion ===
          activeEnterpriseSelection.getSnapshot().contextVersion
      )
        setBusy(false);
    }
  }
  return (
    <Space direction="vertical" style={{ width: '100%' }}>
      {error && <Alert type="error" content={error} />}
      {etag !== undefined && (
        <Tree
          aria-label="菜单树"
          selectable={false}
          defaultExpandedKeys={menus
            .filter((menu) => menu.parentMenuId)
            .map((menu) => menu.parentMenuId)}
          treeData={menuTree(
            menus.map((menu) => {
              const branch = branches.get(menu.menuId);
              const full = branch.every((id) => selectedIds.has(id));
              const partial = !full && branch.some((id) => selectedIds.has(id));
              return {
                ...menu,
                key: menu.menuId,
                title: (
                  <label className={treeStyles.menuCheck}>
                    <input
                      type="checkbox"
                      checked={selectedIds.has(menu.menuId)}
                      ref={(input) => {
                        if (input) input.indeterminate = partial;
                      }}
                      disabled={disabled || busy}
                      onChange={() => selectBranch(menu, !full)}
                    />
                    {locale[menu.titleKey] || menu.titleKey} ({menu.menuId})
                  </label>
                ),
              };
            })
          )}
        />
      )}
      <Button
        onClick={save}
        loading={busy}
        disabled={disabled || etag === undefined}
      >
        保存菜单关联
      </Button>
    </Space>
  );
}
