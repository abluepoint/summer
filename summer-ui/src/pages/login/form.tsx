import { Form, Input, Button, Alert, Checkbox } from '@arco-design/web-react';
import { FormInstance } from '@arco-design/web-react/es/Form';
import { IconLock, IconUser } from '@arco-design/web-react/icon';
import React, { useRef, useState } from 'react';
import useLocale from '@/utils/useLocale';
import locale from './locale';
import styles from './style/index.module.less';
import { prepareManualLogin } from '@/auth/oidc';
import { useSystemBranding } from '@/systemBranding';

import { submitLogin } from './request';

export default function LoginForm() {
  const formRef = useRef<FormInstance>();
  const [errorMessage, setErrorMessage] = useState('');
  const [loading, setLoading] = useState(false);
  const t = useLocale(locale);
  const { branding } = useSystemBranding();

  async function onSubmitClick() {
    let values: { username: string; password: string; rememberMe?: boolean };
    try {
      values = await formRef.current.validate();
    } catch {
      return;
    }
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
    <div className={styles['login-form-wrapper']}>
      <div className={styles['login-form-title']}>
        {t['login.form.title'].replace('{name}', () => branding.name)}
      </div>
      {new URLSearchParams(window.location.search).has('error') && (
        <Alert type="error" content={t['login.form.invalidCredentials']} />
      )}
      {new URLSearchParams(window.location.search).has('logout') && (
        <Alert type="success" content={t['login.form.loggedOut']} />
      )}
      {new URLSearchParams(window.location.search).has('logoutError') && (
        <Alert type="error" content={t['login.form.logoutError']} />
      )}
      {errorMessage && <Alert type="error" content={errorMessage} />}
      <Form className={styles['login-form']} layout="vertical" ref={formRef}>
        <Form.Item
          field="username"
          rules={[{ required: true, message: t['login.form.userName.errMsg'] }]}
        >
          <Input
            prefix={<IconUser />}
            autoComplete="username"
            placeholder={t['login.form.userName.placeholder']}
            onPressEnter={onSubmitClick}
          />
        </Form.Item>
        <Form.Item
          field="password"
          rules={[{ required: true, message: t['login.form.password.errMsg'] }]}
        >
          <Input.Password
            prefix={<IconLock />}
            autoComplete="current-password"
            placeholder={t['login.form.password.placeholder']}
            onPressEnter={onSubmitClick}
          />
        </Form.Item>
        <Form.Item field="rememberMe" triggerPropName="checked">
          <Checkbox>{t['login.form.rememberMe']}</Checkbox>
        </Form.Item>
        <Button type="primary" long onClick={onSubmitClick} loading={loading}>
          {t['login.form.login']}
        </Button>
      </Form>
    </div>
  );
}
