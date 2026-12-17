import React, { useState } from 'react';
import { Alert, Input, Modal } from '@arco-design/web-react';
import useActiveEnterprise from '@/hooks/useActiveEnterprise';

const newKey = () => crypto.getRandomValues(new Uint32Array(4)).join('-');

export type Action = {
  title: string;
  confirm?: string;
  label?: string;
  initial?: string;
  limit?: number;
  description?: string;
  danger?: boolean;
  submit: (value: string, key: string) => Promise<void>;
};

export function ActionDialog({
  action,
  close,
}: {
  action: Action;
  close: () => void;
}) {
  const [value, setValue] = useState(action.initial || '');
  const [key, setKey] = useState(newKey);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const { setBusy } = useActiveEnterprise();
  const disabled = !!action.label && !value.trim();

  async function save() {
    if (saving || disabled) return;
    setSaving(true);
    setBusy(true);
    setError('');
    try {
      await action.submit(value.trim(), key);
      close();
    } catch (e) {
      setError(e.message || '操作失败，请重试');
    } finally {
      setBusy(false);
      setSaving(false);
    }
  }

  return (
    <Modal
      visible
      title={action.title}
      okText={action.confirm || '确定'}
      onOk={save}
      onCancel={() => !saving && close()}
      confirmLoading={saving}
      maskClosable={false}
      closable={!saving}
      style={{ width: 'min(420px, 92vw)' }}
      okButtonProps={{ disabled, status: action.danger ? 'danger' : undefined }}
      cancelButtonProps={{ disabled: saving }}
    >
      {action.description && (
        <p style={{ marginTop: 0 }}>{action.description}</p>
      )}
      {action.label && (
        <Input
          autoFocus
          aria-label={action.label}
          placeholder={action.label}
          maxLength={action.limit || 80}
          value={value}
          disabled={saving}
          onPressEnter={save}
          onChange={(next) => {
            setValue(next);
            setKey(newKey());
            setError('');
          }}
        />
      )}
      {error && (
        <Alert type="error" content={error} style={{ marginTop: 12 }} />
      )}
    </Modal>
  );
}
