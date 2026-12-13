import React, { useState } from 'react';
import { Message, Modal } from '@arco-design/web-react';
import { showActionError } from '@/auth/requestErrors';

type Target = { id: string; title: string } | { throughId: string; total: number; onlyRead?: boolean };

export function useMessageDeletion(
  folder: 'inbox' | 'history',
  remove: (target: Target) => Promise<void>
) {
  const [target, setTarget] = useState<Target>();
  const [deleting, setDeleting] = useState(false);
  const history = folder === 'history';
  const all = target && 'throughId' in target;
  const clearRead = all && target.onlyRead;
  const action = clearRead ? '清除' : '删除';
  const noun = clearRead ? '已读消息' : history ? '发送记录' : '消息';
  async function confirm() {
    if (!target || deleting) return;
    setDeleting(true);
    try {
      await remove(target);
      setTarget(undefined);
      Message.success(noun + '已' + action);
    } catch (error) {
      showActionError(error, action + '失败，请重试');
    } finally {
      setDeleting(false);
    }
  }
  const dialog = target && <Modal visible style={{ maxWidth: '92vw' }}
    title={`${action}${all ? '全部' : '这条'}${noun}？`}
    okText={'确认' + action} okButtonProps={{ status: 'danger' }} confirmLoading={deleting}
    onCancel={() => !deleting && setTarget(undefined)} onOk={confirm}>
    <div style={{ overflowWrap: 'anywhere' }}>
      {clearRead ? `将清除收件箱中的 ${target.total} 条已读消息。未读消息和之后收到的新消息会保留。` : <>
        {'throughId' in target
          ? `将删除全部 ${target.total} 条${noun}，保留之后新增的${noun}。`
          : `将删除「${target.title}」。`}
        {history ? '收件人仍可查看已收到的消息。' : '仅从你的收件箱移除。'}
      </>}
      {action}后无法恢复。
    </div>
  </Modal>;
  return { requestDelete: setTarget, deleting, dialog };
}
