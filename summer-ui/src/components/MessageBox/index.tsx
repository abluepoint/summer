import React, { useState } from 'react';
import { Drawer, Trigger, Badge, Button } from '@arco-design/web-react';
import { useHistory } from 'react-router-dom';
import MessageList, { Controls } from './list';
import { useInbox } from './inbox';
import styles from './style/index.module.less';

export default function MessageBox({ children, trigger = 'hover' }: {
  children: React.ReactNode;
  trigger?: 'hover' | 'click';
}) {
  const inbox = useInbox();
  const history = useHistory();
  const [open, setOpen] = useState(false);
  if (!inbox?.subject) return null;
  const viewAll = <Button long type="text" onClick={() => {
    setOpen(false);
    history.push('/system-messages');
  }}>查看全部消息</Button>;
  const badge = <Badge count={inbox.page?.unread || 0}>{children}</Badge>;
  function toggle(visible: boolean) {
    setOpen(visible);
    if (visible) inbox.refresh();
  }
  if (trigger === 'click') return <>
    <span onClick={() => toggle(true)}>{badge}</span>
    <Drawer placement="bottom" height="85%" title="系统消息" visible={open}
      onCancel={() => toggle(false)} footer={viewAll} bodyStyle={{ padding: 0 }}>
      <div className={styles.sheet}>
        <Controls />
        <MessageList />
      </div>
    </Drawer>
  </>;
  return <Trigger trigger={trigger} escToClose position="br" popupVisible={open}
    onVisibleChange={toggle}
    popup={() => <div className={styles['message-box']}>
      <div className={styles.header}><strong>系统消息</strong><Controls /></div>
      <MessageList compact />
      {viewAll}
    </div>}>
    {badge}
  </Trigger>;
}
