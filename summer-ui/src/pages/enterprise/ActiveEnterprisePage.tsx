import React from 'react';
import { Alert } from '@arco-design/web-react';
import { Prompt } from 'react-router-dom';
import useActiveEnterprise from '@/hooks/useActiveEnterprise';

export type EnterprisePageProps = {
  enterprise: string;
  onDirty: (dirty: boolean) => void;
  onBusy: (busy: boolean) => void;
};

export default function ActiveEnterprisePage({
  page: Page,
}: {
  page: React.ComponentType<EnterprisePageProps>;
}) {
  const tenant = useActiveEnterprise();
  if (!tenant.enterpriseId)
    return tenant.ready ? (
      <Alert type="info" content="请先在顶部选择活动企业。" />
    ) : null;
  return (
    <>
      <Prompt
        when={tenant.dirty || tenant.busy}
        message={() => (tenant.busy ? false : '有未保存的修改，确定离开？')}
      />
      <Page
        key={tenant.enterpriseId}
        enterprise={tenant.enterpriseId}
        onDirty={tenant.setDirty}
        onBusy={tenant.setBusy}
      />
    </>
  );
}
