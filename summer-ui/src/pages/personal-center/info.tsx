import { useBusinessDictionary } from '@/pages/dictionary/business';
import React, { useRef, useState } from 'react';
import { useObjectUrl } from '@/hooks/useObjectUrl';
import { useDispatch, useSelector } from 'react-redux';
import {
  Alert,
  Avatar,
  Button,
  Descriptions,
  Form,
  Input,
  Select,
  Space,
  Typography,
} from '@arco-design/web-react';
import { IconCamera, IconUser } from '@arco-design/web-react/icon';
import dayjs from 'dayjs';
import AreaCascader from '@/components/AreaCascader';
import { GlobalState } from '@/store';
import useLocale from '@/utils/useLocale';
import {
  PersonalDetails,
  PersonalProfile,
  deleteAvatar,
  saveProfile,
  uploadAvatar,
} from './api';
import AvatarCropDialog from './AvatarCropDialog';
import locale from './locale';
import styles from './style/profile.module.less';

const fields = [
  { key: 'nickname', label: 'nickName', autoComplete: 'nickname' },
  { key: 'gender', label: 'gender', autoComplete: undefined },
  { key: 'birthday', label: 'birthday', autoComplete: 'bday' },
  { key: 'region', label: 'area', autoComplete: undefined },
  { key: 'location', label: 'location', autoComplete: undefined },
  { key: 'address', label: 'address', autoComplete: 'street-address' },
  { key: 'bio', label: 'profile', autoComplete: undefined },
] as const;

function useGenders() {
  const t = useLocale(locale);
  return useBusinessDictionary('profile-gender', {
    MALE: t['userSetting.gender.MALE'],
    FEMALE: t['userSetting.gender.FEMALE'],
    OTHER: t['userSetting.gender.OTHER'],
  });
}
const china = '中国';
const avatarTypes = ['image/png', 'image/jpeg'];
type AvatarDraft = File | 'delete';

function toBasicInfoValues(details: PersonalDetails | null): PersonalDetails {
  return {
    nickname: details?.nickname ?? null,
    gender: details?.gender ?? null,
    birthday: details?.birthday ?? null,
    region: details?.region || china,
    location: details?.location ?? null,
    address: details?.address ?? null,
    bio: details?.bio ?? null,
  };
}

function LocationField({
  value,
  onChange,
  id,
  disabled,
}: {
  value?: string | null;
  onChange?: (value: string | null) => void;
  id?: string;
  disabled: boolean;
}) {
  const t = useLocale(locale);
  return (
    <AreaCascader
      endpoint="/api/v1/profile/areas"
      id={id}
      label={t['userSetting.info.location']}
      required={false}
      disabled={disabled}
      clearable
      messages={{
        placeholder: t['userSetting.area.placeholder'],
        loading: t['userSetting.area.loading'],
        empty: t['userSetting.area.empty'],
        failed: t['userSetting.area.failed'],
      }}
      value={value ? value.split(' / ') : []}
      onChange={(names) => onChange?.(names.join(' / ') || null)}
    />
  );
}

export function ProfileDetails({
  details,
}: {
  details: PersonalDetails | null;
}) {
  const t = useLocale(locale);
  const genders = useGenders();
  return (
    <Descriptions
      colon=":"
      column={{ xs: 1, sm: 2, md: 2, lg: 2, xl: 3, xxl: 3, xxxl: 3 }}
      tableLayout="fixed"
      labelStyle={{
        width: '8em',
        textAlign: 'end',
        paddingInlineEnd: 10,
        verticalAlign: 'top',
        whiteSpace: 'normal',
      }}
      valueStyle={{
        overflowWrap: 'anywhere',
        verticalAlign: 'top',
        whiteSpace: 'pre-wrap',
      }}
      data={fields.map(({ key, label }) => ({
        key,
        label: t[`userSetting.info.${label}`],
        value:
          key === 'gender' && details?.gender
            ? genders.labels[details.gender]
            : key === 'region' && details?.region === china
            ? t['userSetting.country.china']
            : details?.[key] || '—',
        span: key === 'bio' ? 3 : 1,
      }))}
    />
  );
}

export default function InfoForm({
  details,
  onSaved,
}: {
  details: PersonalDetails | null;
  onSaved: (profile: PersonalProfile) => void;
}) {
  const t = useLocale(locale);
  const [form] = Form.useForm<PersonalDetails>();
  const dispatch = useDispatch();
  const avatar = useSelector((state: GlobalState) => state.userInfo?.avatar);
  const picker = useRef<HTMLInputElement>(null);
  const cropTrigger = useRef<HTMLButtonElement>(null);
  const country = Form.useWatch('region', form);
  const initialValues = toBasicInfoValues(details);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [avatarDraft, setAvatarDraft] = useState<AvatarDraft>();
  const [cropFile, setCropFile] = useState<File>();
  const [avatarError, setAvatarError] = useState('');

  const preview = useObjectUrl(
    avatarDraft === 'delete' ? undefined : avatarDraft
  );

  const genders = useGenders();

  function clearFeedback() {
    setError('');
    setNotice('');
  }

  function chooseAvatar(event: React.ChangeEvent<HTMLInputElement>) {
    const file = event.currentTarget.files?.[0];
    event.currentTarget.value = '';
    if (!file || saving) return;
    clearFeedback();
    if (!file.size || file.size > 2 * 1024 * 1024) {
      setAvatarError(t['userSetting.avatar.size']);
      return;
    }
    if (file.type && !avatarTypes.includes(file.type)) {
      setAvatarError(t['userSetting.avatar.format']);
      return;
    }
    setAvatarError('');
    setCropFile(file);
  }

  function closeCrop() {
    setCropFile(undefined);
    window.requestAnimationFrame(() =>
      cropTrigger.current?.focus({ preventScroll: true })
    );
  }

  async function submit(values: PersonalDetails) {
    if (saving || cropFile) return;
    const text = (value: string | null) => value?.trim() || null;
    const gender = values.gender ?? null;
    const birthday = text(values.birthday);
    const detailsChanged = fields.some(
      ({ key }) => text(values[key]) !== text(initialValues[key])
    );
    let failureMessage = t['userSetting.saveFailed'];
    let detailsSaved = false;
    setSaving(true);
    clearFeedback();
    try {
      if (!avatarDraft || detailsChanged) {
        const saved = await saveProfile({
          nickname: text(values.nickname),
          ...(gender !== initialValues.gender && { gender }),
          ...(birthday !== initialValues.birthday && { birthday }),
          region: text(values.region),
          location: text(values.location),
          address: text(values.address),
          bio: text(values.bio),
        });
        detailsSaved = true;
        onSaved(saved);
        form.setFieldsValue(toBasicInfoValues(saved.details));
      }
      if (avatarDraft) {
        if (avatarDraft === 'delete') {
          failureMessage = t['userSetting.avatar.deleteFailed'];
          await deleteAvatar();
        } else {
          failureMessage = t['userSetting.avatar.failed'];
          const body = new FormData();
          body.append('file', avatarDraft);
          await uploadAvatar(body);
        }
        dispatch({ type: 'refresh-avatar' });
        setAvatarDraft(undefined);
        setAvatarError('');
      }
      setNotice(t['userSetting.saveSuccess']);
    } catch (failure) {
      const message = failure.message || failureMessage;
      setError(
        detailsSaved ? `${t['userSetting.detailsSaved']} ${message}` : message
      );
    } finally {
      setSaving(false);
    }
  }

  const removingAvatar = avatarDraft === 'delete';
  const avatarSource = removingAvatar ? undefined : preview || avatar;
  return (
    <Form<PersonalDetails>
      id="personal-details"
      aria-labelledby="personal-details-title"
      layout="vertical"
      form={form}
      initialValues={initialValues}
      className={styles.form}
      disabled={saving}
      onChange={clearFeedback}
      onSubmit={submit}
    >
      <Form.Item
        label={t['userSetting.avatar.label']}
        extra={
          removingAvatar ? t['userSetting.avatar.deletePending'] : undefined
        }
        help={avatarError || undefined}
        validateStatus={avatarError ? 'error' : undefined}
      >
        <Space size={12} wrap>
          <Avatar size={56}>
            {avatarSource ? <img src={avatarSource} alt="" /> : <IconUser />}
          </Avatar>
          <input
            type="file"
            accept={avatarTypes.join(',')}
            ref={picker}
            disabled={saving}
            onChange={chooseAvatar}
            hidden
          />
          <Button
            ref={cropTrigger}
            htmlType="button"
            disabled={saving}
            icon={<IconCamera aria-hidden="true" />}
            onClick={() => picker.current?.click()}
          >
            {t['userSetting.avatar.change']}
          </Button>
          {(avatarSource || removingAvatar) && (
            <Button
              htmlType="button"
              type="text"
              status={removingAvatar ? undefined : 'danger'}
              disabled={saving}
              onClick={() => {
                setAvatarDraft(
                  !removingAvatar && avatar ? 'delete' : undefined
                );
                setAvatarError('');
                clearFeedback();
              }}
            >
              {
                t[
                  removingAvatar
                    ? 'userSetting.avatar.undoDelete'
                    : 'userSetting.avatar.delete'
                ]
              }
            </Button>
          )}
        </Space>
      </Form.Item>
      {cropFile && (
        <AvatarCropDialog
          file={cropFile}
          onCancel={closeCrop}
          onConfirm={(file) => {
            setAvatarDraft(file);
            closeCrop();
          }}
        />
      )}
      <div className={styles.basicFields}>
        {fields.map(({ key, label, autoComplete }) => {
          const fieldLabel = t[`userSetting.info.${label}`];
          if (key === 'region') {
            return (
              <Form.Item field={key} key={key} label={fieldLabel}>
                <Select
                  aria-label={fieldLabel}
                  options={[
                    { value: china, label: t['userSetting.country.china'] },
                  ]}
                  onChange={(value) => {
                    if (country && country !== value)
                      form.setFieldValue('location', null);
                  }}
                />
              </Form.Item>
            );
          }
          if (key === 'location') {
            return (
              <Form.Item field={key} key={key} label={fieldLabel}>
                <LocationField
                  disabled={
                    saving || (country ?? initialValues.region) !== china
                  }
                />
              </Form.Item>
            );
          }
          if (key === 'gender') {
            return (
              <Form.Item field={key} key={key} label={fieldLabel}>
                <Select
                  aria-label={fieldLabel}
                  allowClear
                  options={genders.options}
                />
              </Form.Item>
            );
          }
          if (key === 'birthday') {
            return (
              <Form.Item field={key} key={key} label={fieldLabel}>
                <Input
                  type="date"
                  name={key}
                  autoComplete={autoComplete}
                  min="1000-01-01"
                  max={dayjs().format('YYYY-MM-DD')}
                />
              </Form.Item>
            );
          }
          return (
            <Form.Item
              field={key}
              key={key}
              label={fieldLabel}
              className={styles.fullWidth}
            >
              {key === 'bio' ? (
                <Input.TextArea name={key} maxLength={200} rows={3} />
              ) : (
                <Input name={key} maxLength={200} autoComplete={autoComplete} />
              )}
            </Form.Item>
          );
        })}
      </div>
      <Space>
        <Button type="primary" htmlType="submit" loading={saving}>
          {t['userSetting.save']}
        </Button>
        <Button
          htmlType="button"
          disabled={saving}
          onClick={() => {
            form.setFieldsValue(initialValues);
            setAvatarDraft(undefined);
            setAvatarError('');
            clearFeedback();
          }}
        >
          {t['userSetting.reset']}
        </Button>
      </Space>
      {error && (
        <Alert type="error" content={error} className={styles.feedback} />
      )}
      <div role="status" className={notice ? styles.feedback : undefined}>
        {notice && <Typography.Text type="success">{notice}</Typography.Text>}
      </div>
    </Form>
  );
}
