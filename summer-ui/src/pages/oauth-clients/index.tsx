import AppLoading from '@/components/AppLoading';
import useInitialLoading from '@/hooks/useInitialLoading';
import { useBusinessDictionary } from '@/pages/dictionary/business';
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
import {
  IconApps,
  IconCheckCircleFill,
  IconCloseCircleFill,
  IconMore,
} from '@arco-design/web-react/icon';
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
  const states = useBusinessDictionary('activation', {
    ACTIVE: t['oauthClients.active'], DISABLED: t['oauthClients.disabled'],
  });
  const tenant = useActiveEnterprise();
  const { actions: operations, pending: checking } = useInterfaceOperations({ kind: 'PLATFORM' }, [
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
  const initializing = useInitialLoading(checking || loading);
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
  }, [initializing]);
  useEffect(() => {
    if (deleting) deleteDialog.current?.showModal();
  }, [deleting]);
  useEffect(() => {
    const dialog = deleteDialog.current;
    const clear = () => setDeleting(null);
    dialog?.addEventListener('close', clear);
    return () => dialog?.removeEventListener('close', clear);
  }, [initializing]);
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
    return states.labels[client.status] || client.status;
  };
  if (initializing) return <AppLoading fullScreen={false} />;
  return (
    <Card
      title={t['oauthClients.title']}
      extra={
        operations['applications.create'] && (
          <Button
            type="primary"
            disabled={!tenant.tenantId}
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
        !tenant.tenantId && (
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
            ...states.options,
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
          const active = proxied || client?.status === 'ACTIVE';
          const disabled = !proxied && client?.status === 'DISABLED';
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
              <header className="application-list-identity">
                <Avatar size={24} className="application-row-icon">
                  {application.iconUrl ? (
                    <img src={application.iconUrl} alt="" />
                  ) : (
                    <IconApps aria-hidden="true" />
                  )}
                </Avatar>
                <div className="application-list-heading">
                  <h3 className="application-list-name">
                    <span className="application-list-label">
                      {t['oauthClients.name']}
                    </span>
                    {launchUrl ? (
                      <a
                        className="application-launch-link"
                        href={launchUrl}
                        target="_blank"
                        rel="noopener noreferrer"
                        aria-description={t['oauthClients.opensInNewTab']}
                      >
                        {application.name}
                      </a>
                    ) : (
                      <span>{application.name}</span>
                    )}
                  </h3>
                  <span className="application-list-label">
                    {t['oauthClients.status']}
                  </span>
                  <Tag
                    size="small"
                    color={active ? 'green' : disabled ? 'red' : 'gray'}
                    icon={
                      active ? (
                        <IconCheckCircleFill aria-hidden="true" />
                      ) : disabled ? (
                        <IconCloseCircleFill aria-hidden="true" />
                      ) : undefined
                    }
                  >
                    {proxied ? states.labels.ACTIVE : statusLabel(client)}
                  </Tag>
                </div>
              </header>
              <p className="application-list-description">
                <span className="application-list-label">
                  {t['oauthClients.applicationDescription']}
                </span>
                <span>{application.description || '—'}</span>
              </p>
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
              </dl>
              {editable && (
                <footer className="application-list-actions">
                  {operations['applications.edit'] && (
                    <Button
                      aria-label={t['oauthClients.editApplication']}
                      title={t['oauthClients.editApplication']}
                      type="text"
                      size="small"
                      disabled={pending}
                      onClick={() => setProfile(application)}
                    >
                      {t['oauthClients.card.edit']}
                    </Button>
                  )}
                  {client && operations['applications.credentials'] && (
                    <Button
                      aria-label={t['oauthClients.viewCredentials']}
                      title={t['oauthClients.viewCredentials']}
                      type="text"
                      size="small"
                      disabled={pending}
                      onClick={() => void viewCredentials(application)}
                    >
                      {t['oauthClients.card.credentials']}
                    </Button>
                  )}
                  {!proxied && operations['applications.security.read'] && (
                    <Button
                      aria-label={t['oauthClients.security']}
                      title={t['oauthClients.security']}
                      type="text"
                      size="small"
                      disabled={pending}
                      onClick={() =>
                        setSettings({ application, panel: 'security' })
                      }
                    >
                      {t['oauthClients.card.security']}
                    </Button>
                  )}
                  {!proxied && operations['applications.permissions.read'] && (
                    <Button
                      aria-label={t['oauthClients.permissions']}
                      title={t['oauthClients.permissions']}
                      type="text"
                      size="small"
                      disabled={pending}
                      onClick={() =>
                        setSettings({ application, panel: 'permissions' })
                      }
                    >
                      {t['oauthClients.card.permissions']}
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
                </footer>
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
      {profile && (profile !== 'new' || tenant.tenantId) && (
        <ApplicationForm
          key={profile === 'new' ? tenant.tenantId : profile.applicationId}
          application={profile === 'new' ? undefined : profile}
          enterpriseId={tenant.tenantId}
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
