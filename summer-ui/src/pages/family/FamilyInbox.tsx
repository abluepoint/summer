import React, { useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Empty,
  Message,
  Space,
  Spin,
} from '@arco-design/web-react';
import { IconPlus, IconRefresh } from '@arco-design/web-react/icon';
import { useHistory } from 'react-router-dom';
import { getAuthenticatedUser } from '@/auth/oidc';
import { activeEnterpriseSelection } from '@/hooks/useActiveEnterprise';
import { useDirectory } from '../platform/directory';
import { call } from '../permissions/api';
import { Action, ActionDialog } from './ActionDialog';
import styles from './style.module.less';

type Inbox = {
  families: { tenantId: string; displayName: string }[];
  invitations: {
    id: string;
    familyName: string;
    inviter: string;
    expiresAt: string;
  }[];
};

const base = '/api/v1/profile';
export default function FamilyInbox() {
  const { data, error, reload } = useDirectory<Inbox>('/families', base);
  const [action, setAction] = useState<Action>();
  const history = useHistory();

  async function enter(id: string) {
    if (
      !activeEnterpriseSelection
        .getSnapshot()
        .options.some((o) => o.value === id)
    )
      await getAuthenticatedUser(true);
    activeEnterpriseSelection.change(id);
    if (activeEnterpriseSelection.getSnapshot().tenantId === id)
      history.push('/family/members');
    else Message.warning('家庭名单已变化，请刷新后重试');
  }

  async function refresh(message: string) {
    Message.success(message);
    await reload();
    try {
      await getAuthenticatedUser(true);
    } catch {
      Message.warning('家庭已更新，请刷新页面以更新租户列表');
    }
  }

  function create() {
    setAction({
      title: '创建家庭',
      label: '家庭名称',
      confirm: '创建',
      submit: async (name, key) => {
        await call(base, '/families', 'POST', { name }, undefined, key);
        await refresh('家庭已创建');
      },
    });
  }

  function respond(item: Inbox['invitations'][number], accept: boolean) {
    setAction({
      title: accept ? '接受邀请' : '拒绝邀请',
      description: accept
        ? '确认加入「' + item.familyName + '」？'
        : '确认拒绝来自「' + item.familyName + '」的邀请？',
      confirm: accept ? '加入家庭' : '拒绝',
      danger: !accept,
      submit: async () => {
        await call(
          base,
          '/family-invitations/' + encodeURIComponent(item.id),
          'POST',
          { decision: accept ? 'ACCEPT' : 'DECLINE' }
        );
        if (accept) await refresh('已加入家庭');
        else await reload();
      },
    });
  }

  return (
    <Card
      bordered={false}
      title="家庭信息"
      extra={
        <Space>
          <Button
            aria-label="刷新家庭"
            icon={<IconRefresh />}
            onClick={reload}
          />
          <Button type="primary" icon={<IconPlus />} onClick={create}>
            创建家庭
          </Button>
        </Space>
      }
    >
      {error ? (
        <Alert type="error" content={error} />
      ) : !data ? (
        <Spin />
      ) : (
        <>
          {data.invitations.length > 0 && (
            <h3 className={styles.heading}>收到的邀请</h3>
          )}
          {data.invitations.map((item) => (
            <div key={item.id} className={styles.row}>
              <div>
                <strong>{item.familyName}</strong>
                <div className={styles.meta}>
                  {item.inviter} 邀请你加入 ·{' '}
                  {new Date(item.expiresAt).toLocaleDateString()} 到期
                </div>
              </div>
              <Space>
                <Button onClick={() => respond(item, false)}>拒绝</Button>
                <Button type="primary" onClick={() => respond(item, true)}>
                  接受
                </Button>
              </Space>
            </div>
          ))}
          {data.invitations.length > 0 && (
            <h3 className={styles.heading}>已加入的家庭</h3>
          )}
          {data.families.length === 0 && <Empty description="暂未加入家庭" />}
          {data.families.map((item) => (
            <div key={item.tenantId} className={styles.row}>
              <strong>{item.displayName}</strong>
              <Button
                onClick={() =>
                  enter(item.tenantId).catch(() =>
                    Message.error('请刷新后重试')
                  )
                }
              >
                进入家庭
              </Button>
            </div>
          ))}
        </>
      )}
      {action && (
        <ActionDialog action={action} close={() => setAction(undefined)} />
      )}
    </Card>
  );
}
