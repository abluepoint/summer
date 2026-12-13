import React, { useEffect, useState } from 'react';
import { Button, Card, Pagination } from '@arco-design/web-react';
import { useInbox } from '@/components/MessageBox/inbox';
import MessageList, { Controls } from '@/components/MessageBox/list';
import styles from '@/components/MessageBox/style/index.module.less';

export default function SystemMessagesPage() {
  const { page, subject, saving, requestDelete, failed } = useInbox();
  const [selected, setSelected] = useState(1);
  const current = Math.min(selected, Math.ceil(page?.total / 10) || 1);
  useEffect(() => { setSelected(current); }, [current]);
  if (!subject) return null;
  return <Card className={styles.inbox}>
    <div className={styles.header}>
      <strong>系统消息{page?.unread ? '（' + page.unread + ' 条未读）' : ''}</strong>
      <Controls>
        <Button size="small" type="text" status="danger" disabled={!page?.newest || saving || failed}
          onClick={() => requestDelete({ throughId: page.newest, total: page.total })}>全部删除</Button>
      </Controls>
    </div>
    <MessageList index={current - 1} />
    {page?.total > 10 && <Pagination simple current={current} pageSize={10}
      total={page.total} onChange={setSelected} />}
  </Card>;
}
