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
import styles from './style/profile.module.less';

type ContactField = keyof SecurityContacts;
type ContactForm = { value?: string; currentPassword: string };
const fields: ContactField[] = ['securityPhone', 'securityEmail'];

function ContactCard({
  field,
  value,
  username,
  onSaved,
}: {
  field: ContactField;
  value: SecurityContacts[ContactField];
  username: string;
  onSaved: (field: ContactField, value: SecurityContacts[ContactField]) => void;
}) {
  const t = useLocale(locale);
  const [editing, setEditing] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const phone = field === 'securityPhone';
  const title = t[`personalSecurity.${field}`];
  const headingId = `personal-${field}-title`;
  const maskedValue =
    value &&
    (phone
      ? `•••• ${value.slice(-4)}`
      : `${value[0]}••••${value.slice(value.lastIndexOf('@'))}`);

  async function submit({ value, currentPassword }: ContactForm) {
    if (saving) return;
    setSaving(true);
    setError('');
    try {
      const saved = await saveSecurityContact(
        field,
        value?.trim() || null,
        currentPassword
      );
      onSaved(field, saved[field]);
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
              setEditing(true);
            }}
          >
            {
              t[
                maskedValue
                  ? 'userSetting.btn.edit'
                  : 'personalSecurity.contactSet'
              ]
            }
          </Button>
        )
      }
    >
      {editing ? (
        <Form<ContactForm>
          id={`personal-${field}`}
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
              type={phone ? 'tel' : 'email'}
              name={field}
              autoComplete={phone ? 'tel' : 'email'}
              maxLength={phone ? 16 : 200}
              pattern={phone ? '\\+?[0-9]{7,15}' : undefined}
              title={phone ? t['personalSecurity.phoneFormat'] : undefined}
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
            {maskedValue || t['personalSecurity.contactUnset']}
          </Typography.Text>
          {maskedValue && <Tag>{t['personalSecurity.contactUnverified']}</Tag>}
        </Space>
      )}
      {error && (
        <Alert type="error" content={error} className={styles.feedback} />
      )}
      <div role="status" className={notice ? styles.feedback : undefined}>
        {notice && <Typography.Text type="success">{notice}</Typography.Text>}
      </div>
    </Card>
  );
}

export default function PersonalSecurityContacts({
  username,
}: {
  username: string;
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
      {fields.map((field) => (
        <ContactCard
          key={field}
          field={field}
          value={contacts[field]}
          username={username}
          onSaved={(field, value) =>
            setContacts((current) => ({ ...current, [field]: value }))
          }
        />
      ))}
    </>
  );
}
