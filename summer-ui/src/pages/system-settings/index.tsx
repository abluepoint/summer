import React, { useEffect, useRef, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Form,
  Input,
  Space,
  Typography,
} from '@arco-design/web-react';
import { useInterfaceOperations } from '@/auth/useInterfaceOperations';
import { call } from '@/pages/permissions/api';
import AvatarCropDialog from '@/pages/personal-center/AvatarCropDialog';
import { base, useDirectory } from '@/pages/platform/directory';
import {
  SystemBranding,
  SystemLogo,
  useSystemBranding,
} from '@/systemBranding';

const path = '/system-settings';
const saveOperation = 'systemSettings.save';
const logoStorageError =
  '系统 Logo 存储库未配置，请先在「文件管理 → 文件存储策略」中配置';
type Settings = {
  branding: SystemBranding;
  revision: number;
  logoStorageConfigured: boolean;
};
type TextFields = Pick<SystemBranding, 'name' | 'filingInformation'>;
type LogoDraft = { file: File; preview: string } | 'remove';

export default function SystemSettingsPage() {
  const { data, error, reload } = useDirectory<Settings>(path);
  const operations = useInterfaceOperations({ kind: 'PLATFORM' }, [
    saveOperation,
  ]);

  return (
    <Card
      title={<span id="system-settings-title">系统设置</span>}
      loading={!data && !error}
    >
      {error && (
        <Alert
          type="error"
          content={error}
          action={<Button onClick={reload}>重试</Button>}
        />
      )}
      {data && (
        <SettingsForm
          key={data.revision}
          initial={data}
          canSave={Boolean(operations[saveOperation])}
          reload={reload}
        />
      )}
    </Card>
  );
}

function SettingsForm({
  initial,
  canSave,
  reload,
}: {
  initial: Settings;
  canSave: boolean;
  reload: () => Promise<void>;
}) {
  const [form] = Form.useForm<TextFields>();
  const { setBranding } = useSystemBranding();
  const [saved, setSaved] = useState(initial);
  const [draft, setDraft] = useState<LogoDraft>();
  const [cropFile, setCropFile] = useState<File>();
  const [imageError, setImageError] = useState('');
  const [failure, setFailure] =
    useState<{ message: string; status?: number }>();
  const [notice, setNotice] = useState('');
  const [busy, setBusy] = useState(false);
  const saving = useRef(false);
  const picker = useRef<HTMLInputElement>(null);
  const pickerButton = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    if (draft && draft !== 'remove') {
      return () => URL.revokeObjectURL(draft.preview);
    }
  }, [draft]);

  const logoUrl =
    draft === 'remove' ? undefined : draft?.preview || saved.branding.logoUrl;

  function closeCrop() {
    setCropFile(undefined);
    window.requestAnimationFrame(() => pickerButton.current?.focus());
  }

  async function save(values: TextFields) {
    if (!canSave || saving.current || cropFile) return;
    saving.current = true;
    setBusy(true);
    setFailure(undefined);
    setNotice('');
    const body = new FormData();
    body.set('name', values.name.trim());
    body.set('filingInformation', values.filingInformation?.trim() || '');
    body.set('revision', String(saved.revision));
    if (draft === 'remove') body.set('removeLogo', 'true');
    else if (draft) body.set('logo', draft.file);
    try {
      const result = await call<Settings>(base, path, 'PUT', body);
      setSaved(result);
      setBranding(result.branding);
      form.setFieldsValue(result.branding);
      setDraft(undefined);
      setImageError('');
      setNotice('系统设置已保存');
    } catch (error) {
      setFailure({
        message: error.message || '保存失败，请重试',
        status: error.status,
      });
    } finally {
      saving.current = false;
      setBusy(false);
    }
  }

  return (
    <>
      <Form
        form={form}
        layout="vertical"
        style={{ maxWidth: 480 }}
        aria-labelledby="system-settings-title"
        action={base + path}
        method="post"
        disabled={!canSave || busy}
        initialValues={initial.branding}
        onSubmit={(values) => void save(values)}
      >
        <Form.Item
          field="name"
          label="系统名称"
          rules={[
            {
              required: true,
              validator: (value, callback) =>
                callback(value?.trim() ? undefined : '请输入系统名称'),
            },
          ]}
        >
          <Input name="name" maxLength={64} />
        </Form.Item>
        <Form.Item
          label="系统 Logo"
          extra={
            <span id="system-logo-hint">支持 JPG、PNG，保存时自动压缩。</span>
          }
        >
          {/* Keep the picker mounted when returning from the file dialog refreshes permissions. */}
          <input
            ref={picker}
            type="file"
            name="logo"
            hidden
            accept="image/jpeg,image/png"
            onChange={(event) => {
              const file = event.currentTarget.files?.[0];
              event.currentTarget.value = '';
              if (!file) return;
              if (
                !file.size ||
                (file.type && !['image/jpeg', 'image/png'].includes(file.type))
              ) {
                setImageError('请选择有效的 JPG 或 PNG 图片');
                return;
              }
              setImageError('');
              setCropFile(file);
            }}
          />
          <Space wrap>
            <SystemLogo src={logoUrl} size={48} />
            {canSave && (
              <>
                <Button
                  ref={pickerButton}
                  htmlType="button"
                  disabled={busy}
                  aria-describedby={
                    imageError
                      ? 'system-logo-hint system-logo-error'
                      : 'system-logo-hint'
                  }
                  onClick={() => {
                    if (saved.logoStorageConfigured === false) {
                      setImageError(logoStorageError);
                      return;
                    }
                    picker.current?.click();
                  }}
                >
                  更换 Logo
                </Button>
                {(logoUrl || draft === 'remove') && (
                  <Button
                    type="text"
                    htmlType="button"
                    disabled={busy}
                    onClick={() => {
                      setDraft(
                        draft !== 'remove' && saved.branding.logoUrl
                          ? 'remove'
                          : undefined
                      );
                      setImageError('');
                    }}
                  >
                    {draft === 'remove' ? '撤销移除' : '移除 Logo'}
                  </Button>
                )}
              </>
            )}
          </Space>
          <div id="system-logo-error" role="alert">
            {imageError && (
              <Typography.Text type="error">{imageError}</Typography.Text>
            )}
          </div>
        </Form.Item>
        <Form.Item field="filingInformation" label="备案信息">
          <Input name="filingInformation" maxLength={200} />
        </Form.Item>
        {failure && (
          <Form.Item>
            <div role="alert">
              <Alert type="error" content={failure.message} />
            </div>
          </Form.Item>
        )}
        {canSave && (
          <Space wrap>
            <Button type="primary" htmlType="submit" loading={busy}>
              保存
            </Button>
            {failure?.status === 409 && !failure.message.includes('存储策略') && (
              <Button htmlType="button" onClick={reload}>
                重新加载
              </Button>
            )}
            <span role="status">{notice}</span>
          </Space>
        )}
      </Form>
      {cropFile && (
        <AvatarCropDialog
          file={cropFile}
          title="裁剪系统 Logo"
          previewLabel="系统 Logo 预览"
          outputSize={240}
          fileName="system-logo"
          onCancel={closeCrop}
          onConfirm={(file) => {
            setDraft({ file, preview: URL.createObjectURL(file) });
            closeCrop();
          }}
        />
      )}
    </>
  );
}
