import React, { useCallback, useEffect, useRef, useState } from 'react';
import {
  Alert,
  Avatar,
  Button,
  Card,
  Dropdown,
  Empty,
  Input,
  Menu,
  Modal,
  Message,
  Select,
  Space,
  Spin,
  Tag,
  Typography,
} from '@arco-design/web-react';
import { IconApps, IconMore } from '@arco-design/web-react/icon';
import useLocale from '@/utils/useLocale';
import { useInterfaceOperations } from '@/auth/useInterfaceOperations';
import useActiveEnterprise from '@/hooks/useActiveEnterprise';
import {
  deleteApplicationProfile,
  listApplicationConnections,
  ApplicationProfile,
  OAuthClient,
  readApplicationCredentials,
  rotateApplicationCredentials,
  setOAuthClientStatus,
} from './api';
import { SummerApiError } from '../customer/api';
import ApplicationForm, {
  isApplicationServicePath,
  isServiceUrl,
} from './application-form';
import ApplicationSettings from './application-settings';
import locale from './locale';
import './style.less';

function isBuiltIn(client?: OAuthClient) {
  return client?.builtIn || client?.clientId === 'summer-ui';
}

export default function OAuthClientsPage() {
  const t = { ...useLocale(), ...useLocale(locale) };
  const tenant = useActiveEnterprise();
  const operations = useInterfaceOperations({ kind: 'PLATFORM' }, [
    'applications.create',
    'applications.edit',
    'applications.status',
    'applications.delete',
    'applications.credentials',
    'applications.rotate',
    'applications.security.read',
    'applications.security.write',
    'applications.permissions.read',
    'applications.permissions.write',
  ]);
  const canDelete = operations['applications.delete'];
  const [clients, setClients] = useState<OAuthClient[]>([]);
  const [applications, setApplications] = useState<ApplicationProfile[]>([]);
  const [loading, setLoading] = useState(true);
  const [search, setSearch] = useState('');
  const [status, setStatus] = useState('all');
  const [openMenuId, setOpenMenuId] = useState<string>();
  const [profile, setProfile] = useState<ApplicationProfile | 'new' | null>(
    null
  );
  const [settings, setSettings] = useState<{
    application: ApplicationProfile;
    panel: 'security' | 'permissions';
  } | null>(null);
  const [error, setError] = useState('');
  const [credential, setCredential] = useState<{
    clientId: string;
    secret?: string;
  } | null>(null);
  const credentialDialog = useRef<
    HTMLDialogElement & { open: boolean; showModal(): void }
  >(null);
  const deleteDialog = useRef<HTMLDialogElement & { showModal(): void }>(null);
  const [deleting, setDeleting] = useState<ApplicationProfile | null>(null);
  const [busy, setBusy] = useState<string[]>([]);
  const busyRef = useRef(new Set<string>());
  const listRequest = useRef(0);
  useEffect(() => {
    if (
      credential &&
      credentialDialog.current &&
      !credentialDialog.current.open
    )
      credentialDialog.current.showModal();
  }, [credential]);
  useEffect(() => {
    const dialog = credentialDialog.current;
    const clear = () => setCredential(null);
    dialog?.addEventListener('close', clear);
    return () => dialog?.removeEventListener('close', clear);
  }, []);
  useEffect(() => {
    if (deleting) deleteDialog.current?.showModal();
  }, [deleting]);
  useEffect(() => {
    const dialog = deleteDialog.current;
    const clear = () => setDeleting(null);
    dialog?.addEventListener('close', clear);
    return () => dialog?.removeEventListener('close', clear);
  }, []);
  const fallbackError = t['oauthClients.error'];
  const failureText = useCallback(
    (failure: unknown) =>
      failure instanceof SummerApiError
        ? `${failure.message}${
            failure.requestId ? ` (${failure.requestId})` : ''
          }`
        : fallbackError,
    [fallbackError]
  );
  const run = async (
    key: string,
    action: () => Promise<void>,
    refresh = true
  ) => {
    if (busyRef.current.has(key)) return;
    busyRef.current.add(key);
    setBusy(Array.from(busyRef.current));
    try {
      await action();
      if (refresh) await load();
    } catch (failure) {
      setError(failureText(failure));
    } finally {
      busyRef.current.delete(key);
      setBusy(Array.from(busyRef.current));
    }
  };
  const load = useCallback(async () => {
    const request = ++listRequest.current;
    setLoading(true);
    try {
      setError('');
      const next = await listApplicationConnections();
      if (request === listRequest.current) {
        setClients(next.clients);
        setApplications(next.applications);
      }
    } catch (failure) {
      if (request === listRequest.current) setError(failureText(failure));
    } finally {
      if (request === listRequest.current) setLoading(false);
    }
  }, [failureText]);
  useEffect(() => {
    void load();
    const refreshOnReturn = () => {
      if (document.visibilityState === 'visible') void load();
    };
    document.addEventListener('visibilitychange', refreshOnReturn);
    return () =>
      document.removeEventListener('visibilitychange', refreshOnReturn);
  }, [load]);
  const viewCredentials = (application: ApplicationProfile) =>
    run(
      application.applicationId,
      async () => {
        setError('');
        const result = await readApplicationCredentials(application);
        if (result.clientId) {
          setCredential({
            clientId: result.clientId,
            secret: result.clientSecret,
          });
        }
      },
      false
    );
  const changeStatus = (application: ApplicationProfile, client: OAuthClient) =>
    run(application.applicationId, async () => {
      await setOAuthClientStatus(
        client.clientId,
        client.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE',
        client.version
      );
      Message.success(t['oauthClients.saved']);
    });
  const rotate = (application: ApplicationProfile, client?: OAuthClient) => {
    const action =
      t[client?.hasSecret ? 'oauthClients.rotate' : 'oauthClients.issueSecret'];
    Modal.confirm({
      title: action,
      content:
        t[client ? 'oauthClients.rotateDetail' : 'oauthClients.issueDetail'],
      okText: action,
      cancelText: t['oauthClients.cancel'],
      onOk: () =>
        run(application.applicationId, async () => {
          const result = await rotateApplicationCredentials(application);
          setCredential({
            clientId: result.clientId,
            secret: result.clientSecret,
          });
        }),
    });
  };
  const clientsByApp = new Map(
    clients.map((client) => [client.applicationId, client])
  );
  const query = search.trim().toLowerCase();
  const visibleApplications = applications.filter((application) => {
    const client = clientsByApp.get(application.applicationId);
    const applicationStatus = application.servicePath
      ? 'ACTIVE'
      : client?.status || 'unconfigured';
    return (
      (status === 'all' || status === applicationStatus) &&
      (!query ||
        [
          application.name,
          application.description,
          application.serviceUrl,
          application.servicePath,
          client?.clientId,
        ].some((value) => value?.toLowerCase().includes(query)))
    );
  });
  const statusLabel = (client?: OAuthClient) => {
    if (!client) return t['oauthClients.unconfigured'];
    if (client.status === 'ACTIVE') return t['oauthClients.active'];
    return client.status === 'DISABLED'
      ? t['oauthClients.disabled']
      : client.status;
  };
  return (
    <Card
      title={t['oauthClients.title']}
      extra={
        operations['applications.create'] && (
          <Button
            type="primary"
            disabled={!tenant.enterpriseId}
            onClick={() => setProfile('new')}
          >
            {t['oauthClients.create']}
          </Button>
        )
      }
    >
      {error && (
        <Alert type="error" content={error} style={{ marginBottom: 16 }} />
      )}
      {operations['applications.create'] &&
        tenant.ready &&
        !tenant.enterpriseId && (
          <Typography.Paragraph type="secondary">
            {t['oauthClients.chooseTenant']}
          </Typography.Paragraph>
        )}
      <div className="application-list-toolbar">
        <Input.Search
          aria-label={t['oauthClients.search']}
          placeholder={t['oauthClients.search']}
          value={search}
          onChange={(value) => {
            setOpenMenuId(undefined);
            setSearch(value);
          }}
          allowClear
        />
        <Select
          aria-label={t['oauthClients.status']}
          value={status}
          onChange={(value) => {
            setOpenMenuId(undefined);
            setStatus(value);
          }}
          options={[
            { value: 'all', label: t['oauthClients.allStatuses'] },
            { value: 'ACTIVE', label: t['oauthClients.active'] },
            { value: 'DISABLED', label: t['oauthClients.disabled'] },
            { value: 'unconfigured', label: t['oauthClients.unconfigured'] },
          ]}
        />
      </div>
      {loading && visibleApplications.length === 0 && (
        <Spin block className="application-list-loading" />
      )}
      <ul
        className="application-list"
        role="list"
        aria-label={t['oauthClients.applicationList']}
        aria-busy={loading}
      >
        {visibleApplications.map((application) => {
          const client = clientsByApp.get(application.applicationId);
          const servicePath = application.servicePath;
          const proxied = Boolean(servicePath);
          const proxyProtocol =
            application.proxyProtocol === 'HTTP_2'
              ? t['oauthClients.proxyProtocolHttp2']
              : application.proxyProtocol === 'HTTP_1_1'
              ? t['oauthClients.proxyProtocolFallback']
              : t['oauthClients.proxyProtocolPending'];
          const launchUrl =
            servicePath && isApplicationServicePath(servicePath)
              ? `${servicePath}/`
              : client?.status === 'ACTIVE' &&
                application.inAppLoginUrl &&
                isServiceUrl(application.inAppLoginUrl)
              ? application.inAppLoginUrl
              : undefined;
          const pending = busy.includes(application.applicationId);
          const editable = !isBuiltIn(client);
          const canRotate =
            editable && !proxied && operations['applications.rotate'];
          const canChangeStatus =
            editable && client && operations['applications.status'];
          return (
            <li
              key={application.applicationId}
              className="application-list-row"
            >
              <div className="application-list-identity">
                <Avatar
                  shape="square"
                  size={48}
                  className="application-row-icon"
                >
                  {application.iconUrl ? (
                    <img src={application.iconUrl} alt="" />
                  ) : (
                    <IconApps aria-hidden="true" />
                  )}
                </Avatar>
                <dl className="application-list-application">
                  <dt>{t['oauthClients.name']}</dt>
                  <dd>
                    {launchUrl ? (
                      <a
                        className="application-list-name application-launch-link"
                        href={launchUrl}
                        target="_blank"
                        rel="noopener noreferrer"
                        aria-description={t['oauthClients.opensInNewTab']}
                      >
                        {application.name}
                      </a>
                    ) : (
                      <Typography.Text bold className="application-list-name">
                        {application.name}
                      </Typography.Text>
                    )}
                  </dd>
                  <dt>{t['oauthClients.applicationDescription']}</dt>
                  <dd className="application-list-description">
                    {application.description || '—'}
                  </dd>
                </dl>
              </div>
              <dl className="application-list-details">
                <div>
                  <dt>
                    {
                      t[
                        proxied
                          ? 'oauthClients.proxyTarget'
                          : 'oauthClients.serviceUrl'
                      ]
                    }
                  </dt>
                  <dd>{application.serviceUrl || '—'}</dd>
                </div>
                <div>
                  <dt>
                    {
                      t[
                        proxied
                          ? 'oauthClients.servicePath'
                          : 'oauthClients.clientId'
                      ]
                    }
                  </dt>
                  <dd className="application-client-id">
                    {servicePath || client?.clientId || '—'}
                  </dd>
                </div>
                {proxied && (
                  <div>
                    <dt>{t['oauthClients.proxyProtocol']}</dt>
                    <dd>{proxyProtocol}</dd>
                  </div>
                )}
                <div>
                  <dt>{t['oauthClients.creator']}</dt>
                  <dd>{application.owner || '—'}</dd>
                </div>
                <div>
                  <dt>{t['oauthClients.status']}</dt>
                  <dd>
                    <Tag
                      color={
                        proxied || client?.status === 'ACTIVE'
                          ? 'green'
                          : 'gray'
                      }
                    >
                      {proxied ? t['oauthClients.active'] : statusLabel(client)}
                    </Tag>
                  </dd>
                </div>
              </dl>
              {editable && (
                <div className="application-list-actions">
                  {operations['applications.edit'] && (
                    <Button
                      type="text"
                      size="small"
                      disabled={pending}
                      onClick={() => setProfile(application)}
                    >
                      {t['oauthClients.editApplication']}
                    </Button>
                  )}
                  {client && operations['applications.credentials'] && (
                    <Button
                      type="text"
                      size="small"
                      disabled={pending}
                      onClick={() => void viewCredentials(application)}
                    >
                      {t['oauthClients.viewCredentials']}
                    </Button>
                  )}
                  {!proxied && operations['applications.security.read'] && (
                    <Button
                      type="text"
                      size="small"
                      disabled={pending}
                      onClick={() =>
                        setSettings({ application, panel: 'security' })
                      }
                    >
                      {t['oauthClients.security']}
                    </Button>
                  )}
                  {!proxied && operations['applications.permissions.read'] && (
                    <Button
                      type="text"
                      size="small"
                      disabled={pending}
                      onClick={() =>
                        setSettings({ application, panel: 'permissions' })
                      }
                    >
                      {t['oauthClients.permissions']}
                    </Button>
                  )}
                  {(canRotate || canChangeStatus || canDelete) && (
                    <Dropdown
                      trigger="click"
                      position="br"
                      disabled={pending}
                      triggerProps={{ escToClose: true }}
                      getPopupContainer={(trigger) => trigger.parentElement}
                      popupVisible={openMenuId === application.applicationId}
                      onVisibleChange={(visible) =>
                        setOpenMenuId((current) =>
                          visible
                            ? application.applicationId
                            : current === application.applicationId
                            ? undefined
                            : current
                        )
                      }
                      droplist={
                        <Menu
                          aria-label={`${application.name} · ${t['oauthClients.moreActions']}`}
                          onKeyDown={(event) => {
                            if (event.key !== 'Escape') return;
                            event.stopPropagation();
                            event.currentTarget
                              .closest('.application-list-actions')
                              ?.querySelector<HTMLButtonElement>(
                                '[aria-haspopup="menu"]'
                              )
                              ?.focus();
                            setOpenMenuId(undefined);
                          }}
                        >
                          {canRotate && (
                            <Menu.Item
                              key="rotate"
                              onClick={() => rotate(application, client)}
                            >
                              {
                                t[
                                  client?.hasSecret
                                    ? 'oauthClients.rotate'
                                    : 'oauthClients.issueSecret'
                                ]
                              }
                            </Menu.Item>
                          )}
                          {canChangeStatus && (
                            <Menu.Item
                              key="status"
                              onClick={() =>
                                void changeStatus(application, client)
                              }
                            >
                              {
                                t[
                                  client.status === 'ACTIVE'
                                    ? 'oauthClients.disable'
                                    : 'oauthClients.enable'
                                ]
                              }
                            </Menu.Item>
                          )}
                          {canDelete && (
                            <Menu.Item
                              key="delete"
                              onClick={() => setDeleting(application)}
                            >
                              <Typography.Text type="error">
                                {t['oauthClients.deleteApplication']}
                              </Typography.Text>
                            </Menu.Item>
                          )}
                        </Menu>
                      }
                    >
                      <Button
                        size="small"
                        icon={<IconMore aria-hidden="true" />}
                        aria-label={`${application.name} · ${t['oauthClients.moreActions']}`}
                        aria-haspopup="menu"
                        aria-expanded={openMenuId === application.applicationId}
                      />
                    </Dropdown>
                  )}
                </div>
              )}
            </li>
          );
        })}
      </ul>
      {!loading && !error && visibleApplications.length === 0 && (
        <Empty
          description={
            t[
              query || status !== 'all'
                ? 'oauthClients.noMatchingApplications'
                : 'oauthClients.noApplications'
            ]
          }
        />
      )}
      {profile && (profile !== 'new' || tenant.enterpriseId) && (
        <ApplicationForm
          key={profile === 'new' ? tenant.enterpriseId : profile.applicationId}
          application={profile === 'new' ? undefined : profile}
          enterpriseId={tenant.enterpriseId}
          failureText={failureText}
          onClose={() => setProfile(null)}
          onSaved={(result) => {
            setProfile(null);
            if (result.clientId)
              setCredential({
                clientId: result.clientId,
                secret: result.clientSecret,
              });
            Message.success(t['oauthClients.profileSaved']);
            void load();
          }}
        />
      )}
      {settings && (
        <ApplicationSettings
          {...settings}
          canWrite={operations[`applications.${settings.panel}.write`]}
          failureText={failureText}
          onClose={() => setSettings(null)}
          onSaved={() => {
            setSettings(null);
            Message.success(t['oauthClients.saved']);
            void load();
          }}
        />
      )}
      <dialog
        ref={deleteDialog}
        className="application-credential-dialog"
        aria-labelledby="application-delete-title"
        aria-describedby="application-delete-detail"
      >
        {deleting && (
          <>
            <Typography.Title heading={1} id="application-delete-title">
              {t['oauthClients.deleteApplication']}
            </Typography.Title>
            <Typography.Paragraph>{deleting.name}</Typography.Paragraph>
            <Typography.Paragraph id="application-delete-detail">
              {
                t[
                  deleting.servicePath
                    ? 'oauthClients.deleteProxyDetail'
                    : 'oauthClients.deleteDetail'
                ]
              }
            </Typography.Paragraph>
            <form method="dialog" className="application-profile-actions">
              <Space>
                <Button autoFocus htmlType="submit">
                  {t['oauthClients.cancel']}
                </Button>
                <Button
                  type="primary"
                  status="danger"
                  htmlType="submit"
                  onClick={() =>
                    void run(deleting.applicationId, async () => {
                      try {
                        await deleteApplicationProfile(deleting);
                      } catch (failure) {
                        if (
                          failure instanceof SummerApiError &&
                          (failure.status === 404 || failure.status === 412)
                        ) {
                          await load();
                        }
                        throw failure;
                      }
                      Message.success(t['oauthClients.deleted']);
                    })
                  }
                >
                  {t['oauthClients.deleteApplication']}
                </Button>
              </Space>
            </form>
          </>
        )}
      </dialog>
      <dialog
        ref={credentialDialog}
        className="application-credential-dialog"
        aria-labelledby="application-credential-title"
      >
        {credential && (
          <>
            <Typography.Title heading={4} id="application-credential-title">
              {t['oauthClients.credentials']}
            </Typography.Title>
            <Typography.Text>{t['oauthClients.clientId']}</Typography.Text>
            <Typography.Paragraph code copyable>
              {credential.clientId}
            </Typography.Paragraph>
            {credential.secret ? (
              <>
                <Typography.Text>{t['oauthClients.secret']}</Typography.Text>
                <Typography.Paragraph code copyable>
                  {credential.secret}
                </Typography.Paragraph>
              </>
            ) : (
              <Typography.Paragraph>
                {t['oauthClients.secretUnavailable']}
              </Typography.Paragraph>
            )}
            <form method="dialog">
              <Button autoFocus htmlType="submit" type="primary">
                {t['oauthClients.close']}
              </Button>
            </form>
          </>
        )}
      </dialog>
    </Card>
  );
}
