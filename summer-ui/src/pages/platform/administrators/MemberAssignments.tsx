import { useBusinessDictionary } from '@/pages/dictionary/business';
import React, { useState } from 'react';
import listStyles from '@/pages/platform/list-scroll.module.less';
import {
  Alert,
  Button,
  Input,
  Modal,
  Space,
  Table,
} from '@arco-design/web-react';
import {
  PinnedListFilter,
  usePinnedListFilter,
} from '@/components/PinnedListFilter';
import { Person, RosterGroup } from '../directory';

export type MemberList = Omit<RosterGroup, 'description'> & {
  description?: string;
  disabled?: boolean;
};
export type MembershipChange = { list: MemberList; version: number } & (
  | { kind: 'add'; selected: string[] }
  | { kind: 'remove'; person: Person }
);

export default function MemberAssignments({
  lists,
  personLabel = '管理员',
  preferencePrefix = 'platform.administrators',
  onBusy,
  onDirty,
  kind,
  saveMembers,
  subject,
  assignments,
  people,
  version,
  canAssign,
  reload,
}: {
  lists: MemberList[];
  personLabel?: string;
  preferencePrefix?: string;
  onBusy?: (busy: boolean) => void;
  onDirty?: (dirty: boolean) => void;
  kind: '用户组' | '角色';
  saveMembers: (change: MembershipChange) => Promise<unknown>;
  subject: string;
  assignments?: Map<string, string[]>;
  people: Person[];
  version?: number;
  canAssign: boolean;
  reload: () => Promise<void>;
}) {
  const states = useBusinessDictionary('activation', { ACTIVE: '启用', DISABLED: '停用' });
  const storageKey =
    preferencePrefix +
    '.' +
    (kind === '角色' ? 'visibleRoles.' : 'visibleGroups.') +
    subject;
  const { active: activeList, toolbar } = usePinnedListFilter(lists, storageKey);
  const [draft, setDraft] = useState<MembershipChange>();
  const [search, setSearch] = useState('');
  const [page, setPage] = useState(1);
  const [failure, setFailure] = useState('');
  const [busy, setBusy] = useState(false);
  const members = new Set(activeList?.administrators);
  const memberColumns = [
    { title: '姓名', dataIndex: 'displayName' },
    { title: '账号', dataIndex: 'username' },
    {
      title: personLabel === '成员' ? '企业内状态' : '账号状态',
      render: (_, p: Person) => (p.active ? states.labels.ACTIVE : states.labels.DISABLED),
    },
  ];
  function open(list: MemberList, person?: Person) {
    if (version === undefined) return;
    setDraft(
      person
        ? { kind: 'remove', list, version, person }
        : { kind: 'add', list, version, selected: [] }
    );
    setPage(1);
    setSearch('');
    setFailure('');
  }
  const draftMembers = new Set(
    (kind === '角色' &&
      lists.find((list) => list.id === draft?.list.id)?.administrators) ||
      draft?.list.administrators ||
      []
  );
  const selected =
    draft?.kind === 'add'
      ? draft.selected.filter((name) => !draftMembers.has(name))
      : [];
  React.useEffect(() => {
    if (draft) onDirty?.(draft.kind === 'add' && draft.selected.length > 0);
  }, [draft, onDirty]);
  function close() {
    setDraft(undefined);
    onDirty?.(false);
  }
  async function save() {
    if (
      !draft ||
      busy ||
      !canAssign ||
      (draft.kind === 'add' && !selected.length)
    )
      return;
    setBusy(true);
    onBusy?.(true);
    setFailure('');
    try {
      await saveMembers(draft.kind === 'add' ? { ...draft, selected } : draft);
      await reload();
      close();
    } catch (e) {
      await reload();
      if (e.status === 409 || e.status === 412) {
        setFailure('名单已变化，请关闭弹窗后重新操作');
      } else {
        setFailure(e.message || '更新成员失败，请重试');
      }
    } finally {
      setBusy(false);
      onBusy?.(false);
    }
  }
  const term = search.trim().toLowerCase();
  const candidates =
    draft?.kind === 'add'
      ? people.filter(
          (p) =>
            p.active &&
            !draftMembers.has(p.username) &&
            (p.username + ' ' + p.displayName).toLowerCase().includes(term)
        )
      : [];
  return (
    <>
      <PinnedListFilter kind={kind} actionsLabel="成员名单操作" {...toolbar}>
        {canAssign && (
          <Button
            disabled={!activeList || activeList.disabled}
            onClick={() => open(activeList)}
          >
            分配{personLabel}
          </Button>
        )}
        <Button onClick={reload}>刷新</Button>
      </PinnedListFilter>
      {activeList?.description && <p>{activeList.description}</p>}
      <Table
        className={listStyles.listScroll}
        key={activeList?.id}
        rowKey="username"
        data={people.filter((p) => members.has(p.username))}
        noDataElement={
          !lists.length
            ? '暂无' + kind
            : activeList
            ? '暂无' + personLabel
            : '请选择' + kind
        }
        pagination={{ pageSize: 20, showTotal: true }}
        scroll={{ x: 760 }}
        columns={[
          ...memberColumns,
          ...(assignments
            ? [
                {
                  title: '分配角色',
                  render: (_, p: Person) =>
                    assignments.get(p.username)?.join('、') || '—',
                },
              ]
            : []),
          ...(canAssign && activeList
            ? [
                {
                  title: '操作',
                  render: (_, person: Person) => (
                    <Button
                      status="danger"
                      disabled={kind === '角色' && !person.active}
                      onClick={() => open(activeList, person)}
                    >
                      移出{kind}
                    </Button>
                  ),
                },
              ]
            : []),
        ]}
      />
      <Modal
        visible={!!draft}
        title={
          (draft?.kind === 'remove'
            ? '移出' + kind + ' · '
            : '分配' + personLabel + ' · ') + (draft?.list.name || '')
        }
        okText={draft?.kind === 'remove' ? '确认移出' : '确认分配'}
        cancelButtonProps={{ autoFocus: draft?.kind === 'remove' }}
        okButtonProps={{
          disabled: !canAssign || (draft?.kind === 'add' && !selected.length),
          status: draft?.kind === 'remove' ? 'danger' : 'default',
        }}
        confirmLoading={busy}
        onCancel={() => !busy && close()}
        onOk={save}
      >
        {draft?.kind === 'remove' && (
          <p>
            确认将 {draft.person.displayName}（{draft.person.username}）移出“
            {draft.list.name}”{kind === '角色' ? '的直接分配名单' : ''}？
          </p>
        )}
        {draft?.kind === 'add' && (
          <Space direction="vertical" style={{ width: '100%' }}>
            <Input.Search
              aria-label={'搜索候选' + personLabel}
              placeholder="搜索姓名或账号"
              allowClear
              value={search}
              onChange={(v) => {
                setSearch(v);
                setPage(1);
              }}
            />
            <span role="status">已选 {selected.length} 人</span>
            <Table
              rowKey="username"
              size="small"
              data={candidates}
              noDataElement={
                term ? '没有匹配的' + personLabel : '暂无可分配的' + personLabel
              }
              rowSelection={{
                type: 'checkbox',
                selectedRowKeys: selected,
                checkCrossPage: true,
                preserveSelectedRowKeys: true,
                checkboxProps: (p) => ({
                  disabled: busy,
                  'aria-label': '选择 ' + p.username,
                }),
                onChange: (keys) =>
                  setDraft({ ...draft, selected: keys.map(String) }),
              }}
              pagination={{ current: page, pageSize: 10, onChange: setPage }}
              columns={memberColumns}
            />
          </Space>
        )}
        {failure && <Alert type="error" content={failure} />}
      </Modal>
    </>
  );
}
