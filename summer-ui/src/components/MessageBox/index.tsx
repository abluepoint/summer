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
  const { page, saving, failed, requestDelete } = inbox;
  const controls = <Controls>
    <Button size="small" type="text" status="danger"
      disabled={!page?.newest || page.total <= page.unread || saving || failed}
      onClick={() => requestDelete({ throughId: page.newest, total: page.total - page.unread, onlyRead: true })}>
      清除全部已读
    </Button>
  </Controls>;
  const viewAll = <Button long type="text" onClick={() => {
    setOpen(false);
    history.push('/system-messages');
  }}>查看全部消息</Button>;
  const badge = <Badge count={page?.unread || 0}>{children}</Badge>;
  function toggle(visible: boolean) {
    setOpen(visible);
    if (visible) inbox.refresh();
  }
  if (trigger === 'click') return <>
    <span onClick={() => toggle(true)}>{badge}</span>
    <Drawer placement="bottom" height="85%" title="系统消息" visible={open}
      onCancel={() => toggle(false)} footer={viewAll} bodyStyle={{ padding: 0 }}>
      <div className={styles.sheet}>
        {controls}
        <MessageList onNavigate={() => toggle(false)} />
      </div>
    </Drawer>
  </>;
  return <Trigger trigger={trigger} escToClose position="br" popupVisible={open}
    onVisibleChange={toggle}
    popup={() => <div className={styles['message-box']}>
      <div className={styles.header}><strong>系统消息</strong>{controls}</div>
      <MessageList compact onNavigate={() => toggle(false)} />
      {viewAll}
    </div>}>
    {badge}
  </Trigger>;
}
