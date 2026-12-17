import React, { useEffect, useState } from 'react';
import {
  Alert,
  Avatar,
  Button,
  Card,
  Empty,
  Message,
  Space,
  Spin,
  Tag,
} from '@arco-design/web-react';
import { IconPlus, IconRefresh } from '@arco-design/web-react/icon';
import { getAuthenticatedUser } from '@/auth/oidc';
import useActiveEnterprise from '@/hooks/useActiveEnterprise';
import { call } from '../permissions/api';
import { useDirectory } from '../platform/directory';
import { Action, ActionDialog } from './ActionDialog';
import styles from './style.module.less';

const roles = { OWNER: '所有者', ADMIN: '管理员', MEMBER: '普通成员' };
type Person = {
  id: string;
  name: string;
  role: keyof typeof roles;
  active: boolean;
};
type Snapshot = {
  name: string;
  version: number;
  createdAt: string;
  selfId: string;
  transferTo?: string;
  members: Person[];
  invitations: { id: string; account: string; expiresAt: string }[];
};

type Section = 'members' | 'information';
export default function FamilyPage({ section }: { section: Section }) {
  const tenant = useActiveEnterprise();
  if (tenant.customer?.customerType !== 'FAMILY')
    return <Alert content="请先选择家庭" />;
  return (
    <Directory
      key={tenant.tenantId}
      tenant={tenant.tenantId}
      section={section}
    />
  );
}

function Directory({ tenant, section }: { tenant: string; section: Section }) {
  const base = '/api/v1/tenants/' + encodeURIComponent(tenant) + '/family';
  const { data, error, reload } = useDirectory<Snapshot>(base, '');
  const [action, setAction] = useState<Action>();
  const info = section === 'information';

  useEffect(() => {
    if (action) return;
    window.addEventListener('focus', reload);
    return () => window.removeEventListener('focus', reload);
  }, [action, reload]);

  if (error)
    return (
      <Alert
        type="error"
        content={error}
        action={<Button onClick={reload}>重试</Button>}
      />
    );
  if (!data) return <Spin />;
  const me = data.members.find((m) => m.id === data.selfId);
  if (!me) return <Empty description="暂无成员信息" />;
  const owner = me.role === 'OWNER';
  const manage = me.role !== 'MEMBER';
  const transfer = data.members.find((m) => m.id === data.transferTo);
  const members = data.members;
  const version = data.version;
  const refresh = (
    <Button aria-label="刷新家庭" icon={<IconRefresh />} onClick={reload} />
  );

  function open(
    scope: 'owner' | 'manage' | 'self',
    command: string,
    options: Omit<Action, 'submit'>,
    target?: string
  ) {
    setAction({
      ...options,
      submit: async (value, key) => {
        await call(
          base,
          '/' + scope,
          'POST',
          { version, action: command, value: target || value || undefined },
          undefined,
          key
        ).catch(async (error) => {
          if (error.status === 409) await reload();
          throw error;
        });
        Message.success(options.title + '成功');
        const leaving = command === 'LEAVE' || command === 'DISSOLVE';
        if (!leaving) await reload();
        if (leaving || command === 'RENAME') {
          try {
            await getAuthenticatedUser(true);
          } catch {
            Message.warning('家庭已更新，请刷新页面以更新租户列表');
            if (leaving) await reload();
          }
        }
      },
    });
  }

  const invite = () =>
    open('manage', 'INVITE', {
      title: '邀请家人',
      label: '对方的完整账号',
      limit: 128,
      confirm: '发送邀请',
      description:
        '对方可在「家庭管理 → 家庭信息」中接受邀请，邀请 7 天内有效。',
    });
  const handover = transfer && (owner || transfer.id === me.id) && (
    <Alert
      type="info"
      content={
        owner
          ? '等待 ' + transfer.name + ' 确认接收家庭。'
          : '所有者希望将家庭移交给你。'
      }
      action={
        owner ? (
          <Button
            size="small"
            onClick={() =>
              open('owner', 'CANCEL_TRANSFER', {
                title: '取消移交',
                description: '确认撤回移交请求？',
              })
            }
          >
            取消移交
          </Button>
        ) : (
          <Space>
            <Button
              size="small"
              onClick={() =>
                open('self', 'DECLINE_TRANSFER', {
                  title: '拒绝移交',
                  description: '确认拒绝本次移交？',
                })
              }
            >
              拒绝
            </Button>
            <Button
              size="small"
              type="primary"
              onClick={() =>
                open('self', 'ACCEPT_TRANSFER', {
                  title: '接受移交',
                  description:
                    '接受后你将成为家庭所有者，原所有者将成为普通成员。',
                })
              }
            >
              接受移交
            </Button>
          </Space>
        )
      }
    />
  );

  if (info)
    return (
      <div className={styles.stack}>
        {handover}
        <Card
          title="当前家庭"
          extra={
            <Space>
              {refresh}
              {manage && (
                <Button
                  type="primary"
                  onClick={() =>
                    open('manage', 'RENAME', {
                      title: '修改家庭名称',
                      label: '家庭名称',
                      initial: data.name,
                      confirm: '保存',
                    })
                  }
                >
                  修改家庭名称
                </Button>
              )}
            </Space>
          }
        >
          <dl className={styles.details}>
            <dt>家庭名称</dt>
            <dd>{data.name}</dd>
            <dt>所有者</dt>
            <dd>{members.find((m) => m.role === 'OWNER')?.name}</dd>
            <dt>家庭成员</dt>
            <dd>{members.length} 人</dd>
            <dt>创建时间</dt>
            <dd>{new Date(data.createdAt).toLocaleDateString()}</dd>
          </dl>
          <div className={styles.footer}>
            {owner ? (
              <Button
                status="danger"
                onClick={() =>
                  open('owner', 'DISSOLVE', {
                    title: '解散家庭',
                    danger: true,
                    confirm: '确认解散',
                    description:
                      '解散「' +
                      data.name +
                      '」后，全部 ' +
                      members.length +
                      ' 位成员将失去家庭访问权限，未处理的邀请也会失效。此操作无法撤销。',
                  })
                }
              >
                解散家庭
              </Button>
            ) : (
              <Button
                status="danger"
                onClick={() =>
                  open('self', 'LEAVE', {
                    title: '退出家庭',
                    danger: true,
                    confirm: '确认退出',
                    description:
                      '退出「' + data.name + '」后需重新接受邀请才能加入。',
                  })
                }
              >
                退出家庭
              </Button>
            )}
          </div>
        </Card>
        {owner && (
          <Card title="移交家庭">
            {members.length === 1 && <Empty description="暂无其他成员" />}
            {members
              .filter((m) => m.id !== me.id)
              .map((m) => (
                <div className={styles.row} key={m.id}>
                  <strong>{m.name}</strong>
                  <Button
                    disabled={!m.active || !!transfer}
                    onClick={() =>
                      open(
                        'owner',
                        'TRANSFER',
                        {
                          title: '发起移交',
                          description:
                            '确认将家庭移交给 ' +
                            m.name +
                            '？对方在 7 天内接受后，你将成为普通成员。',
                        },
                        m.id
                      )
                    }
                  >
                    移交给此成员
                  </Button>
                </div>
              ))}
          </Card>
        )}
        {action && (
          <ActionDialog action={action} close={() => setAction(undefined)} />
        )}
      </div>
    );

  return (
    <div className={styles.stack}>
      {handover}
      <Card
        title={'家庭成员（' + members.length + '）'}
        extra={
          <Space>
            {refresh}
            {manage && (
              <Button type="primary" icon={<IconPlus />} onClick={invite}>
                邀请家人
              </Button>
            )}
          </Space>
        }
      >
        {members.map((m) => (
          <div key={m.id} className={styles.row}>
            <div className={styles.person}>
              <Avatar size={36}>{Array.from(m.name)[0]}</Avatar>
              <strong>
                {m.name}
                {m.id === me.id && '（我）'}
              </strong>
              <Tag
                color={
                  m.role === 'OWNER'
                    ? 'arcoblue'
                    : m.role === 'ADMIN'
                    ? 'green'
                    : undefined
                }
              >
                {roles[m.role]}
              </Tag>
              {!m.active && <Tag>已停用</Tag>}
            </div>
            <Space wrap size={4}>
              {m.id === me.id && (
                <Button
                  type="text"
                  size="small"
                  onClick={() =>
                    open('self', 'NICKNAME', {
                      title: '修改家庭昵称',
                      label: '我的家庭昵称',
                      initial: m.name,
                      confirm: '保存',
                    })
                  }
                >
                  修改昵称
                </Button>
              )}
              {owner && m.id !== me.id && (m.active || m.role === 'ADMIN') && (
                <Button
                  type="text"
                  size="small"
                  onClick={() =>
                    open(
                      'owner',
                      m.role === 'ADMIN' ? 'DEMOTE' : 'PROMOTE',
                      {
                        title: m.role === 'ADMIN' ? '取消管理员' : '设为管理员',
                        description:
                          m.role === 'ADMIN'
                            ? '取消 ' +
                              m.name +
                              ' 的管理权限并撤销其待处理邀请？'
                            : '允许 ' +
                              m.name +
                              ' 修改家庭名称、邀请和移除普通成员？',
                      },
                      m.id
                    )
                  }
                >
                  {m.role === 'ADMIN' ? '取消管理员' : '设为管理员'}
                </Button>
              )}
              {manage && m.id !== me.id && (owner || m.role === 'MEMBER') && (
                <Button
                  type="text"
                  size="small"
                  status="danger"
                  onClick={() =>
                    open(
                      'manage',
                      'REMOVE',
                      {
                        title: '移除成员',
                        danger: true,
                        description:
                          '确认移除 ' +
                          m.name +
                          '？对方将立即失去本家庭的访问权限。',
                      },
                      m.id
                    )
                  }
                >
                  移除
                </Button>
              )}
            </Space>
          </div>
        ))}
      </Card>
      {data.invitations.length > 0 && (
        <Card title="等待加入">
          {data.invitations.map((i) => (
            <div key={i.id} className={styles.row}>
              <div>
                <strong>{i.account}</strong>
                <div className={styles.meta}>
                  {new Date(i.expiresAt).toLocaleDateString()} 到期
                </div>
              </div>
              <Button
                size="small"
                onClick={() =>
                  open(
                    'manage',
                    'REVOKE',
                    {
                      title: '撤销邀请',
                      description: '确认撤销发给 ' + i.account + ' 的邀请？',
                    },
                    i.id
                  )
                }
              >
                撤销邀请
              </Button>
            </div>
          ))}
        </Card>
      )}
      {action && (
        <ActionDialog action={action} close={() => setAction(undefined)} />
      )}
    </div>
  );
}
