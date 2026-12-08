import React from 'react';
import {
  Alert,
  Button,
  Select,
  Space,
  Typography,
} from '@arco-design/web-react';
import { useDirectory } from './directory';

type Props = {
  folder: string;
  disabled: boolean;
  onChange: (folder: string) => void;
};

export function FolderPicker({
  folder,
  root = '',
  requestPath,
  apiBase,
  disabled,
  onChange,
  label = '进入子目录',
}: Props & {
  root?: string;
  requestPath: string;
  apiBase?: string;
  label?: string;
}) {
  const { data, error } = useDirectory<string[]>(requestPath, apiBase);
  return (
    <Space direction="vertical">
      <Typography.Text style={{ overflowWrap: 'anywhere' }}>
        {folder.startsWith('/') ? folder : '/' + folder}
      </Typography.Text>
      <Space wrap>
        {folder !== root && (
          <Button
            disabled={disabled}
            onClick={() =>
              onChange(
                folder.slice(0, Math.max(0, folder.lastIndexOf('/'))) || root
              )
            }
          >
            上一级
          </Button>
        )}
        <Select
          aria-label={label}
          value={undefined}
          placeholder={data?.length ? label : '没有可用的子目录'}
          disabled={disabled || !data?.length}
          getPopupContainer={(trigger) =>
            trigger.closest('.arco-modal') || document.body
          }
          options={(data || []).map((name) => ({ value: name, label: name }))}
          onChange={(name) =>
            onChange(folder ? folder.replace(/\/$/, '') + '/' + name : name)
          }
        />
      </Space>
      {error && <Alert type="error" content={error} />}
    </Space>
  );
}

export function RepositoryDirectory({
  repositoryId,
  ...props
}: Props & { repositoryId: string }) {
  return (
    <FolderPicker
      {...props}
      requestPath={
        '/file-storage-policies/repositories/' +
        encodeURIComponent(repositoryId) +
        '/folders?' +
        new URLSearchParams({ folder: props.folder })
      }
    />
  );
}
