import AppLoading from '@/components/AppLoading';
import React, { useEffect, useState } from 'react';
import { Alert, Button, Card, Message, Space } from '@arco-design/web-react';
import { useInterfaceOperations } from '@/auth/useInterfaceOperations';
import { call } from '../../permissions/api';
import { useDirectory } from '../../platform/directory';
import {
  Draft,
  Row,
  RegistrationFields,
  registrationPayload,
} from '../../platform/enterprise-information/RegistrationFields';
import '../../platform/enterprise-information/style.less';
import ActiveEnterprisePage, {
  EnterprisePageProps,
} from '../ActiveEnterprisePage';

function Information({ enterprise, onDirty, onBusy }: EnterprisePageProps) {
  const base =
    '/api/v1/enterprises/' + encodeURIComponent(enterprise) + '/information';
  const { data: row, error, reload } = useDirectory<Row>(base, '');
  const { actions: allowed, pending: checking } = useInterfaceOperations(
    { kind: 'TENANT', id: enterprise },
    ['tenantInformation.edit']
  );
  const [editor, setEditor] = useState<{ row: Row; draft: Draft }>();
  const draft = editor?.draft;
  const [saving, setSaving] = useState(false);
  const [failure, setFailure] = useState('');
  const source = editor?.row || row;
  const original = { ...source?.registration, name: source?.name };
  const dirty =
    !!draft &&
    JSON.stringify(registrationPayload(draft)) !==
      JSON.stringify(registrationPayload(original));
  useEffect(() => {
    onDirty(dirty);
    return () => onDirty(false);
  }, [onDirty, dirty]);

  async function save(event: React.FormEvent) {
    event.preventDefault();
    if (!editor || !draft || saving || !allowed['tenantInformation.edit'])
      return;
    if (!draft.province || !draft.city || !draft.district) {
      setFailure('请选择省、市和区县');
      return;
    }
    setSaving(true);
    onBusy(true);
    setFailure('');
    try {
      await call(base, '', 'PUT', {
        ...registrationPayload(draft),
        version: editor.row.version,
      });
      setEditor(undefined);
      await reload();
      Message.success('企业信息已保存');
    } catch (e) {
      setFailure(e.message || '保存失败');
    } finally {
      setSaving(false);
      onBusy(false);
    }
  }

  if (checking || (!row && !error)) return <AppLoading fullScreen={false} />;
  return (
    <Card
      title="企业信息管理"
      extra={
        !draft && (
          <Space>
            <Button onClick={reload}>刷新</Button>
            {row && allowed['tenantInformation.edit'] && (
              <Button
                type="primary"
                onClick={() => {
                  setFailure('');
                  setEditor({ row, draft: original });
                }}
              >
                编辑企业信息
              </Button>
            )}
          </Space>
        )
      }
    >
      {error && <Alert type="error" content={error} />}
      {row && (
        <form aria-label="本企业登记资料" onSubmit={save}>
          <RegistrationFields
            draft={draft || original}
            readOnly={!draft}
            areasEndpoint={base + '/areas'}
            onChange={(next) => editor && setEditor({ ...editor, draft: next })}
          />
          {failure && <Alert type="error" content={failure} />}
          {draft && (
            <div className="enterprise-info-actions">
              <Button
                htmlType="button"
                disabled={saving}
                onClick={() => {
                  setEditor(undefined);
                  setFailure('');
                }}
              >
                取消
              </Button>
              <Button type="primary" htmlType="submit" loading={saving}>
                保存
              </Button>
            </div>
          )}
        </form>
      )}
    </Card>
  );
}

export default function EnterpriseInformationPage() {
  return <ActiveEnterprisePage page={Information} />;
}
