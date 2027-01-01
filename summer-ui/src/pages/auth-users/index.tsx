import useInitialLoading from '@/hooks/useInitialLoading';
import AppLoading from '@/components/AppLoading';
import { useBusinessDictionary } from '@/pages/dictionary/business';
import React, { useCallback, useEffect, useRef, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Drawer,
  Form,
  Input,
  Modal,
  Select,
  Space,
  Table,
  Tag,
} from '@arco-design/web-react';
import { useSelector } from 'react-redux';
import { useHistory } from 'react-router-dom';
import { isAuthRedirecting } from '@/auth/oidc';
import { useInterfaceOperations } from '@/auth/useInterfaceOperations';
import type { GlobalState } from '@/store';
import {
  AuthUser,
  CreateUser,
  UserFailure,
  createUser,
  listUsers,
  setUserActive,
} from './api';
import PlatformUserManagement, {
  IdentityTag,
  useIdentityStatuses,
  listIdentityQueue,
  managementActions,
} from './management';
const userActions = [
  ...managementActions,
  'identity.users.create',
  'identity.users.write',
];
const platformDomain = { kind: 'PLATFORM' as const };
const empty: CreateUser = { username: '', password: '' };
export default function AuthUsersPage() {
  const identities = useIdentityStatuses();
  const states = useBusinessDictionary('activation', { ACTIVE: '启用', DISABLED: '停用' });
  const router = useHistory();
  const subject = useSelector((state: GlobalState) => state.userInfo?.subject);
  const alive = useRef(true);
  const read = useRef(0);
  const writing = useRef(false);
  const [rows, setRows] = useState<AuthUser[]>([]);
  const [query, setQuery] = useState('');
  const [status, setStatus] = useState('');
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const { actions: qualification, pending: checking } = useInterfaceOperations(platformDomain, userActions);
  const [blocked, setBlocked] = useState(false);
  const [selected, setSelected] = useState<{ username: string; tab: string }>();
  const [identityStatus, setIdentityStatus] = useState('');
  const [queue, setQueue] =
    useState<Awaited<ReturnType<typeof listIdentityQueue>>>();
  const [queueError, setQueueError] = useState(false);
  const [queueRefresh, refreshQueue] = useState(0);
  const canReview = qualification['identity.platform.identityQueue'] === true;
  const canView = [
    'profile',
    'contacts',
    'resetPassword',
    'sessions',
    'identityQueue',
  ].some((action) => qualification['identity.platform.' + action] === true);
  useEffect(() => {
    let current = true;
    setQueue(undefined);
    setQueueError(false);
    if (canReview)
      listIdentityQueue()
        .then((items) => {
          if (current) setQueue(items);
        })
        .catch(() => {
          if (current) setQueueError(true);
        });
    return () => {
      current = false;
    };
  }, [canReview, queueRefresh]);
  useEffect(() => setBlocked(false), [qualification]);
  const canWrite = !blocked && qualification['identity.users.write'] === true;
  const canCreate = !blocked && qualification['identity.users.create'] === true;
  const [visible, setVisible] = useState(false);
  const [form, setForm] = useState<CreateUser>(empty);
  const [error, setError] = useState<UserFailure | null>(null);
  const [validation, setValidation] = useState('');
  const dirty = visible && Boolean(form.username || form.password);
  useEffect(() => {
    alive.current = true;
    return () => {
      alive.current = false;
    };
  }, []);
  const load = useCallback(() => {
    const id = ++read.current;
    setLoading(true);
    setError(null);
    return listUsers()
      .then((data) => {
        if (alive.current && id === read.current) setRows(data);
      })
      .catch((failure) => {
        if (alive.current && id === read.current) {
          setRows([]);
          setError(failure);
        }
      })
      .finally(() => {
        if (alive.current && id === read.current) setLoading(false);
      });
  }, []);
  useEffect(() => {
    load();
  }, [load]);
  useEffect(() => {
    if (!dirty && !saving) return undefined;
    const unblock = router.block(() =>
      isAuthRedirecting()
        ? undefined
        : saving
        ? false
        : '用户有未保存修改，确认离开？'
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
  function discard(action: () => void) {
    if (writing.current) return;
    if (!dirty) action();
    else
      Modal.confirm({
        title: '放弃未保存的用户？',
        okText: '放弃修改',
        cancelText: '继续编辑',
        onOk: action,
      });
  }
  function close() {
    discard(() => {
      setForm(empty);
      setVisible(false);
      setValidation('');
    });
  }
  function write(
    call: () => Promise<AuthUser>,
    done: () => void | Promise<void>,
    allowed = canWrite
  ) {
    if (writing.current || !allowed) return;
    writing.current = true;
    setSaving(true);
    setError(null);
    setValidation('');
    call()
      .then(() => {
        if (alive.current) return done();
      })
      .catch((failure: UserFailure) => {
        if (alive.current) {
          setError(failure);
          if ([401, 403].includes(failure.status)) {
            setBlocked(true);
          }
        }
      })
      .finally(() => {
        writing.current = false;
        if (alive.current) setSaving(false);
      });
  }
  function create() {
    if (!form.username.trim() || form.username.length > 128) {
      setValidation('请输入不超过 128 个字符的用户名');
      return;
    }
    if (form.password.length < 12 || form.password.length > 200) {
      setValidation('密码需要 12–200 个字符');
      return;
    }
    write(
      () => createUser(form),
      () => {
        setForm(empty);
        setVisible(false);
        return load();
      },
      canCreate
    );
  }
  const failure =
    error &&
    `${
      error.status === 403
        ? '无权管理认证用户'
        : error.status === 401
        ? '登录状态已失效'
        : [409, 412].includes(error.status)
        ? '用户已存在或数据发生冲突，请保留表单并核对后重试'
        : error.status === 400
        ? '用户信息不符合要求，请检查用户名与密码长度'
        : '用户操作失败，请稍后重试'
    }${error.requestId ? ` (${error.requestId})` : ''}`;
  const initializing = useInitialLoading(checking || loading || (canReview && !queue && !queueError));
  if (initializing) return <AppLoading fullScreen={false} />;
  if (selected)
    return (
      <PlatformUserManagement
        username={selected.username}
        viewingSelf={selected.username === subject}
        initialTab={selected.tab}
        qualification={qualification}
        onBack={() => setSelected(undefined)}
        onReviewed={() => refreshQueue((value) => value + 1)}
      />
    );
  const identityByUser = new Map(
    queue?.map((item) => [item.username, item.status])
  );
  return (
    <Card
      title="平台用户管理"
      extra={
        <Space>
          <Button
            disabled={saving}
            loading={loading}
            onClick={() =>
              discard(() => {
                setForm(empty);
                setVisible(false);
                load();
                refreshQueue((value) => value + 1);
              })
            }
          >
            刷新
          </Button>
          {canCreate && (
            <Button
              type="primary"
              disabled={saving || loading}
              onClick={() => {
                setForm(empty);
                setVisible(true);
                setError(null);
                setValidation('');
              }}
            >
              新建用户
            </Button>
          )}
        </Space>
      }
    >
      {failure && (
        <Alert type="error" content={failure} style={{ marginBottom: 16 }} />
      )}
      {canReview && queueError && (
        <Alert type="error" content="实名认证状态读取失败，请刷新重试" />
      )}
      <Space wrap style={{ marginBottom: 16 }}>
        <Input
          aria-label="搜索用户名"
          placeholder="搜索用户名"
          value={query}
          onChange={setQuery}
          allowClear
        />
        <Select
          aria-label="登录状态筛选"
          value={status}
          onChange={setStatus}
          options={[
            { value: '', label: '全部状态' },
            ...states.options.map(({ value, label }) => ({ value: value === 'ACTIVE' ? 'active' : 'inactive', label })),
          ]}
          style={{ width: 140 }}
        />
        {canReview && (
          <Select
            aria-label="实名认证状态筛选"
            value={identityStatus}
            onChange={setIdentityStatus}
            style={{ width: 150 }}
            options={[
              { value: '', label: '全部认证状态' },
              ...identities.options,
            ]}
          />
        )}
      </Space>
      <Table<AuthUser>
        rowKey="username"
        loading={loading}
        data={rows.filter(
          (row) =>
            row.username.toLowerCase().includes(query.toLowerCase()) &&
            (!status || row.active === (status === 'active')) &&
            (!canReview ||
              !identityStatus ||
              (queue &&
                (identityByUser.get(row.username) || 'NOT_SUBMITTED') ===
                  identityStatus))
        )}
        columns={[
          { title: '用户名', dataIndex: 'username' },
          {
            title: '登录状态',
            render: (_, row) => (
              <Tag color={row.active ? 'green' : 'gray'}>
                {row.active ? states.labels.ACTIVE : states.labels.DISABLED}
              </Tag>
            ),
          },
          ...(canReview
            ? [
                {
                  title: '实名认证',
                  render: (_, row: AuthUser) =>
                    queue ? (
                      <IdentityTag
                        status={
                          identityByUser.get(row.username) || 'NOT_SUBMITTED'
                        }
                      />
                    ) : (
                      '—'
                    ),
                },
              ]
            : []),
          {
            title: '操作',
            render: (_, row) =>
              canView || canWrite ? (
                <Space wrap>
                  {canView && (
                    <Button
                      disabled={saving || visible}
                      onClick={() =>
                        setSelected({ username: row.username, tab: 'profile' })
                      }
                    >
                      管理资料
                    </Button>
                  )}
                  {canReview && identityByUser.get(row.username) === 'PENDING' && (
                    <Button
                      type={row.username === subject ? 'default' : 'primary'}
                      disabled={saving || visible}
                      onClick={() =>
                        setSelected({ username: row.username, tab: 'identity' })
                      }
                    >
                      {row.username === subject ? '查看实名资料' : '查看审核'}
                    </Button>
                  )}
                  {canWrite && (
                    <Button
                      disabled={saving || visible}
                      onClick={() =>
                        write(
                          () => setUserActive(row.username, !row.active),
                          load
                        )
                      }
                    >
                      {row.active ? '停用' : '恢复'}
                    </Button>
                  )}
                </Space>
              ) : (
                '只读'
              ),
          },
        ]}
      />
      {visible && (
        <Drawer
          visible
          title="新建认证用户"
          okText="创建"
          cancelText="取消"
          onOk={create}
          onCancel={close}
          okButtonProps={{ loading: saving, disabled: saving || !canCreate }}
          cancelButtonProps={{ disabled: saving }}
          width={480}
        >
          {failure && (
            <Alert
              type="error"
              content={failure}
              style={{ marginBottom: 16 }}
            />
          )}
          {validation && (
            <Alert
              type="error"
              content={validation}
              style={{ marginBottom: 16 }}
            />
          )}
          <Form layout="vertical">
            <Form.Item label="用户名">
              <Input
                aria-label="用户名"
                value={form.username}
                disabled={saving}
                maxLength={128}
                autoComplete="off"
                onChange={(username) => setForm({ ...form, username })}
              />
            </Form.Item>
            <Form.Item label="初始密码" extra="12–200 个字符；创建后不再显示。">
              <Input.Password
                aria-label="初始密码"
                value={form.password}
                disabled={saving}
                maxLength={200}
                autoComplete="new-password"
                onChange={(password) => setForm({ ...form, password })}
              />
            </Form.Item>
          </Form>
        </Drawer>
      )}
    </Card>
  );
}
