import React, { useEffect, useRef, useState } from 'react';
import {
  Alert,
  Avatar,
  Button,
  Form,
  Input,
  Modal,
  Radio,
  Space,
  Typography,
} from '@arco-design/web-react';
import { IconApps, IconCamera } from '@arco-design/web-react/icon';
import useLocale from '@/utils/useLocale';
import AvatarCropDialog from '../personal-center/AvatarCropDialog';
import {
  ApplicationProfile,
  ApplicationProfileWriteResult,
  saveApplicationProfile,
} from './api';
import locale from './locale';

type Props = {
  application?: ApplicationProfile;
  enterpriseId: string;
  onClose: () => void;
  onSaved: (result: ApplicationProfileWriteResult) => void;
  failureText: (error: unknown) => string;
};

type ApplicationValues = {
  name: string;
  description: string;
  serviceUrl?: string | null;
  servicePath?: string | null;
  accessType?: 'SERVICE' | 'PROXY';
};

export function isApplicationServicePath(value: string) {
  return /^\/apps\/[a-z0-9][a-z0-9-]{0,63}$/.test(value);
}

export function isServiceUrl(value: string) {
  if (!/^https?:\/\/[^/\\\s]/i.test(value) || /[\\\s]/.test(value))
    return false;
  try {
    const url = new URL(value);
    return (
      Boolean(url.hostname) &&
      !url.username &&
      !url.password &&
      url.port !== '0'
    );
  } catch {
    return false;
  }
}

export default function ApplicationForm({
  application,
  enterpriseId,
  onClose,
  onSaved,
  failureText,
}: Props) {
  const t = { ...useLocale(), ...useLocale(locale) };
  const [iconDraft, setIconDraft] = useState<
    { file: File; preview: string } | 'delete'
  >();
  const [cropFile, setCropFile] = useState<File>();
  const [imageError, setImageError] = useState('');
  const [failure, setFailure] = useState('');
  const [busy, setBusy] = useState(false);
  const [form] = Form.useForm<ApplicationValues>();
  const [accessType, setAccessType] = useState(
    application?.servicePath ? 'PROXY' : 'SERVICE'
  );
  const proxy = accessType === 'PROXY';
  const saving = useRef(false);
  const input = useRef<HTMLInputElement>(null);
  const cropTrigger = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    if (iconDraft && iconDraft !== 'delete') {
      return () => URL.revokeObjectURL(iconDraft.preview);
    }
  }, [iconDraft]);

  const removingIcon = iconDraft === 'delete';
  const iconUrl = removingIcon
    ? undefined
    : iconDraft?.preview || application?.iconUrl;
  const title =
    t[application ? 'oauthClients.editApplication' : 'oauthClients.create'];

  function closeCrop() {
    setCropFile(undefined);
    window.requestAnimationFrame(() =>
      cropTrigger.current?.focus({ preventScroll: true })
    );
  }

  function close() {
    if (saving.current || cropFile) return;
    const dirty =
      iconDraft ||
      (!application && proxy) ||
      (['name', 'description', 'serviceUrl', 'servicePath'] as const).some(
        (field) =>
          (form.getFieldValue(field) || '') !== (application?.[field] || '')
      );
    if (!dirty) {
      onClose();
      return;
    }
    Modal.confirm({
      title: t['oauthClients.discard'],
      okText: t['oauthClients.discardOk'],
      cancelText: t['oauthClients.cancel'],
      onOk: onClose,
    });
  }

  const save = async (values: ApplicationValues) => {
    if (saving.current || cropFile || (!application && !enterpriseId)) return;
    if (!values.name?.trim() || !values.description?.trim()) {
      setFailure(t['oauthClients.profileRequired']);
      return;
    }
    saving.current = true;
    setBusy(true);
    setFailure('');
    let result: ApplicationProfileWriteResult;
    try {
      const body = new FormData();
      body.set('name', values.name.trim());
      body.set('description', values.description.trim());
      body.set('serviceUrl', values.serviceUrl?.trim() || '');
      if (proxy) {
        if (!application) body.set('accessType', 'PROXY');
        body.set('servicePath', values.servicePath?.trim() || '');
      }
      if (application) {
        body.set('version', String(application.version));
        if (removingIcon) body.set('removeIcon', 'true');
      }
      if (iconDraft && iconDraft !== 'delete') body.set('icon', iconDraft.file);
      result = await saveApplicationProfile(body, application, enterpriseId);
    } catch (error) {
      setFailure(failureText(error));
      return;
    } finally {
      saving.current = false;
      setBusy(false);
    }
    onSaved(result);
  };

  const iconError = imageError && (
    <span id="application-icon-error" role="alert">
      {imageError}
    </span>
  );
  const iconHint = (
    <span id="application-icon-hint">
      {
        t[
          removingIcon
            ? 'oauthClients.iconDeletePending'
            : 'oauthClients.iconHint'
        ]
      }
    </span>
  );
  const iconControls = (
    <Space size={12} wrap>
      <Avatar size={56}>
        {iconUrl ? (
          <img src={iconUrl} alt="" />
        ) : (
          <IconApps aria-hidden="true" />
        )}
      </Avatar>
      <input
        type="file"
        hidden
        ref={input}
        disabled={busy}
        accept="image/png,image/jpeg"
        onChange={(event) => {
          const file = event.currentTarget.files?.[0];
          event.currentTarget.value = '';
          if (!file || saving.current) return;
          if (
            !file.size ||
            file.size > 2 * 1024 * 1024 ||
            (file.type && !['image/jpeg', 'image/png'].includes(file.type))
          ) {
            setImageError(t['oauthClients.iconInvalid']);
            return;
          }
          setImageError('');
          setCropFile(file);
        }}
      />
      <Button
        ref={cropTrigger}
        disabled={busy}
        htmlType="button"
        aria-describedby={
          imageError ? 'application-icon-error' : 'application-icon-hint'
        }
        icon={<IconCamera aria-hidden="true" />}
        onClick={() => input.current?.click()}
      >
        {t['oauthClients.changeIcon']}
      </Button>
      {(iconUrl || removingIcon) && (
        <Button
          type="text"
          htmlType="button"
          disabled={busy}
          status={removingIcon ? undefined : 'danger'}
          onClick={() => {
            setIconDraft(
              !removingIcon && application?.iconUrl ? 'delete' : undefined
            );
            setImageError('');
          }}
        >
          {
            t[
              removingIcon
                ? 'oauthClients.undoIconDelete'
                : 'oauthClients.removeIcon'
            ]
          }
        </Button>
      )}
    </Space>
  );

  return (
    <Modal
      title={<span id="application-profile-title">{title}</span>}
      visible
      footer={null}
      style={{ width: 'min(560px, calc(100vw - 32px))' }}
      maskClosable={false}
      escToExit={!busy && !cropFile}
      closable={!busy}
      onCancel={close}
    >
      <section
        className="application-profile-icon"
        aria-labelledby="application-icon-label"
      >
        <Typography.Text id="application-icon-label" bold>
          {t['oauthClients.icon']}
        </Typography.Text>
        {iconControls}
        <Typography.Text type="secondary">{iconHint}</Typography.Text>
        {iconError && (
          <Typography.Text type="error">{iconError}</Typography.Text>
        )}
      </section>
      {failure && (
        <div role="alert">
          <Alert type="error" content={failure} />
        </div>
      )}
      <Form
        id="application-profile-form"
        form={form}
        layout="vertical"
        aria-labelledby="application-profile-title"
        method="post"
        action="/api/security/applications"
        disabled={busy}
        initialValues={application || { accessType: 'SERVICE' }}
        onSubmit={(values) => void save(values)}
      >
        <Form.Item
          field="name"
          label={t['oauthClients.name']}
          rules={[{ required: true }]}
        >
          <Input name="name" maxLength={64} showWordLimit autoFocus />
        </Form.Item>
        {!application && (
          <Form.Item field="accessType" label={t['oauthClients.accessType']}>
            <Radio.Group
              name="accessType"
              aria-label={t['oauthClients.accessType']}
              onChange={setAccessType}
            >
              <Radio value="SERVICE">{t['oauthClients.oauthAccess']}</Radio>
              <Radio value="PROXY">{t['oauthClients.proxyAccess']}</Radio>
            </Radio.Group>
          </Form.Item>
        )}
        {proxy && (
          <Form.Item
            field="servicePath"
            label={t['oauthClients.servicePath']}
            extra={
              <span id="application-service-path-hint">
                {t['oauthClients.servicePathHint']}
              </span>
            }
            required
            validateTrigger="onBlur"
            rules={[
              {
                validator: (value, callback) =>
                  callback(
                    isApplicationServicePath(value?.trim() || '')
                      ? undefined
                      : t['oauthClients.servicePathInvalid']
                  ),
              },
            ]}
          >
            <Input
              name="servicePath"
              maxLength={70}
              placeholder="/apps/inventory"
              aria-required="true"
              aria-describedby="application-service-path-hint"
            />
          </Form.Item>
        )}
        <Form.Item
          field="serviceUrl"
          label={
            t[proxy ? 'oauthClients.proxyTarget' : 'oauthClients.serviceUrl']
          }
          extra={
            <span id="application-service-url-hint">
              {
                t[
                  proxy
                    ? 'oauthClients.proxyTargetHint'
                    : 'oauthClients.serviceUrlHint'
                ]
              }
            </span>
          }
          required={proxy}
          validateTrigger={proxy ? 'onBlur' : undefined}
          rules={[
            {
              validator: (value, callback) => {
                const address = value?.trim();
                callback(
                  (proxy && !address) || (address && !isServiceUrl(address))
                    ? t['oauthClients.serviceUrlInvalid']
                    : undefined
                );
              },
            },
          ]}
        >
          <Input
            name="serviceUrl"
            type="url"
            autoComplete="url"
            aria-required={proxy || undefined}
            aria-describedby="application-service-url-hint"
            maxLength={2048}
            placeholder="http://service.example:8080"
          />
        </Form.Item>
        <Form.Item
          field="description"
          label={t['oauthClients.applicationDescription']}
          rules={[{ required: true }]}
        >
          <Input.TextArea name="description" maxLength={200} showWordLimit />
        </Form.Item>
        <div className="application-profile-actions">
          <Space>
            <Button htmlType="button" disabled={busy} onClick={close}>
              {t['oauthClients.cancel']}
            </Button>
            <Button type="primary" htmlType="submit" loading={busy}>
              {t['oauthClients.save']}
            </Button>
          </Space>
        </div>
      </Form>
      {cropFile && (
        <AvatarCropDialog
          file={cropFile}
          title={t['oauthClients.cropIcon']}
          previewLabel={t['oauthClients.cropIconPreview']}
          outputSize={240}
          fileName="application-icon"
          onCancel={closeCrop}
          onConfirm={(file) => {
            setIconDraft({ file, preview: URL.createObjectURL(file) });
            closeCrop();
          }}
        />
      )}
    </Modal>
  );
}
