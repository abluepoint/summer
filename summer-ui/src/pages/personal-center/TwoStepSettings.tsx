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
import { restartLoginManually } from '@/auth/oidc';
import useLocale from '@/utils/useLocale';
import useResendCooldown from '@/utils/useResendCooldown';
import {
  readTwoStep,
  saveTwoStep,
  sendTwoStepEmail,
  startAuthenticatorSetup,
  TwoStepFactor,
  TwoStepState,
} from './api';
import locale from './locale';
import { securityTabPath } from './navigation';
import styles from './style/profile.module.less';

const formId = 'personal-two-step-form';
type Fields = { currentPassword: string; verificationCode: string };
type Editor = { factor: TwoStepFactor; enabled: boolean };

export default function TwoStepSettings({
  username,
  emailVersion,
}: {
  username: string;
  emailVersion: number;
}) {
  const t = useLocale(locale);
  const [state, setState] = useState<TwoStepState>();
  const [loadError, setLoadError] = useState(false);
  const [attempt, setAttempt] = useState(0);
  const [editor, setEditor] = useState<Editor>();
  const [visible, setVisible] = useState(false);
  const [busy, setBusy] = useState<'prepare' | 'save'>();
  const [setup, setSetup] = useState<{ secret: string; qrCode: string }>();
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [needsLogin, setNeedsLogin] = useState(false);
  const [form] = Form.useForm<Fields>();
  const trigger = useRef<HTMLButtonElement>();
  const cooldown = useResendCooldown();

  useEffect(() => {
    let current = true;
    setLoadError(false);
    readTwoStep()
      .then((result) => {
        if (current) setState(result);
      })
      .catch(() => {
        if (current) setLoadError(true);
      });
    return () => {
      current = false;
    };
  }, [attempt, emailVersion]);

  const isEmail = editor?.factor === 'EMAIL';
  const needsSetup = editor?.factor === 'AUTHENTICATOR' && editor.enabled;
  const showCode = !!editor && (!needsSetup || !!setup);
  const methodLabel = (factor: TwoStepFactor) =>
    t[factor === 'EMAIL' ? 'twoStep.email' : 'twoStep.authenticator'];

  async function prepare() {
    if (!editor || busy || (isEmail && cooldown.remaining)) return;
    setError('');
    const fields = await form.validate(['currentPassword']).catch(() => null);
    if (!fields?.currentPassword) return;
    setBusy('prepare');
    try {
      if (isEmail) {
        const delivery = await sendTwoStepEmail(fields.currentPassword);
        cooldown.start(delivery.retryAfterSeconds);
        setNotice(
          t['personalSecurity.codeSent'].replace(
            '{minutes}',
            String(delivery.expiresInSeconds / 60)
          )
        );
      } else {
        setSetup(await startAuthenticatorSetup(fields.currentPassword));
      }
      form.setFieldValue('verificationCode', '');
    } catch (failure) {
      setError(failure.message || t['twoStep.prepareFailed']);
    } finally {
      setBusy(undefined);
    }
  }

  async function loginAgain() {
    try {
      await restartLoginManually(securityTabPath);
    } catch {
      setNeedsLogin(true);
    }
  }

  async function submit({ currentPassword, verificationCode }: Fields) {
    if (!editor || busy || !showCode) return;
    setBusy('save');
    setError('');
    try {
      setState(
        await saveTwoStep(
          editor.factor,
          editor.enabled,
          currentPassword,
          verificationCode
        )
      );
      setVisible(false);
      setNeedsLogin(true);
      await loginAgain();
    } catch (failure) {
      setError(failure.message || t['userSetting.saveFailed']);
    } finally {
      setBusy(undefined);
    }
  }

  function method(factor: TwoStepFactor, enabled: boolean, available: boolean) {
    return (
      <Space wrap>
        <Typography.Text>{methodLabel(factor)}</Typography.Text>
        <Tag color={enabled ? 'green' : undefined}>
          {t[enabled ? 'twoStep.enabled' : 'twoStep.disabled']}
        </Tag>
        <Button
          type="outline"
          aria-haspopup="dialog"
          disabled={!available || needsLogin}
          aria-label={t[
            enabled ? 'twoStep.disableMethod' : 'twoStep.enableMethod'
          ].replace('{method}', methodLabel(factor))}
          onClick={(event) => {
            trigger.current = event.currentTarget as HTMLButtonElement;
            setEditor({ factor, enabled: !enabled });
            setVisible(true);
          }}
        >
          {t[enabled ? 'twoStep.disable' : 'twoStep.enable']}
        </Button>
      </Space>
    );
  }

  return (
    <Card title={<h2 className={styles.cardTitle}>{t['twoStep.title']}</h2>}>
      {loadError ? (
        <Alert
          type="error"
          content={t['twoStep.loadFailed']}
          action={
            <Button onClick={() => setAttempt((value) => value + 1)}>
              {t['userSetting.retry']}
            </Button>
          }
        />
      ) : (
        state && (
          <Space direction="vertical" align="start">
            <Typography.Text type="secondary">
              {t['twoStep.description']}
            </Typography.Text>
            {method('EMAIL', state.emailEnabled, state.emailAvailable)}
            {!state.emailAvailable && (
              <Typography.Text type="secondary">
                {t['twoStep.verifyEmailFirst']}
              </Typography.Text>
            )}
            {method('AUTHENTICATOR', state.authenticatorEnabled, true)}
          </Space>
        )
      )}
      {needsLogin && (
        <Alert
          type="info"
          content={t['twoStep.relogin']}
          action={
            <Button onClick={loginAgain}>
              {t['personalSecurity.loginAgain']}
            </Button>
          }
        />
      )}
      <Modal
        visible={visible}
        title={
          editor &&
          t[
            editor.enabled ? 'twoStep.enableMethod' : 'twoStep.disableMethod'
          ].replace('{method}', methodLabel(editor.factor))
        }
        style={{ width: 'min(500px, calc(100vw - 32px))' }}
        focusLock
        autoFocus
        unmountOnExit
        maskClosable={false}
        escToExit={!busy}
        closable={!busy}
        onCancel={() => setVisible(false)}
        afterClose={() => {
          form.resetFields();
          setSetup(undefined);
          setEditor(undefined);
          setError('');
          setNotice('');
          trigger.current?.focus();
        }}
        okText={t['twoStep.verifyAndSave']}
        cancelText={t['userSetting.btn.cancel']}
        confirmLoading={busy === 'save'}
        okButtonProps={{
          form: formId,
          htmlType: 'submit',
          disabled: !showCode || !!busy,
        }}
        cancelButtonProps={{ disabled: !!busy }}
      >
        <Form<Fields>
          form={form}
          id={formId}
          layout="vertical"
          disabled={!!busy}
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
            field="currentPassword"
            label={
              <span id={formId + '-password'}>
                {t['personalSecurity.currentPassword']}
              </span>
            }
            rules={[{ required: true }]}
          >
            <Input.Password
              name="currentPassword"
              autoComplete="current-password"
              aria-labelledby={formId + '-password'}
              maxLength={200}
            />
          </Form.Item>
          {(isEmail || (needsSetup && !setup)) && (
            <Form.Item>
              <Button
                htmlType="button"
                loading={busy === 'prepare'}
                disabled={!!busy || (isEmail && !!cooldown.remaining)}
                onClick={prepare}
              >
                {t[isEmail ? 'personalSecurity.sendCode' : 'twoStep.generate']}
                {isEmail && cooldown.remaining
                  ? ` (${cooldown.remaining}s)`
                  : ''}
              </Button>
            </Form.Item>
          )}
          {setup && (
            <Form.Item>
              <Space direction="vertical" align="start">
                <Typography.Text>{t['twoStep.scanQr']}</Typography.Text>
                <img
                  src={setup.qrCode}
                  width={208}
                  height={208}
                  style={{ maxWidth: '100%', height: 'auto' }}
                  alt={t['twoStep.qrAlt']}
                />
                <Typography.Text copyable>{setup.secret}</Typography.Text>
              </Space>
            </Form.Item>
          )}
          {showCode && (
            <Form.Item
              field="verificationCode"
              label={
                <span id={formId + '-code'}>
                  {
                    t[
                      isEmail
                        ? 'personalSecurity.verificationCode'
                        : 'twoStep.authenticatorCode'
                    ]
                  }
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
                aria-labelledby={formId + '-code'}
                inputMode="numeric"
                autoComplete="one-time-code"
                maxLength={6}
                pattern="[0-9]{6}"
                required
              />
            </Form.Item>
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
    </Card>
  );
}
