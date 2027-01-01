import useInitialLoading from '@/hooks/useInitialLoading';
import AppLoading from '@/components/AppLoading';
import React, { useEffect, useState } from 'react';
import { Alert, Button, Card, Empty, Form, Input, Message, Modal, Pagination, Select, Tag } from '@arco-design/web-react';
import { IconRefresh } from '@arco-design/web-react/icon';
import { showActionError } from '@/auth/requestErrors';
import { useInterfaceOperations } from '@/auth/useInterfaceOperations';
import { call } from '@/pages/permissions/api';
import { useMessageDeletion } from '@/components/MessageBox/deletion';
import { useInbox } from '@/components/MessageBox/inbox';
import styles from '@/components/MessageBox/style/index.module.less';

const api = '/api/v1/platform/system-messages';
type Recipient = { id: string; username: string };
type Sent = {
  id: string;
  recipient: string;
  sender: string;
  title: string;
  content: string;
  createdAt: string;
  read: boolean;
};
type HistoryPage = { items: Sent[]; total: number; newest: string | null };

function Compose({ close }: { close: (sent: boolean) => void }) {
  const [keyword, setKeyword] = useState('');
  const [users, setUsers] = useState<Recipient[]>([]);
  const [recipient, setRecipient] = useState<Recipient>();
  const [failed, setFailed] = useState(false);
  const [title, setTitle] = useState('');
  const [content, setContent] = useState('');
  const [sending, setSending] = useState(false);
  useEffect(() => {
    let active = true;
    setFailed(false);
    setUsers([]);
    const timer = window.setTimeout(() => {
      call<Recipient[]>(api, '/recipients?keyword=' + encodeURIComponent(keyword))
        .then(items => { if (active) setUsers(items); })
        .catch(() => { if (active) setFailed(true); });
    }, 200);
    return () => { active = false; window.clearTimeout(timer); };
  }, [keyword]);

  async function send() {
    if (!recipient || sending) return;
    const accountId = Number(recipient.id);
    if (!Number.isSafeInteger(accountId)) {
      Message.error("收件账号标识超出范围");
      return;
    }
    setSending(true);
    try {
      await call(api, '', 'POST', { accountId, title, content });
      Message.success('消息已发送');
      close(true);
    } catch (error) {
      showActionError(error, error.message || '发送失败，请重试');
      setSending(false);
    }
  }
  const options = recipient && !users.some(user => user.id === recipient.id)
    ? [recipient, ...users] : users;
  return <Modal visible title="发送系统消息" style={{ maxWidth: '92vw' }}
    confirmLoading={sending} onCancel={() => !sending && close(false)} onOk={send}
    okText="发送" okButtonProps={{ disabled: !recipient || !title.trim() || !content.trim() }}>
    <Form layout="vertical" disabled={sending}>
      <Form.Item label="收件人" required>
        <Select showSearch filterOption={false} placeholder="搜索并选择用户账号"
          value={recipient?.id} onSearch={setKeyword}
          onChange={id => setRecipient(options.find(user => user.id === id))}
          options={options.map(user => ({ label: user.username, value: user.id }))} />
        {failed && <Alert type="error" content="账号列表加载失败，请重新搜索" />}
      </Form.Item>
      <Form.Item label="标题" required>
        <Input maxLength={160} showWordLimit value={title} onChange={setTitle} />
      </Form.Item>
      <Form.Item label="消息内容" required>
        <Input.TextArea rows={6} maxLength={4000} showWordLimit value={content} onChange={setContent} />
      </Form.Item>
    </Form>
  </Modal>;
}

export default function SystemMessageAdmin() {
  const inbox = useInbox();
  const { actions: operations, pending: checking } = useInterfaceOperations({ kind: 'PLATFORM' },
    ['systemMessages.delete', 'systemMessages.deleteAll']);
  const [composing, setComposing] = useState(false);
  const [current, setCurrent] = useState(1);
  const [revision, setRevision] = useState(0);
  const [history, setHistory] = useState<HistoryPage>();
  const [error, setError] = useState('');
  useEffect(() => {
    let active = true;
    setError('');
    setHistory(undefined);
    call<HistoryPage>(api, '?page=' + (current - 1))
      .then(data => {
        if (!active) return;
        const last = Math.max(1, Math.ceil(data.total / 10));
        if (current > last) setCurrent(last);
        else setHistory(data);
      })
      .catch(e => { if (active) setError(e.status === 403 ? '没有查看权限' : '发送记录加载失败，请刷新'); });
    return () => { active = false; };
  }, [current, revision]);
  const refresh = () => setRevision(n => n + 1);
  const { requestDelete, deleting, dialog } = useMessageDeletion('history', async target => {
    const all = 'throughId' in target;
    await call(api, all ? '?throughId=' + target.throughId : '/' + target.id, 'DELETE');
    if (all) setCurrent(1);
    refresh();
  });
  const initializing = useInitialLoading(checking || (!history && !error));
  if (initializing) return <AppLoading fullScreen={false} />;
  return <Card className={styles.inbox}>
    <div className={styles.header}>
      <strong>发送记录</strong>
      <div className={styles.controls}>
        <Button icon={<IconRefresh />} aria-label="刷新发送记录" onClick={refresh} />
        {operations['systemMessages.deleteAll'] && <Button status="danger"
          disabled={!history?.newest || deleting}
          onClick={() => requestDelete({ throughId: history.newest, total: history.total })}>全部删除</Button>}
        <Button type="primary" onClick={() => setComposing(true)}>发送系统消息</Button>
      </div>
    </div>
    {error && <Alert type="error" content={error} />}
    {history?.total === 0 && <Empty description="暂无发送记录" />}
    {history?.items.map(item => <article className={styles.item} key={item.id}>
      <div className={styles.heading}>
        <Tag color={item.read ? 'green' : 'gray'}>{item.read ? '已读' : '未读'}</Tag>
        <strong>{item.title}</strong>
      </div>
      <div className={styles.content}>{item.content}</div>
      <div className={styles.actions}>
        <span>收件人 {item.recipient} · 发送人 {item.sender}</span>
        <div className={styles.actions}>
          <time dateTime={item.createdAt}>{new Date(item.createdAt).toLocaleString()}</time>
          {operations['systemMessages.delete'] && <Button size="mini" type="text" status="danger"
            disabled={deleting} onClick={() => requestDelete({ id: item.id, title: item.title })}>删除</Button>}
        </div>
      </div>
    </article>)}
    {history?.total > 10 && <Pagination simple current={current} pageSize={10}
      total={history.total} onChange={setCurrent} />}
    {dialog}
    {composing && <Compose close={sent => {
      setComposing(false);
      if (sent) {
        setCurrent(1);
        refresh();
        inbox.refresh();
      }
    }} />}
  </Card>;
}
