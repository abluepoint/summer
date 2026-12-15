import React from 'react';
import { Button, Empty, Spin, Switch, Tag } from '@arco-design/web-react';
import { Link } from 'react-router-dom';
import { Entry, useInbox, useHistoryPage } from './inbox';
import styles from './style/index.module.less';

export function Controls({ children = null }: { children?: React.ReactNode }) {
  const { page, sound, read, saving } = useInbox();
  return <div className={styles.controls}>
    <label>提示音 <Switch size="small" aria-label="消息提示音" checked={sound.enabled} onChange={sound.toggle} /></label>
    <Button size="small" type="text" disabled={!page?.unread || saving}
      onClick={() => read(page.newest, true)}>全部已读</Button>
    {children}
  </div>;
}

// Old notices have no name or reply. A short chat ID cannot identify a session reliably.
const completionTitle = 'Agent 任务已完成';
const sessionPrefix = completionTitle + ' · ';
const legacyContent = /^会话 [0-9a-f]{8} 的任务已完成。请前往「Agent 执行」查看结果。任务 ID：[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/;

function messageHeading(item: Entry, agentExecutionAvailable: boolean, onNavigate?: () => void) {
  const legacy = item.title === completionTitle && legacyContent.test(item.content);
  const sessionName = item.title.startsWith(sessionPrefix) ? item.title.slice(sessionPrefix.length) : '';
  const showLink = agentExecutionAvailable && (legacy || !!sessionName);
  return <>
    <div className={styles.heading}>
      {item.unread && <Tag color="arcoblue" size="small">未读</Tag>}
      <strong>{sessionName && showLink ? sessionName + ' · 已完成' : item.title}</strong>
      {showLink &&
        <Link className="arco-link" to="/agent-execution" onClick={onNavigate}>Agent 执行</Link>}
    </div>
    {!legacy && <div className={styles.content}>{item.content}</div>}
  </>;
}

export default function MessageList({ compact = false, index = 0, onNavigate }: {
  compact?: boolean;
  index?: number;
  onNavigate?: () => void;
}) {
  const { failed, read, saving, refresh, requestDelete, agentExecutionAvailable } = useInbox();
  const data = useHistoryPage(index);
  if (failed || data === null) return <div role="alert" className={styles.status}>
    消息加载失败 <Button size="small" onClick={refresh}>重试</Button>
  </div>;
  if (!data) return <div className={styles.status}><Spin /></div>;
  if (!data.items.length) return <Empty description="暂无系统消息" className={styles.status} />;
  return <div className={styles.list}>
    {data.items.slice(0, compact ? 5 : 10).map(item =>
      <article key={item.id} className={styles.item}>
        {messageHeading(item, agentExecutionAvailable, onNavigate)}
        <div className={styles.actions}>
          <time dateTime={item.createdAt}>{new Date(item.createdAt).toLocaleString()}</time>
          <div>
            {item.unread && <Button size="mini" type="text" disabled={saving}
              onClick={() => read(item.id)}>标为已读</Button>}
            <Button size="mini" type="text" status="danger" disabled={saving}
              onClick={() => requestDelete({ id: item.id, title: item.title })}>删除</Button>
          </div>
        </div>
      </article>
    )}
  </div>;
}
