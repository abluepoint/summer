import React, { useEffect, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Form,
  Input,
  List,
  Popconfirm,
  Skeleton,
  Space,
  Tag,
  Typography,
} from '@arco-design/web-react';
import { restartLoginManually } from '@/auth/oidc';
import useLocale from '@/utils/useLocale';
import type { SessionPage } from '../sessions/api';
import {
  changePassword,
  readPersonalSessions,
  revokePersonalSession,
} from './api';
import locale from './locale';
import { securityTabPath } from './navigation';
import PersonalSecurityContacts from './securityContacts';
import styles from './style/profile.module.less';

type Passwords = {
  currentPassword: string;
  newPassword: string;
  confirmation: string;
};

function LoginPassword({ username }: { username: string }) {
  const t = useLocale(locale);
  const [editing, setEditing] = useState(false);
  const [saving, setSaving] = useState(false);
  const [changed, setChanged] = useState(false);
  const [error, setError] = useState('');

  async function loginAgain() {
    try {
      await restartLoginManually(securityTabPath);
    } catch {
      setError(t['personalSecurity.loginFailed']);
    }
  }

  async function save({
    currentPassword,
    newPassword,
    confirmation,
  }: Passwords) {
    if (saving || changed) return;
    setError('');
    if (newPassword !== confirmation) {
      setError(t['personalSecurity.passwordMismatch']);
      return;
    }
    if (new TextEncoder().encode(newPassword).length > 72) {
      setError(t['personalSecurity.passwordLength']);
      return;
    }
    setSaving(true);
    try {
      const result = await changePassword(currentPassword, newPassword);
      if (!result.changed)
        throw new Error(t['personalSecurity.passwordFailed']);
      setEditing(false);
      setChanged(true);
      await loginAgain();
    } catch (failure) {
      setError(failure.message || t['personalSecurity.passwordFailed']);
    } finally {
      setSaving(false);
    }
  }

  return (
    <Card
      title={
        <h2 id="login-password-title" className={styles.cardTitle}>
          {t['userSetting.security.password']}
        </h2>
      }
      extra={
        !editing &&
        !changed && (
          <Button type="outline" onClick={() => setEditing(true)}>
            {t['personalSecurity.changePassword']}
          </Button>
        )
      }
    >
      <Typography.Paragraph type="secondary">
        {t['personalSecurity.passwordHelp']}
      </Typography.Paragraph>
      {changed ? (
        <>
          <div role="status">
            <Typography.Paragraph type="success">
              {t['personalSecurity.passwordChanged']}
            </Typography.Paragraph>
          </div>
          <Button type="primary" onClick={loginAgain}>
            {t['personalSecurity.loginAgain']}
          </Button>
        </>
      ) : (
        editing && (
          <Form<Passwords>
            layout="vertical"
            className={styles.form}
            aria-labelledby="login-password-title"
            autoComplete="on"
            onSubmit={save}
            scrollToFirstError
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
              label={t['personalSecurity.currentPassword']}
              rules={[{ required: true }]}
            >
              <Input.Password autoComplete="current-password" maxLength={200} />
            </Form.Item>
            <Form.Item
              field="newPassword"
              label={t['personalSecurity.newPassword']}
              rules={[{ required: true, minLength: 12 }]}
              extra={t['personalSecurity.passwordLength']}
            >
              <Input.Password autoComplete="new-password" maxLength={72} />
            </Form.Item>
            <Form.Item
              field="confirmation"
              label={t['personalSecurity.confirmPassword']}
              rules={[{ required: true }]}
            >
              <Input.Password autoComplete="new-password" maxLength={72} />
            </Form.Item>
            <Space>
              <Button type="primary" htmlType="submit" loading={saving}>
                {t['personalSecurity.savePassword']}
              </Button>
              <Button
                disabled={saving}
                onClick={() => {
                  setEditing(false);
                  setError('');
                }}
              >
                {t['userSetting.btn.cancel']}
              </Button>
            </Space>
          </Form>
        )
      )}
      {error && (
        <Alert type="error" content={error} className={styles.feedback} />
      )}
    </Card>
  );
}

function LoginSessions() {
  const t = useLocale(locale);
  const [page, setPage] = useState<SessionPage>();
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [pending, setPending] = useState<string>();
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const controller = new AbortController();
    setError('');
    readPersonalSessions(controller.signal)
      .then((result) => {
        if (!controller.signal.aborted) setPage(result);
      })
      .catch((failure) => {
        if (!controller.signal.aborted)
          setError(
            failure.message || t['personalSecurity.sessionsUnavailable']
          );
      });
    return () => controller.abort();
  }, [attempt, t]);

  async function revoke(reference: string) {
    setPending(reference);
    setError('');
    setNotice('');
    try {
      await revokePersonalSession(reference);
      setPage((current) => ({
        ...current,
        items: current.items.filter(
          (session) => session.sessionRef !== reference
        ),
      }));
      setNotice(t['personalSecurity.sessionRevoked']);
    } catch (failure) {
      setError(failure.message || t['personalSecurity.sessionsUnavailable']);
    } finally {
      setPending(undefined);
    }
  }

  return (
    <Card
      title={
        <h2 className={styles.cardTitle}>{t['personalSecurity.sessions']}</h2>
      }
    >
      <Typography.Paragraph type="secondary">
        {t['personalSecurity.sessionHelp']}
      </Typography.Paragraph>
      {error && (
        <Alert
          type="error"
          content={error}
          action={
            <Button onClick={() => setAttempt((value) => value + 1)}>
              {t['userSetting.retry']}
            </Button>
          }
        />
      )}
      {page?.availability === 'AVAILABLE' ? (
        <List
          bordered={false}
          dataSource={page.items}
          noDataElement={t['personalSecurity.noSessions']}
          render={(session) => (
            <List.Item
              key={session.sessionRef}
              actions={[
                session.current ? (
                  <Tag key="current" color="arcoblue">
                    {t['personalSecurity.currentSession']}
                  </Tag>
                ) : (
                  <Popconfirm
                    key="revoke"
                    title={t['personalSecurity.confirmRevoke']}
                    onOk={() => revoke(session.sessionRef)}
                  >
                    <Button
                      disabled={!!pending}
                      loading={pending === session.sessionRef}
                      type="text"
                    >
                      {t['personalSecurity.revoke']}
                    </Button>
                  </Popconfirm>
                ),
              ]}
            >
              <List.Item.Meta
                title={session.clientId}
                description={
                  t['personalSecurity.lastSeen'] +
                  ' ' +
                  new Date(session.lastSeenAt).toLocaleString()
                }
              />
            </List.Item>
          )}
        />
      ) : (
        !error &&
        (page ? (
          <Alert content={t['personalSecurity.sessionsUnavailable']} />
        ) : (
          <Skeleton animation />
        ))
      )}
      <div role="status" className={notice ? styles.feedback : undefined}>
        {notice && <Typography.Text type="success">{notice}</Typography.Text>}
      </div>
    </Card>
  );
}

export default function Security({ username }: { username: string }) {
  return (
    <div className={styles.securityStack}>
      <LoginPassword username={username} />
      <PersonalSecurityContacts username={username} />
      <LoginSessions />
    </div>
  );
}
