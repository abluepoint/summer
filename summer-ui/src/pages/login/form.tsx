import { Form, Input, Button, Alert, Checkbox } from '@arco-design/web-react';
import type { RefInputType } from '@arco-design/web-react/es/Input';
import {
  IconEye,
  IconEyeInvisible,
  IconLock,
  IconUser,
} from '@arco-design/web-react/icon';
import React, { useRef, useState } from 'react';
import useLocale from '@/utils/useLocale';
import { prepareManualLogin } from '@/auth/oidc';
import locale from './locale';
import { submitLogin } from './request';
import styles from './style/index.module.less';

type LoginValues = {
  username: string;
  password: string;
  rememberMe?: boolean;
};

export default function LoginForm() {
  const username = useRef<RefInputType>(null);
  const password = useRef<RefInputType>(null);
  const [passwordVisible, setPasswordVisible] = useState(false);
  const [errorMessage, setErrorMessage] = useState('');
  const [loading, setLoading] = useState(false);
  const t = useLocale(locale);
  const query = new URLSearchParams(window.location.search);

  async function onSubmit(values: LoginValues) {
    if (loading) return;
    setLoading(true);
    setErrorMessage('');
    try {
      prepareManualLogin();
      await submitLogin({
        username: values.username,
        password: values.password,
        ...(values.rememberMe ? { rememberMe: 'true' } : {}),
      });
    } catch {
      setErrorMessage(t['login.form.csrfError']);
      setLoading(false);
    }
  }

  return (
    <>
      {query.has('error') && (
        <Alert type="error" content={t['login.form.invalidCredentials']} />
      )}
      {query.has('logout') && (
        <Alert type="success" content={t['login.form.loggedOut']} />
      )}
      {query.has('logoutError') && (
        <Alert type="error" content={t['login.form.logoutError']} />
      )}
      {errorMessage && <Alert type="error" content={errorMessage} />}
      <Form
        className={styles.credentials}
        layout="vertical"
        requiredSymbol={false}
        method="post"
        action="/login"
        noValidate
        onSubmit={onSubmit}
        onSubmitFailed={(errors) => {
          const firstInvalid = errors.username ? username : password;
          firstInvalid.current?.focus();
        }}
      >
        <Form.Item
          field="username"
          label={t['login.form.userName.label']}
          rules={[{ required: true, message: t['login.form.userName.errMsg'] }]}
        >
          <Input
            ref={username}
            name="username"
            required
            prefix={<IconUser />}
            autoComplete="username"
            autoCapitalize="none"
            autoCorrect="off"
            spellCheck={false}
            placeholder={t['login.form.userName.placeholder']}
          />
        </Form.Item>
        <Form.Item
          field="password"
          label={t['login.form.password.label']}
          rules={[{ required: true, message: t['login.form.password.errMsg'] }]}
        >
          <Input.Password
            ref={password}
            name="password"
            required
            prefix={<IconLock />}
            autoComplete="current-password"
            placeholder={t['login.form.password.placeholder']}
            visibility={passwordVisible}
            visibilityToggle={false}
            suffix={
              <Button
                className={styles.visibility}
                type="text"
                htmlType="button"
                aria-label={t['login.form.showPassword']}
                aria-pressed={passwordVisible}
                icon={passwordVisible ? <IconEye /> : <IconEyeInvisible />}
                onClick={(event) => {
                  event.stopPropagation();
                  setPasswordVisible(!passwordVisible);
                }}
              />
            }
          />
        </Form.Item>
        <Form.Item field="rememberMe" triggerPropName="checked">
          <Checkbox>{t['login.form.rememberMe']}</Checkbox>
        </Form.Item>
        <Button type="primary" long htmlType="submit" loading={loading}>
          {t['login.form.login']}
        </Button>
      </Form>
    </>
  );
}
