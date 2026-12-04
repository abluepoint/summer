import React, { useEffect, useRef, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Form,
  Input,
  Modal,
  Space,
  Tag,
  Typography,
} from '@arco-design/web-react';
import useLocale from '@/utils/useLocale';
import {
  saveSecurityContact,
  sendSecurityEmailCode,
  SecurityContacts,
} from './api';
import locale from './locale';
import styles from './style/profile.module.less';

type EmailForm = {
  securityEmail?: string;
  currentPassword: string;
  verificationCode?: string;
};

const formId = 'personal-security-email-verification';
const titleId = formId + '-title';
const emailLabelId = formId + '-email-label';
const passwordLabelId = formId + '-password-label';
const codeLabelId = formId + '-code-label';

export default function SecurityEmailVerification({
  email,
  verified,
  username,
  onSaved,
}: {
  email: string | null;
  verified: boolean;
  username: string;
  onSaved: (contacts: SecurityContacts) => void;
}) {
  const t = useLocale(locale);
  const trigger = useRef<HTMLButtonElement>();
  const [visible, setVisible] = useState(false);
  const [pending, setPending] = useState<'send' | 'save'>();
  const [retryAt, setRetryAt] = useState(0);
  const [secondsLeft, setSecondsLeft] = useState(0);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [saved, setSaved] = useState(false);
  const [form] = Form.useForm<EmailForm>();
  const draft = Form.useWatch('securityEmail', form)?.trim();
  const title = t['personalSecurity.securityEmail'];

  useEffect(() => {
    if (!retryAt) return;
    function tick() {
      const remaining = Math.max(0, Math.ceil((retryAt - Date.now()) / 1000));
      setSecondsLeft(remaining);
      if (!remaining) setRetryAt(0);
    }
    tick();
    const timer = window.setInterval(tick, 1000);
    return () => window.clearInterval(timer);
  }, [retryAt]);

  async function sendCode() {
    if (pending || secondsLeft) return;
    setError('');
    const details = await form
      .validate(['securityEmail', 'currentPassword'])
      .catch(() => null);
    if (!details?.currentPassword) return;
    const recipient = details.securityEmail?.trim();
    if (!recipient) {
      form.setFields({
        securityEmail: { error: t['personalSecurity.emailRequired'] },
      });
      return;
    }
    setPending('send');
    try {
      const delivery = await sendSecurityEmailCode(
        recipient,
        details.currentPassword
      );
      form.setFieldValue('verificationCode', '');
      setNotice(
        t['personalSecurity.codeSent'].replace(
          '{minutes}',
          String(delivery.expiresInSeconds / 60)
        )
      );
      setSecondsLeft(delivery.retryAfterSeconds);
      setRetryAt(Date.now() + delivery.retryAfterSeconds * 1000);
    } catch (failure) {
      setError(failure.message || t['personalSecurity.codeSendFailed']);
    } finally {
      setPending(undefined);
    }
  }

  async function submit({
    securityEmail,
    currentPassword,
    verificationCode,
  }: EmailForm) {
    if (pending) return;
    setPending('save');
    setError('');
    try {
      const contacts = await saveSecurityContact(
        'securityEmail',
        securityEmail?.trim() || null,
        currentPassword,
        verificationCode
      );
      onSaved(contacts);
      setVisible(false);
      setSaved(true);
    } catch (failure) {
      setError(failure.message || t['userSetting.saveFailed']);
    } finally {
      setPending(undefined);
    }
  }

  return (
    <>
      <Card
        title={
          <h2 id="personal-securityEmail-title" className={styles.cardTitle}>
            {title}
          </h2>
        }
        extra={
          <Button
            type="outline"
            aria-haspopup="dialog"
            onClick={(event) => {
              trigger.current = event.currentTarget as HTMLButtonElement;
              setSaved(false);
              form.setFieldsValue({
                securityEmail: email ?? '',
                currentPassword: '',
                verificationCode: '',
              });
              setVisible(true);
            }}
          >
            {t[email ? 'userSetting.btn.edit' : 'personalSecurity.contactSet']}
          </Button>
        }
      >
        <Space wrap>
          <Typography.Text>
            {email
              ? `${email[0]}••••${email.slice(email.lastIndexOf('@'))}`
              : t['personalSecurity.contactUnset']}
          </Typography.Text>
          {email && (
            <Tag color={verified ? 'green' : undefined}>
              {
                t[
                  verified
                    ? 'personalSecurity.contactVerified'
                    : 'personalSecurity.contactUnverified'
                ]
              }
            </Tag>
          )}
        </Space>
        <div role="status" className={saved ? styles.feedback : undefined}>
          {saved && (
            <Typography.Text type="success">
              {t['userSetting.saveSuccess']}
            </Typography.Text>
          )}
        </div>
      </Card>

      <Modal
        visible={visible}
        title={
          <span id={titleId}>
            {
              t[
                email
                  ? 'personalSecurity.editSecurityEmail'
                  : 'personalSecurity.setSecurityEmail'
              ]
            }
          </span>
        }
        style={{ width: 'min(480px, calc(100vw - 32px))' }}
        focusLock
        autoFocus
        unmountOnExit
        maskClosable={false}
        escToExit={!pending}
        closable={!pending}
        onCancel={() => setVisible(false)}
        afterClose={() => {
          form.resetFields();
          setError('');
          setNotice('');
          trigger.current?.focus();
        }}
        okText={
          t[draft ? 'personalSecurity.verifyAndSave' : 'userSetting.save']
        }
        cancelText={t['userSetting.btn.cancel']}
        confirmLoading={pending === 'save'}
        okButtonProps={{
          form: formId,
          htmlType: 'submit',
          disabled: !!pending,
        }}
        cancelButtonProps={{ disabled: !!pending }}
      >
        <Form<EmailForm>
          form={form}
          id={formId}
          layout="vertical"
          aria-labelledby={titleId}
          disabled={!!pending}
          onSubmit={submit}
        >
          <input
            type="text"
            name="username"
            autoComplete="username"
            value={username}
            readOnly
            hidden
          />
          <Form.Item
            field="securityEmail"
            label={<span id={emailLabelId}>{title}</span>}
            extra={t['personalSecurity.contactOptional']}
            rules={[
              { type: 'email', message: t['personalSecurity.emailRequired'] },
            ]}
          >
            <Input
              type="email"
              name="securityEmail"
              aria-labelledby={emailLabelId}
              autoComplete="email"
              maxLength={200}
              onChange={() => {
                form.setFieldValue('verificationCode', '');
                setNotice('');
                setError('');
              }}
            />
          </Form.Item>
          <Form.Item
            field="currentPassword"
            label={
              <span id={passwordLabelId}>
                {t['personalSecurity.currentPassword']}
              </span>
            }
            rules={[{ required: true }]}
          >
            <Input.Password
              name="currentPassword"
              aria-labelledby={passwordLabelId}
              autoComplete="current-password"
              maxLength={200}
            />
          </Form.Item>
          {draft && (
            <>
              <Form.Item>
                <Button
                  htmlType="button"
                  loading={pending === 'send'}
                  disabled={!!pending || !!secondsLeft}
                  onClick={sendCode}
                >
                  {t['personalSecurity.sendCode']}
                  {secondsLeft ? ` (${secondsLeft}s)` : ''}
                </Button>
              </Form.Item>
              <Form.Item
                field="verificationCode"
                label={
                  <span id={codeLabelId}>
                    {t['personalSecurity.verificationCode']}
                  </span>
                }
                rules={[
                  {
                    required: true,
                    match: /^[0-9]{6}$/,
                    message: t['personalSecurity.codeFormat'],
                  },
                ]}
              >
                <Input
                  name="verificationCode"
                  aria-labelledby={codeLabelId}
                  type="text"
                  inputMode="numeric"
                  autoComplete="one-time-code"
                  pattern="[0-9]{6}"
                  maxLength={6}
                  required
                />
              </Form.Item>
            </>
          )}
        </Form>
        {error && (
          <div role="alert">
            <Alert type="error" content={error} />
          </div>
        )}
        <div role="status">
          {notice && <Typography.Text type="success">{notice}</Typography.Text>}
        </div>
      </Modal>
    </>
  );
}
