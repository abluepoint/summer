import React, { useEffect, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Form,
  Input,
  Skeleton,
  Space,
  Tag,
  Typography,
} from '@arco-design/web-react';
import useLocale from '@/utils/useLocale';
import {
  readSecurityContacts,
  saveSecurityContact,
  SecurityContacts,
} from './api';
import locale from './locale';
import SecurityEmailVerification from './SecurityEmailVerification';
import styles from './style/profile.module.less';

type PhoneForm = { value?: string; currentPassword: string };

function SecurityPhoneCard({
  value,
  username,
  onSaved,
}: {
  value: string | null;
  username: string;
  onSaved: (value: string | null) => void;
}) {
  const t = useLocale(locale);
  const [editing, setEditing] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [form] = Form.useForm<PhoneForm>();
  const title = t['personalSecurity.securityPhone'];
  const headingId = 'personal-securityPhone-title';

  async function submit({ value, currentPassword }: PhoneForm) {
    if (saving) return;
    setSaving(true);
    setError('');
    try {
      const saved = await saveSecurityContact(
        'securityPhone',
        value?.trim() || null,
        currentPassword
      );
      onSaved(saved.securityPhone);
      form.resetFields();
      setEditing(false);
      setNotice(t['userSetting.saveSuccess']);
    } catch (failure) {
      setError(failure.message || t['userSetting.saveFailed']);
    } finally {
      setSaving(false);
    }
  }

  return (
    <Card
      title={
        <h2 id={headingId} className={styles.cardTitle}>
          {title}
        </h2>
      }
      extra={
        !editing && (
          <Button
            type="outline"
            onClick={() => {
              setNotice('');
              form.setFieldsValue({ value: value ?? '', currentPassword: '' });
              setEditing(true);
            }}
          >
            {t[value ? 'userSetting.btn.edit' : 'personalSecurity.contactSet']}
          </Button>
        )
      }
    >
      {editing ? (
        <Form<PhoneForm>
          form={form}
          id="personal-securityPhone"
          layout="vertical"
          className={styles.form}
          aria-labelledby={headingId}
          initialValues={{ value: value ?? '' }}
          disabled={saving}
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
            field="value"
            label={title}
            extra={t['personalSecurity.contactOptional']}
          >
            <Input
              type="tel"
              name="securityPhone"
              autoComplete="tel"
              maxLength={16}
              pattern="\+?[0-9]{7,15}"
              title={t['personalSecurity.phoneFormat']}
            />
          </Form.Item>
          <Form.Item
            field="currentPassword"
            label={t['personalSecurity.currentPassword']}
            rules={[{ required: true }]}
          >
            <Input.Password
              name="currentPassword"
              autoComplete="current-password"
              maxLength={200}
            />
          </Form.Item>
          <Space>
            <Button type="primary" htmlType="submit" loading={saving}>
              {t['userSetting.save']}
            </Button>
            <Button
              htmlType="button"
              disabled={saving}
              onClick={() => {
                form.resetFields();
                setEditing(false);
                setError('');
              }}
            >
              {t['userSetting.btn.cancel']}
            </Button>
          </Space>
        </Form>
      ) : (
        <Space wrap>
          <Typography.Text>
            {value
              ? `•••• ${value.slice(-4)}`
              : t['personalSecurity.contactUnset']}
          </Typography.Text>
          {value && <Tag>{t['personalSecurity.contactUnverified']}</Tag>}
        </Space>
      )}
      {error && (
        <div role="alert" className={styles.feedback}>
          <Alert type="error" content={error} />
        </div>
      )}
      <div role="status" className={notice ? styles.feedback : undefined}>
        {notice && <Typography.Text type="success">{notice}</Typography.Text>}
      </div>
    </Card>
  );
}

export default function PersonalSecurityContacts({
  username,
  onEmailChanged,
}: {
  username: string;
  onEmailChanged?: () => void;
}) {
  const t = useLocale(locale);
  const [contacts, setContacts] = useState<SecurityContacts>();
  const [error, setError] = useState('');
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    let current = true;
    setError('');
    readSecurityContacts()
      .then((result) => {
        if (current) setContacts(result);
      })
      .catch((failure) => {
        if (current)
          setError(
            failure.message || t['personalSecurity.contactsUnavailable']
          );
      });
    return () => {
      current = false;
    };
  }, [attempt, t]);

  if (error) {
    return (
      <Card>
        <Alert
          type="error"
          content={error}
          action={
            <Button onClick={() => setAttempt((value) => value + 1)}>
              {t['userSetting.retry']}
            </Button>
          }
        />
      </Card>
    );
  }
  if (!contacts)
    return (
      <Card>
        <Skeleton animation />
      </Card>
    );

  return (
    <>
      <SecurityPhoneCard
        value={contacts.securityPhone}
        username={username}
        onSaved={(securityPhone) =>
          setContacts((current) => ({ ...current, securityPhone }))
        }
      />
      <SecurityEmailVerification
        email={contacts.securityEmail}
        verified={contacts.securityEmailVerified}
        username={username}
        onSaved={({ securityEmail, securityEmailVerified }) => {
          setContacts((current) => ({
            ...current,
            securityEmail,
            securityEmailVerified,
          }));
          onEmailChanged?.();
        }}
      />
    </>
  );
}
