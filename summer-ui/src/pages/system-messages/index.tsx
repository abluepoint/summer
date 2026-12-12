import React, { useState } from 'react';
import { Button, Card, Modal, Pagination } from '@arco-design/web-react';
import { useInbox } from '@/components/MessageBox/inbox';
import MessageList, { Controls } from '@/components/MessageBox/list';
import styles from '@/components/MessageBox/style/index.module.less';

export default function SystemMessagesPage() {
  const { page, subject, saving, clear, failed } = useInbox();
  const [selected, setSelected] = useState(1);
  const [cutoff, setCutoff] = useState<string>();
  const current = Math.min(selected, Math.ceil(page?.total / 10) || 1);
  if (!subject) return null;
  return <Card className={styles.inbox}>
    <div className={styles.header}>
      <strong>系统消息{page?.unread ? '（' + page.unread + ' 条未读）' : ''}</strong>
      <Controls>
        <Button size="small" type="text" status="danger" disabled={!page?.total || saving || failed}
          onClick={() => setCutoff(page.newest)}>清除所有消息</Button>
      </Controls>
    </div>
    <MessageList index={current - 1} />
    {page?.total > 10 && <Pagination simple current={current} pageSize={10}
      total={page.total} onChange={setSelected} />}
    <Modal visible={!!cutoff} title="清除所有消息？" style={{ maxWidth: '92vw' }}
      okText="确认清除" okButtonProps={{ status: 'danger' }} confirmLoading={saving}
      onCancel={() => !saving && setCutoff(undefined)}
      onOk={async () => {
        if (await clear(cutoff)) {
          setSelected(1);
          setCutoff(undefined);
        }
      }}>
      将清除收件箱中所有已读和未读消息，清除后无法恢复。打开此窗口后收到的新消息会保留。
    </Modal>
  </Card>;
}
