import { useBusinessDictionary } from '@/pages/dictionary/business';
import React, { useEffect, useRef, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Descriptions,
  Image,
  Input,
  Popconfirm,
  Space,
  Spin,
  Tabs,
  Tag,
} from '@arco-design/web-react';
import AreaCascader from '@/components/AreaCascader';
import { getAccessTokenFromMemory } from '@/auth/oidc';
import { call } from '@/pages/permissions/api';
import { compressManagedAvatar } from '@/utils/uploadImage';
import type {
  PersonalDetails,
  PersonalProfile,
  SecurityContacts,
} from '../personal-center/api';
import type { SessionPage } from '../sessions/api';
import styles from './management.module.less';

type IdentityStatus = 'NOT_SUBMITTED' | 'PENDING' | 'APPROVED' | 'REJECTED';
type IdentityFacts = {
  legalName: string;
  identityBirthDate: string;
  identityNumber: string;
  identityAddress: string;
};
type IdentityReview = Partial<IdentityFacts> & {
  status: IdentityStatus;
  revision: number;
  submittedAt?: string;
  reviewedAt?: string;
  reviewer?: string;
  rejectionReason?: string;
};
type QueueItem = { username: string; status: IdentityStatus };

export const managementActions = [
  'profile',
  'saveProfile',
  'contacts',
  'saveContacts',
  'resetPassword',
  'sessions',
  'revokeSession',
  'identityQueue',
  'approveIdentity',
  'rejectIdentity',
].map((name) => 'identity.platform.' + name);

const usersUrl = '/api/v1/platform/users';
export const listIdentityQueue = () =>
  call<QueueItem[]>(usersUrl, '/identity-verification');

const identityStatuses = {
  NOT_SUBMITTED: { label: '未提交', color: 'gray' },
  PENDING: { label: '待审核', color: 'orangered' },
  APPROVED: { label: '已认证', color: 'green' },
  REJECTED: { label: '已退回', color: 'red' },
};

export function useIdentityStatuses() {
  return useBusinessDictionary('identity-status',
    Object.fromEntries(Object.entries(identityStatuses).map(([key, item]) => [key, item.label])));
}

export function IdentityTag({ status }: { status: IdentityStatus }) {
  const { color } = identityStatuses[status];
  const label = useIdentityStatuses().labels[status];
  return <Tag color={color}>{label}</Tag>;
}

function useRead<T>(url: string) {
  const [data, setData] = useState<T>();
  const [error, setError] = useState(false);
  const [attempt, setAttempt] = useState(0);
  useEffect(() => {
    let active = true;
    if (url) {
      setData(undefined);
      setError(false);
      call<T>(url, '')
        .then((result) => {
          if (active) setData(result);
        })
        .catch(() => {
          if (active) setError(true);
        });
    }
    return () => {
      active = false;
    };
  }, [url, attempt]);
  return {
    data,
    error,
    setData,
    refresh: () => setAttempt((value) => value + 1),
  };
}

function useImage(url: string) {
  const [image, setImage] = useState<{ path: string; source: string }>();
  const [failed, setFailed] = useState('');
  const [attempt, setAttempt] = useState(0);
  useEffect(() => {
    if (!url) return;
    const controller = new AbortController();
    let source = '';
    setImage(undefined);
    setFailed('');
    async function load() {
      try {
        const token = await getAccessTokenFromMemory();
        const response = await fetch(url, {
          headers: token ? { Authorization: 'Bearer ' + token } : {},
          cache: 'no-store',
          signal: controller.signal,
        });
        if (!response.ok) throw new Error('图片加载失败');
        if (response.status !== 204) {
          const blob = await response.blob();
          if (controller.signal.aborted) return;
          source = URL.createObjectURL(blob);
        }
        if (!controller.signal.aborted) setImage({ path: url, source });
      } catch {
        if (!controller.signal.aborted) setFailed(url);
      }
    }
    load();
    return () => {
      controller.abort();
      if (source) URL.revokeObjectURL(source);
    };
  }, [url, attempt]);
  return {
    source: image?.path === url ? image.source : '',
    loading: Boolean(url && image?.path !== url && failed !== url),
    failed: Boolean(url && failed === url),
    refresh: () => setAttempt((value) => value + 1),
  };
}

function useSave() {
  const [saving, setSaving] = useState(false);
  const [feedback, setFeedback] = useState({ error: '', success: '' });
  const writing = useRef(false);
  const errorRef = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (feedback.error) errorRef.current?.focus();
  }, [feedback.error]);

  async function save(action: () => Promise<void>, success: string) {
    if (writing.current) return;
    writing.current = true;
    setSaving(true);
    setFeedback({ error: '', success: '' });
    try {
      await action();
      setFeedback({ error: '', success });
    } catch (failure) {
      setFeedback({
        error:
          failure.status === 403
            ? '当前账号没有执行此操作的权限'
            : failure.message || '操作失败，请稍后重试',
        success: '',
      });
    } finally {
      writing.current = false;
      setSaving(false);
    }
  }
  return {
    saving,
    save,
    feedback: (
      <div role="status" tabIndex={-1} ref={errorRef}>
        {feedback.error && <Alert type="error" content={feedback.error} />}
        {feedback.success && (
          <Alert type="success" content={feedback.success} />
        )}
      </div>
    ),
  };
}

function LoadFailed({ retry }: { retry: () => void }) {
  return (
    <Alert
      type="error"
      content="读取失败，请刷新后重试"
      action={<Button onClick={retry}>重试</Button>}
    />
  );
}

const profileFields = [
  ['nickname', '昵称'],
  ['region', '国家/地区'],
  ['location', '所在区域'],
  ['address', '具体地址'],
  ['bio', '个人简介'],
] as const;

function Profile({ url, writable }: { url: string; writable: boolean }) {
  const profile = useRead<PersonalProfile>(url + '/profile');
  const avatar = useImage(url + '/avatar');
  const [avatarFile, setAvatarFile] = useState<File>();
  const [location, setLocation] = useState<string>();
  const profileSave = useSave();
  const avatarSave = useSave();
  if (profile.error) return <LoadFailed retry={profile.refresh} />;
  if (!profile.data) return <Spin />;
  const details = profile.data.details;
  return (
    <Space direction="vertical" className={styles.section}>
      <Card title="头像" size="small">
        <Space wrap>
          {avatar.loading && <Spin />}
          {avatar.source && (
            <Image src={avatar.source} width={88} alt="用户头像" />
          )}
          {avatar.failed && <LoadFailed retry={avatar.refresh} />}
          {!avatar.loading && !avatar.source && !avatar.failed && '暂无头像'}
          {writable && (
            <form
              method="post"
              aria-label="更换头像"
              className={styles.avatarForm}
              onSubmit={(event) => {
                event.preventDefault();
                if (!avatarFile) return;
                const form = event.currentTarget;
                avatarSave.save(async () => {
                  const body = new FormData();
                  body.append('file', await compressManagedAvatar(avatarFile));
                  await call(url, '/avatar', 'POST', body);
                  form.reset();
                  setAvatarFile(undefined);
                  avatar.refresh();
                }, '头像已更新');
              }}
            >
              <label htmlFor="managed-avatar">
                选择头像（JPG 或 PNG，最大 2 MB）
              </label>
              <input
                id="managed-avatar"
                name="file"
                type="file"
                accept="image/jpeg,image/png"
                required
                disabled={avatarSave.saving}
                onChange={(event) => setAvatarFile(event.target.files?.[0])}
              />
              <Button htmlType="submit" loading={avatarSave.saving}>
                保存头像
              </Button>
              {avatar.source && (
                <Popconfirm
                  title="删除此用户的头像？"
                  onOk={() =>
                    avatarSave.save(async () => {
                      await call(url, '/avatar', 'DELETE');
                      avatar.refresh();
                    }, '头像已删除')
                  }
                >
                  <Button
                    htmlType="button"
                    disabled={avatarSave.saving}
                    status="danger"
                  >
                    删除头像
                  </Button>
                </Popconfirm>
              )}
            </form>
          )}
        </Space>
        {avatarSave.feedback}
      </Card>
      <Card title="基本信息" size="small">
        <Descriptions
          column={1}
          data={[
            { label: '用户名', value: profile.data.username },
            {
              label: '创建时间',
              value: new Date(profile.data.createdAt).toLocaleString(),
            },
            ...(!writable
              ? profileFields.map(([field, label]) => ({
                  label,
                  value: details?.[field] || '—',
                }))
              : []),
          ]}
        />
        {writable && (
          <form
            method="post"
            aria-label="维护用户基本信息"
            className={styles.form}
            onSubmit={(event) => {
              event.preventDefault();
              const values = new FormData(event.currentTarget);
              const next = {} as PersonalDetails;
              profileFields.forEach(([field]) => {
                next[field] = String(values.get(field) || '').trim() || null;
              });
              next.location = (location ?? details?.location) || null;
              profileSave.save(async () => {
                profile.setData(
                  await call<PersonalProfile>(url, '/profile', 'PUT', next)
                );
                setLocation(undefined);
              }, '基本信息已保存');
            }}
          >
            {profileFields.map(([field, label]) => (
              <div className={styles.field} key={field}>
                <label htmlFor={'managed-' + field}>{label}</label>
                {field === 'location' ? (
                  <AreaCascader
                    id="managed-location"
                    label={label}
                    endpoint="/api/v1/profile/areas"
                    value={(location ?? details?.location ?? '')
                      .split(' / ')
                      .filter(Boolean)}
                    onChange={(areas) => setLocation(areas.join(' / '))}
                    disabled={profileSave.saving}
                    required={false}
                    clearable
                  />
                ) : field === 'bio' ? (
                  <Input.TextArea
                    id={'managed-' + field}
                    name={field}
                    defaultValue={details?.[field] || ''}
                    maxLength={200}
                    rows={3}
                    disabled={profileSave.saving}
                  />
                ) : (
                  <Input
                    id={'managed-' + field}
                    name={field}
                    defaultValue={details?.[field] || ''}
                    maxLength={200}
                    disabled={profileSave.saving}
                  />
                )}
              </div>
            ))}
            <Button
              type="primary"
              htmlType="submit"
              loading={profileSave.saving}
            >
              保存基本信息
            </Button>
            {profileSave.feedback}
          </form>
        )}
      </Card>
    </Space>
  );
}

function Contacts({ url, writable }: { url: string; writable: boolean }) {
  const contacts = useRead<SecurityContacts>(url + '/contacts');
  const save = useSave();
  if (contacts.error) return <LoadFailed retry={contacts.refresh} />;
  if (!contacts.data) return <Spin />;
  return (
    <Card title="安全联系方式" size="small">
      {writable ? (
        <form
          method="post"
          aria-label="维护安全联系方式"
          className={styles.form}
          onSubmit={(event) => {
            event.preventDefault();
            const values = new FormData(event.currentTarget);
            save.save(async () => {
              contacts.setData(
                await call<SecurityContacts>(url, '/contacts', 'PUT', {
                  securityPhone:
                    String(values.get('securityPhone') || '').trim() || null,
                  securityEmail:
                    String(values.get('securityEmail') || '').trim() || null,
                })
              );
            }, '安全联系方式已保存');
          }}
        >
          <div className={styles.field}>
            <label htmlFor="managed-security-phone">安全手机</label>
            <Input
              id="managed-security-phone"
              name="securityPhone"
              type="tel"
              maxLength={16}
              defaultValue={contacts.data?.securityPhone || ''}
              disabled={save.saving}
            />
          </div>
          <div className={styles.field}>
            <label htmlFor="managed-security-email">安全邮箱</label>
            <Input
              id="managed-security-email"
              name="securityEmail"
              type="email"
              maxLength={200}
              defaultValue={contacts.data?.securityEmail || ''}
              disabled={save.saving}
            />
          </div>
          <Button type="primary" htmlType="submit" loading={save.saving}>
            保存安全联系方式
          </Button>
          {save.feedback}
        </form>
      ) : (
        <Descriptions
          column={1}
          data={[
            { label: '安全手机', value: contacts.data?.securityPhone || '—' },
            { label: '安全邮箱', value: contacts.data?.securityEmail || '—' },
          ]}
        />
      )}
    </Card>
  );
}

function PasswordReset({ url }: { url: string }) {
  const save = useSave();
  return (
    <Card title="登录密码" size="small">
      <form
        method="post"
        aria-label="重置用户密码"
        className={styles.form}
        onSubmit={(event) => {
          event.preventDefault();
          const form = event.currentTarget;
          const newPassword = new FormData(form).get('newPassword');
          save.save(async () => {
            await call(url, '/password', 'POST', { newPassword });
            form.reset();
          }, '密码已重置，旧登录凭据已失效');
        }}
      >
        <div className={styles.field}>
          <label htmlFor="managed-new-password">新密码</label>
          <Input.Password
            id="managed-new-password"
            name="newPassword"
            autoComplete="new-password"
            minLength={12}
            maxLength={72}
            required
            disabled={save.saving}
            aria-describedby="managed-password-help"
          />
          <span id="managed-password-help">
            至少 12 个字符，最多 72 个 UTF-8 字节。重置后需重新登录。
          </span>
        </div>
        <Button htmlType="submit" loading={save.saving}>
          重置密码
        </Button>
        {save.feedback}
      </form>
    </Card>
  );
}

function Sessions({ url, writable }: { url: string; writable: boolean }) {
  const page = useRead<SessionPage>(url + '/sessions');
  const save = useSave();
  return (
    <Card
      title="登录会话"
      size="small"
      extra={<Button onClick={page.refresh}>刷新会话</Button>}
    >
      {page.error ? (
        <LoadFailed retry={page.refresh} />
      ) : !page.data ? (
        <Spin />
      ) : page.data.availability === 'UNAVAILABLE' ? (
        <Alert content="登录会话服务暂不可用" />
      ) : !page.data.items.length ? (
        '暂无有效会话'
      ) : (
        <ul className={styles.sessions}>
          {page.data.items.map((item) => (
            <li key={item.sessionRef}>
              <Space wrap>
                <span>{item.clientId}</span>
                <span>
                  最近活动 {new Date(item.lastSeenAt).toLocaleString()}
                </span>
                {item.current && <Tag>当前会话</Tag>}
                {writable && !item.current && (
                  <Popconfirm
                    title="退出此登录会话？"
                    onOk={() =>
                      save.save(async () => {
                        await call(
                          url,
                          '/sessions/' + encodeURIComponent(item.sessionRef),
                          'DELETE'
                        );
                        page.refresh();
                      }, '登录会话已退出')
                    }
                  >
                    <Button size="small" status="danger" disabled={save.saving}>
                      退出会话
                    </Button>
                  </Popconfirm>
                )}
              </Space>
            </li>
          ))}
        </ul>
      )}
      {save.feedback}
    </Card>
  );
}

const identityFields = [
  ['legalName', '法定姓名', 200],
  ['identityBirthDate', '身份证出生日期', 10],
  ['identityNumber', '身份证号码', 18],
  ['identityAddress', '身份证地址', 500],
] as const;

function DocumentPreview({
  title,
  image,
  onDecoded,
}: {
  title: string;
  image: ReturnType<typeof useImage>;
  onDecoded: (source: string) => void;
}) {
  return (
    <figure className={styles.document}>
      <figcaption>{title}</figcaption>
      {image.failed ? (
        <LoadFailed retry={image.refresh} />
      ) : image.loading ? (
        <Spin />
      ) : image.source ? (
        <Image
          src={image.source}
          width="100%"
          alt={title}
          onLoad={() => onDecoded(image.source)}
        />
      ) : (
        <Alert type="error" content="证件图片不可用" />
      )}
    </figure>
  );
}

function IdentityReviewPanel({
  url,
  viewingSelf,
  approve,
  reject,
  onReviewed,
}: {
  url: string;
  viewingSelf: boolean;
  approve: boolean;
  reject: boolean;
  onReviewed: () => void;
}) {
  const reviewUrl = url + '/identity-verification';
  const review = useRead<IdentityReview>(reviewUrl);
  const current = review.data;
  const documents = current?.revision
    ? reviewUrl + '/' + current.revision + '/documents/'
    : '';
  const portrait = useImage(documents && documents + 'portrait');
  const emblem = useImage(documents && documents + 'emblem');
  const [portraitDecoded, setPortraitDecoded] = useState('');
  const [emblemDecoded, setEmblemDecoded] = useState('');
  const save = useSave();
  if (review.error) return <LoadFailed retry={review.refresh} />;
  if (!current) return <Spin />;
  const pending = current.status === 'PENDING';
  const showApproval = pending && !viewingSelf && approve;
  const showRejection = pending && !viewingSelf && reject;
  const canApprove =
    Boolean(portrait.source && emblem.source) &&
    portraitDecoded === portrait.source &&
    emblemDecoded === emblem.source;

  return (
    <Space direction="vertical" className={styles.section}>
      {pending && viewingSelf && (
        <Alert
          type="info"
          content="这是你的实名认证申请，请由其他有审核权限的平台管理员处理。"
        />
      )}
      <Card
        title="实名认证"
        size="small"
        extra={
          <Button disabled={save.saving} onClick={review.refresh}>
            刷新审核状态
          </Button>
        }
      >
        <Descriptions
          column={1}
          data={[
            {
              label: '认证状态',
              value: <IdentityTag status={current.status} />,
            },
            ...(current.submittedAt
              ? [
                  {
                    label: '提交时间',
                    value: new Date(current.submittedAt).toLocaleString(),
                  },
                ]
              : []),
            ...(current.reviewedAt
              ? [
                  {
                    label: '审核时间',
                    value: new Date(current.reviewedAt).toLocaleString(),
                  },
                  { label: '审核人', value: current.reviewer },
                ]
              : []),
            ...(current.rejectionReason
              ? [{ label: '退回原因', value: current.rejectionReason }]
              : []),
            ...(current.status === 'APPROVED'
              ? identityFields.map(([field, label]) => ({
                  label,
                  value: current[field] || '—',
                }))
              : []),
          ]}
        />
      </Card>
      {documents && (
        <Card title="身份证原件" size="small">
          <div className={styles.documents}>
            <DocumentPreview
              title="身份证人像面"
              image={portrait}
              onDecoded={setPortraitDecoded}
            />
            <DocumentPreview
              title="身份证国徽面"
              image={emblem}
              onDecoded={setEmblemDecoded}
            />
          </div>
        </Card>
      )}
      {showApproval && (
        <Card title="录入证载信息" size="small">
          <form
            method="post"
            aria-label="录入证载信息"
            autoComplete="off"
            className={styles.form}
            onSubmit={(event) => {
              event.preventDefault();
              if (!canApprove) return;
              const values = new FormData(event.currentTarget);
              const facts = {} as IdentityFacts;
              identityFields.forEach(([field]) => {
                facts[field] = String(values.get(field) || '').trim();
              });
              save.save(async () => {
                review.setData(
                  await call<IdentityReview>(reviewUrl, '/approve', 'POST', {
                    revision: current.revision,
                    ...facts,
                  })
                );
                onReviewed();
              }, '审核通过，实名档案已保存');
            }}
          >
            <p>请核对两面原件，并按身份证记载录入以下四项。四项均为必填。</p>
            {identityFields.map(([field, label, length]) => (
              <div className={styles.field} key={field}>
                <label htmlFor={'review-' + field}>{label}</label>
                {field === 'identityAddress' ? (
                  <Input.TextArea
                    id={'review-' + field}
                    name={field}
                    maxLength={length}
                    rows={2}
                    required
                    disabled={save.saving}
                  />
                ) : (
                  <Input
                    id={'review-' + field}
                    name={field}
                    type={field === 'identityBirthDate' ? 'date' : 'text'}
                    maxLength={length}
                    pattern={
                      field === 'identityNumber'
                        ? '[0-9]{17}[0-9Xx]'
                        : undefined
                    }
                    spellCheck={false}
                    required
                    disabled={save.saving}
                  />
                )}
              </div>
            ))}
            <Button
              type="primary"
              htmlType="submit"
              loading={save.saving}
              disabled={!canApprove}
            >
              通过并保存实名档案
            </Button>
          </form>
        </Card>
      )}
      {showRejection && (
        <Card title="退回申请" size="small">
          <form
            method="post"
            aria-label="退回实名认证"
            className={styles.form}
            onSubmit={(event) => {
              event.preventDefault();
              const rejectionReason = String(
                new FormData(event.currentTarget).get('rejectionReason') || ''
              ).trim();
              save.save(async () => {
                review.setData(
                  await call<IdentityReview>(reviewUrl, '/reject', 'POST', {
                    revision: current.revision,
                    rejectionReason,
                  })
                );
                onReviewed();
              }, '申请已退回，用户可以重新提交');
            }}
          >
            <div className={styles.field}>
              <label htmlFor="review-reason">退回原因（必填）</label>
              <Input.TextArea
                id="review-reason"
                name="rejectionReason"
                required
                maxLength={500}
                rows={2}
                disabled={save.saving}
                aria-describedby="review-reason-help"
              />
              <span id="review-reason-help">
                原因会在用户的个人中心显示。请说明如何补正。
              </span>
            </div>
            <Button status="danger" htmlType="submit" loading={save.saving}>
              退回并允许重新提交
            </Button>
          </form>
        </Card>
      )}
      {save.feedback}
    </Space>
  );
}

export default function PlatformUserManagement({
  username,
  viewingSelf,
  qualification,
  initialTab,
  onBack,
  onReviewed,
}: {
  username: string;
  viewingSelf: boolean;
  qualification: Record<string, boolean>;
  initialTab: string;
  onBack: () => void;
  onReviewed: () => void;
}) {
  const url = usersUrl + '/' + encodeURIComponent(username);
  const allowed = (name: string) => qualification['identity.platform.' + name];
  const tabs = [
    ...(allowed('profile') ? ['profile'] : []),
    ...(allowed('contacts') || allowed('resetPassword') || allowed('sessions')
      ? ['security']
      : []),
    ...(allowed('identityQueue') ? ['identity'] : []),
  ];
  const [selected, setSelected] = useState(initialTab);
  const activeTab = tabs.includes(selected) ? selected : tabs[0];

  return (
    <Card
      title={username}
      extra={<Button onClick={onBack}>返回平台用户列表</Button>}
    >
      {activeTab ? (
        <Tabs activeTab={activeTab} onChange={setSelected} destroyOnHide>
          {tabs.includes('profile') && (
            <Tabs.TabPane key="profile" title="基本信息">
              <Profile url={url} writable={allowed('saveProfile')} />
            </Tabs.TabPane>
          )}
          {tabs.includes('security') && (
            <Tabs.TabPane key="security" title="安全设置">
              <Space direction="vertical" className={styles.section}>
                {allowed('contacts') && (
                  <Contacts url={url} writable={allowed('saveContacts')} />
                )}
                {allowed('resetPassword') && <PasswordReset url={url} />}
                {allowed('sessions') && (
                  <Sessions url={url} writable={allowed('revokeSession')} />
                )}
              </Space>
            </Tabs.TabPane>
          )}
          {tabs.includes('identity') && (
            <Tabs.TabPane key="identity" title="实名认证">
              <IdentityReviewPanel
                url={url}
                viewingSelf={viewingSelf}
                approve={allowed('approveIdentity')}
                reject={allowed('rejectIdentity')}
                onReviewed={onReviewed}
              />
            </Tabs.TabPane>
          )}
        </Tabs>
      ) : (
        <Alert content="当前账号没有查看此用户资料的权限" />
      )}
    </Card>
  );
}
