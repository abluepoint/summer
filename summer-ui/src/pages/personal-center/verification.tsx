import React, { useEffect, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Skeleton,
  Space,
  Tag,
  Typography,
} from '@arco-design/web-react';
import { IconSafe, IconUser } from '@arco-design/web-react/icon';
import useLocale from '@/utils/useLocale';
import {
  IdentityVerification,
  readIdentityVerification,
  submitIdentityVerification,
} from './api';
import locale from './locale';
import styles from './style/profile.module.less';

type Side = 'portrait' | 'emblem';
const maxBytes = 8 * 1024 * 1024;
const imageTypes = ['image/jpeg', 'image/png'];

function DocumentField({
  side,
  file,
  disabled,
  onChange,
}: {
  side: Side;
  file?: File;
  disabled: boolean;
  onChange: (file?: File) => void;
}) {
  const t = useLocale(locale);
  const [preview, setPreview] = useState('');
  const [error, setError] = useState('');
  const id = `verification-${side}`;
  const title = t[`identityVerification.${side}`];
  const Icon = side === 'portrait' ? IconUser : IconSafe;

  useEffect(() => {
    if (!file) {
      setPreview('');
      return;
    }
    const url = URL.createObjectURL(file);
    setPreview(url);
    return () => URL.revokeObjectURL(url);
  }, [file]);

  return (
    <div className={styles.verificationDocument}>
      <div className={styles.verificationPreview}>
        {file && preview ? (
          <img
            src={preview}
            alt={t['identityVerification.preview'] + ' ' + title}
          />
        ) : (
          <Icon aria-hidden="true" />
        )}
      </div>
      <label htmlFor={id} className={styles.verificationLabel}>
        {title}
      </label>
      <Typography.Text id={`${id}-hint`} type="secondary">
        {t[`identityVerification.${side}.hint`]}
      </Typography.Text>
      <input
        id={id}
        type="file"
        accept={imageTypes.join(',')}
        required
        disabled={disabled}
        aria-invalid={!!error}
        aria-describedby={`${id}-hint${error ? ` ${id}-error` : ''}`}
        onChange={(event) => {
          const selected = event.currentTarget.files?.[0];
          const invalid =
            selected &&
            (!selected.size ||
              selected.size > maxBytes ||
              (selected.type && !imageTypes.includes(selected.type)));
          if (invalid) event.currentTarget.value = '';
          setError(invalid ? t['identityVerification.invalid'] : '');
          onChange(invalid ? undefined : selected);
        }}
      />
      {error && (
        <Typography.Text id={`${id}-error`} role="alert" type="error">
          {error}
        </Typography.Text>
      )}
    </div>
  );
}

export default function Verification() {
  const t = useLocale(locale);
  const [state, setState] = useState<IdentityVerification>();
  const [loadError, setLoadError] = useState(false);
  const [attempt, setAttempt] = useState(0);
  const [portrait, setPortrait] = useState<File>();
  const [emblem, setEmblem] = useState<File>();
  const [saving, setSaving] = useState(false);
  const [submitError, setSubmitError] = useState('');

  useEffect(() => {
    let current = true;
    setLoadError(false);
    readIdentityVerification()
      .then((result) => {
        if (current) setState(result);
      })
      .catch(() => {
        if (current) setLoadError(true);
      });
    return () => {
      current = false;
    };
  }, [attempt]);

  async function submit(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!state?.submissionAvailable || !portrait || !emblem || saving) return;
    setSaving(true);
    setSubmitError('');
    try {
      const body = new FormData();
      body.append('portrait', portrait);
      body.append('emblem', emblem);
      setState(await submitIdentityVerification(body));
      setPortrait(undefined);
      setEmblem(undefined);
    } catch (failure) {
      setSubmitError(failure.message || t['identityVerification.submitFailed']);
    } finally {
      setSaving(false);
    }
  }

  return (
    <Card
      bordered={false}
      title={
        <h2 id="identity-verification-title" className={styles.cardTitle}>
          {t['identityVerification.title']}
        </h2>
      }
    >
      {loadError ? (
        <Alert
          type="error"
          content={t['identityVerification.loadFailed']}
          action={
            <Button onClick={() => setAttempt(attempt + 1)}>
              {t['userSetting.retry']}
            </Button>
          }
        />
      ) : !state ? (
        <Skeleton animation />
      ) : state.status === 'APPROVED' ? (
        <div role="status">
          <Space direction="vertical">
            <Tag color="green">{t['identityVerification.approved']}</Tag>
            <Typography.Text>
              {t['identityVerification.legalName']} {state.legalName}
            </Typography.Text>
            <Typography.Text>
              {t['identityVerification.maskedNumber']}{' '}
              {state.maskedIdentityNumber}
            </Typography.Text>
          </Space>
        </div>
      ) : state.status === 'PENDING' ? (
        <div role="status">
          <Space direction="vertical">
            <Tag color="orangered">{t['identityVerification.pending']}</Tag>
            <Typography.Text>
              {t['identityVerification.received']}
            </Typography.Text>
            {state.submittedAt && (
              <time dateTime={state.submittedAt}>
                {new Date(state.submittedAt).toLocaleString()}
              </time>
            )}
          </Space>
        </div>
      ) : (
        <form
          aria-labelledby="identity-verification-title"
          aria-describedby="identity-verification-instructions"
          onSubmit={submit}
          className={styles.verificationForm}
        >
          {state.status === 'REJECTED' && (
            <Alert
              type="warning"
              title={t['identityVerification.rejected']}
              content={state.rejectionReason}
            />
          )}
          {!state.submissionAvailable && (
            <Alert
              content={t['identityVerification.unavailable']}
              action={
                <Button
                  htmlType="button"
                  onClick={() => setAttempt(attempt + 1)}
                >
                  {t['userSetting.retry']}
                </Button>
              }
            />
          )}
          <Typography.Paragraph
            type="secondary"
            id="identity-verification-instructions"
          >
            {t['identityVerification.instructions']}
          </Typography.Paragraph>
          <div className={styles.verificationDocuments}>
            <DocumentField
              side="portrait"
              file={portrait}
              disabled={saving || !state.submissionAvailable}
              onChange={(file) => {
                setPortrait(file);
                setSubmitError('');
              }}
            />
            <DocumentField
              side="emblem"
              file={emblem}
              disabled={saving || !state.submissionAvailable}
              onChange={(file) => {
                setEmblem(file);
                setSubmitError('');
              }}
            />
          </div>
          {submitError && (
            <div role="alert">
              <Alert type="error" content={submitError} />
            </div>
          )}
          <Button
            type="primary"
            htmlType="submit"
            loading={saving}
            disabled={!state.submissionAvailable}
          >
            {t['identityVerification.submit']}
          </Button>
        </form>
      )}
    </Card>
  );
}
