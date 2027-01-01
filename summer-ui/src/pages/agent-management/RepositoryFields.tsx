import React from 'react';
import {
  Alert,
  Button,
  Form,
  Select,
  Spin,
  Typography,
} from '@arco-design/web-react';
import { useInterfaceOperations } from '@/auth/useInterfaceOperations';
import { useDirectory } from '../platform/directory';
import { RepositoryDirectory } from '../platform/FolderPicker';

export type Mapping = {
  repositoryId: string;
  repositoryDirectory: string;
};

export default function RepositoryFields({
  runtime,
  value,
  busy,
  onChange,
}: {
  runtime: Partial<Mapping> & { repositoryName?: string };
  value: Mapping;
  busy: boolean;
  onChange: (value: Mapping) => void;
}) {
  const { actions: allowed, pending: checking } = useInterfaceOperations({ kind: 'PLATFORM' }, [
    'files.repositories',
    'fileStoragePolicies.folders',
  ]);
  const canBrowse = allowed['fileStoragePolicies.folders'];
  const canChoose = canBrowse && allowed['files.repositories'];
  const repositories = useDirectory<{ id: string; name: string }[]>(
    canChoose ? '/files' : ''
  );
  const { repositoryId, repositoryDirectory } = value;
  if (checking) return <Spin block />;
  const choices = [...(repositories.data || [])];
  if (
    runtime.repositoryId &&
    !choices.some((r) => r.id === runtime.repositoryId)
  ) {
    choices.push({
      id: runtime.repositoryId,
      name: runtime.repositoryName || '已绑定的存储库',
    });
  }

  return (
    <>
      <Form.Item label="文件存储库">
        <Select
          aria-label="文件存储库"
          showSearch
          value={repositoryId}
          loading={canChoose && !repositories.data && !repositories.error}
          disabled={busy || !choices.length}
          options={[
            { value: '', label: '不绑定存储库' },
            ...choices.map((r) => ({ value: r.id, label: r.name })),
          ]}
          onChange={(id) =>
            onChange({
              repositoryId: id,
              repositoryDirectory:
                id === runtime.repositoryId
                  ? runtime.repositoryDirectory || ''
                  : '',
            })
          }
        />
        {repositories.error && (
          <Alert
            type="warning"
            content={repositories.error}
            action={<Button onClick={repositories.reload}>重试</Button>}
          />
        )}
      </Form.Item>
      {repositoryId && (
        <Form.Item label="文件存储库目录">
          {canBrowse ? (
            <RepositoryDirectory
              key={repositoryId}
              repositoryId={repositoryId}
              folder={repositoryDirectory}
              disabled={busy}
              onChange={(folder) =>
                onChange({ repositoryId, repositoryDirectory: folder })
              }
            />
          ) : (
            <Typography.Text style={{ overflowWrap: 'anywhere' }}>
              /{repositoryDirectory}
            </Typography.Text>
          )}
        </Form.Item>
      )}
    </>
  );
}
