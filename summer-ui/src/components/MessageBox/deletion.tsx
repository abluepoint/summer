import React, { useState } from 'react';
import { Message, Modal } from '@arco-design/web-react';
import { showActionError } from '@/auth/requestErrors';

type Target = { id: string; title: string } | { throughId: string; total: number };

export function useMessageDeletion(
  folder: 'inbox' | 'history',
  remove: (target: Target) => Promise<void>
) {
  const [target, setTarget] = useState<Target>();
  const [deleting, setDeleting] = useState(false);
  const history = folder === 'history';
  const all = target && 'throughId' in target;
  const noun = history ? '发送记录' : '消息';
  async function confirm() {
    if (!target || deleting) return;
    setDeleting(true);
    try {
      await remove(target);
      setTarget(undefined);
      Message.success(noun + '已删除');
    } catch (error) {
      showActionError(error, '删除失败，请重试');
    } finally {
      setDeleting(false);
    }
  }
  const dialog = target && <Modal visible style={{ maxWidth: '92vw' }}
    title={`删除${all ? '全部' : '这条'}${noun}？`}
    okText="确认删除" okButtonProps={{ status: 'danger' }} confirmLoading={deleting}
    onCancel={() => !deleting && setTarget(undefined)} onOk={confirm}>
    <div style={{ overflowWrap: 'anywhere' }}>
      {'throughId' in target
        ? `将删除全部 ${target.total} 条${noun}，保留之后新增的${noun}。`
        : `将删除「${target.title}」。`}
      {history ? '收件人仍可查看已收到的消息。' : '仅从你的收件箱移除。'}删除后无法恢复。
    </div>
  </Modal>;
  return { requestDelete: setTarget, deleting, dialog };
}
