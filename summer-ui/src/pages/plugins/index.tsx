import React, { useEffect, useState } from 'react';
import { Alert, Button, Card, Input, Spin, Tag } from '@arco-design/web-react';
import {
  IconHistory,
  IconPlus,
  IconRefresh,
  IconSearch,
} from '@arco-design/web-react/icon';
import { useInterfaceOperations } from '@/auth/useInterfaceOperations';
import useActiveEnterprise from '@/hooks/useActiveEnterprise';
import { useBusinessDictionary } from '@/pages/dictionary/business';
import { listPlugins, Plugin, PluginStatus } from './api';
import { usePluginText } from './locale';
import { Failure, usePluginRead } from './shared';
import ChangeDialog, { Change } from './ChangeDialog';
import { DiagnosticDialog, HistoryDialog } from './ReadDialogs';
import styles from './style.module.less';

const operation = {
  REGISTER: 'plugins.register',
  ENABLE: 'plugins.enable',
  DISABLE: 'plugins.disable',
  SWITCH: 'plugins.upgrade',
  PREFLIGHT: 'plugins.preflight',
  RETRY_AUDIT: 'plugins.retryAudit',
  UNINSTALL: 'plugins.uninstall',
  HISTORY: 'plugins.history',
  DIAGNOSTIC: 'plugins.diagnostic',
};

type Dialog =
  | Change
  | { kind: 'HISTORY' }
  | { kind: 'DIAGNOSTIC'; plugin: Plugin };

export default function PluginsPage() {
  const { tenantId, contextVersion } = useActiveEnterprise();
  return <PluginManagement key={tenantId + ':' + contextVersion} />;
}

function PluginManagement() {
  const t = usePluginText();
  const states = useBusinessDictionary<PluginStatus>('plugin-status', {
    REGISTERED: t.registered,
    ENABLED: t.enabled,
    DISABLED: t.disabled,
    INCOMPATIBLE: t.incompatible,
  });
  const [keyword, setKeyword] = useState('');
  const [state, setState] = useState('');
  const [dialog, setDialog] = useState<Dialog>();
  const { value, error, loading, refresh } = usePluginRead(listPlugins);
  // Another administrator may have changed the installed versions. Keep an
  // open confirmation bound to the revision the user actually reviewed.
  useEffect(() => {
    if (dialog) return;
    const onFocus = () => refresh();
    window.addEventListener('focus', onFocus);
    return () => window.removeEventListener('focus', onFocus);
  }, [dialog, refresh]);
  const uploadMaxBytes = value?.catalog?.uploadMaxBytes;
  const ops = useInterfaceOperations(
    { kind: 'PLATFORM' },
    uploadMaxBytes
      ? [...Object.values(operation), 'plugins.inspect']
      : Object.values(operation),
    Boolean(value)
  );
  const allowed = (kind: Dialog['kind']) =>
    ops[operation[kind]] === true &&
    (kind !== 'REGISTER' || ops['plugins.inspect'] === true);

  const plugins = (value?.items || []).filter(
    (plugin) => plugin.source === 'OSGI'
  );
  const catalog = value?.catalog;
  const ready = catalog?.runtimeStatus === 'READY';
  const releases = catalog?.approved || [];
  const query = keyword.trim().toLowerCase();
  const visible = plugins.filter(
    (item) =>
      (!state || item.status === state) &&
      (!query ||
        `${item.pluginId} ${item.displayName || ''} ${
          catalog?.releases?.[item.artifactDigest]?.mainBundle.symbolicName ||
          ''
        }`
          .toLowerCase()
          .includes(query))
  );
  const close = () => setDialog(undefined);
  const reload = () => {
    close();
    refresh();
  };

  function row(plugin: Plugin) {
    const id = plugin.pluginId;
    const release = catalog?.releases?.[plugin.artifactDigest];
    const enabled = plugin.status === 'ENABLED';
    const pending = catalog?.pendingCleanup.includes(id);
    const down = catalog?.unavailable.includes(id);
    const options = releases.filter(
      (item) =>
        item.pluginId === id &&
        (item.change === 'UPGRADE' || item.change === 'ROLLBACK')
    );
    const toggle = enabled || pending ? 'DISABLE' : 'ENABLE';
    const canEnable =
      plugin.trusted && ready && plugin.status !== 'INCOMPATIBLE';
    return (
      <tr key={id}>
        <th scope="row" id={'plugin-' + id}>
          {plugin.displayName || id}
          {plugin.displayName && plugin.displayName !== id && (
            <small>{id}</small>
          )}
        </th>
        <td data-label={t.artifact}>
          <div>
            {plugin.version}
            {release && <small>{release.mainBundle.symbolicName}</small>}
          </div>
        </td>
        <td data-label={t.publisher}>{release?.publisher || '—'}</td>
        <td data-label={t.domain}>
          {release?.domain === 'PLATFORM'
            ? t.platform
            : release?.domain === 'TENANT'
            ? t.tenant
            : '—'}
        </td>
        <td data-label={t.status}>
          <div>
            <Tag
              color={
                enabled && !down
                  ? 'green'
                  : down || plugin.status === 'INCOMPATIBLE'
                  ? 'red'
                  : 'gray'
              }
            >
              {states.labels[plugin.status] || plugin.status}
            </Tag>
            {(pending || down) && (
              <small className={styles.warning}>
                {pending ? t.cleanup : t.notReady}
              </small>
            )}
          </div>
        </td>
        <td data-label={t.trust}>
          <span className={plugin.trusted ? styles.approved : styles.warning}>
            {plugin.trusted ? t.approved : t.revoked}
          </span>
        </td>
        <td className={styles.actionCell}>
          <div className={styles.actions}>
            {allowed(toggle) && (
              <Button
                type="text"
                size="small"
                aria-describedby={'plugin-' + id}
                disabled={loading || (toggle === 'ENABLE' && !canEnable)}
                onClick={() => setDialog({ kind: toggle, plugin })}
              >
                {pending ? t.retryCleanup : t[toggle]}
              </Button>
            )}
            {allowed('SWITCH') && (
              <Button
                type="text"
                size="small"
                aria-describedby={'plugin-' + id}
                disabled={
                  loading || enabled || pending || !ready || !options.length
                }
                title={
                  enabled
                    ? t.stopFirst
                    : !options.length
                    ? t.noChanges
                    : undefined
                }
                onClick={() =>
                  setDialog({ kind: 'SWITCH', plugin, releases: options })
                }
              >
                {t.switchVersion}
              </Button>
            )}
            {allowed('DIAGNOSTIC') && (
              <Button
                type="text"
                size="small"
                disabled={loading}
                aria-describedby={'plugin-' + id}
                onClick={() => setDialog({ kind: 'DIAGNOSTIC', plugin })}
              >
                {t.diagnostic}
              </Button>
            )}
            {allowed('UNINSTALL') && (
              <Button
                type="text"
                size="small"
                status="danger"
                aria-describedby={'plugin-' + id}
                disabled={loading || enabled || pending}
                title={enabled ? t.stopFirst : undefined}
                onClick={() => setDialog({ kind: 'UNINSTALL', plugin })}
              >
                {t.UNINSTALL}
              </Button>
            )}
          </div>
        </td>
      </tr>
    );
  }

  return (
    <Card className={styles.panel}>
      <header className={styles.heading}>
        <h1>{t.title}</h1>
        <div className={styles.buttons}>
          <Button
            aria-label={t.refresh}
            icon={<IconRefresh aria-hidden="true" />}
            onClick={reload}
          >
            {t.refresh}
          </Button>
          {allowed('HISTORY') && (
            <Button
              icon={<IconHistory aria-hidden="true" />}
              onClick={() => setDialog({ kind: 'HISTORY' })}
            >
              {t.history}
            </Button>
          )}
          {allowed('REGISTER') && (
            <Button
              type="primary"
              icon={<IconPlus aria-hidden="true" />}
              disabled={loading || !ready}
              onClick={() => setDialog({ kind: 'REGISTER', uploadMaxBytes })}
            >
              {t.install}
            </Button>
          )}
        </div>
      </header>
      <Failure error={error} />
      {value && !ready && (
        <Alert
          type="warning"
          content={
            <div className={styles.notice}>
              <span>
                {catalog?.runtimeStatus === 'DISABLED'
                  ? t.runtimeOff
                  : t.runtimeFailed}
              </span>
              {allowed('REGISTER') && (
                <span>
                  {catalog?.runtimeStatus === 'DISABLED'
                    ? t.runtimeHelp
                    : t.runtimeRetry}
                </span>
              )}
            </div>
          }
        />
      )}
      {value && (
        <div className={styles.filters}>
          <Input
            prefix={<IconSearch aria-hidden="true" />}
            allowClear
            aria-label={t.search}
            placeholder={t.search}
            value={keyword}
            onChange={setKeyword}
          />
          <select
            aria-label={t.status}
            value={state}
            onChange={(event) => setState(event.target.value)}
          >
            <option value="">{t.all}</option>
            {states.options.map((item) => (
              <option key={item.value} value={item.value}>
                {item.label}
              </option>
            ))}
          </select>
          <span className={styles.count} role="status">
            {t.installed} {plugins.length}
          </span>
        </div>
      )}
      {loading && !value && (
        <div className={styles.empty}>
          <Spin />
        </div>
      )}
      {value && (
        <div
          className={styles.tableWrap}
          role="region"
          aria-label={t.title}
          tabIndex={0}
          aria-busy={loading}
        >
          <table className={styles.plugins} aria-label={t.title}>
            <thead>
              <tr>
                <th scope="col">{t.name}</th>
                <th scope="col">{t.artifact}</th>
                <th scope="col">{t.publisher}</th>
                <th scope="col">{t.domain}</th>
                <th scope="col">{t.status}</th>
                <th scope="col">{t.trust}</th>
                <th scope="col">{t.actions}</th>
              </tr>
            </thead>
            <tbody>{visible.map(row)}</tbody>
          </table>
          {!visible.length && (
            <div className={styles.empty}>
              {plugins.length ? (
                <>
                  {t.noMatch}
                  <Button
                    type="text"
                    onClick={() => {
                      setKeyword('');
                      setState('');
                    }}
                  >
                    {t.reset}
                  </Button>
                </>
              ) : (
                t.empty
              )}
            </div>
          )}
        </div>
      )}
      {dialog &&
        (dialog.kind === 'DIAGNOSTIC' ? (
          <DiagnosticDialog
            plugin={dialog.plugin}
            canRetry={ops[operation.RETRY_AUDIT] === true}
            release={catalog?.releases?.[dialog.plugin.artifactDigest]}
            labels={states.labels}
            onClose={close}
            onRefresh={reload}
          />
        ) : dialog.kind === 'HISTORY' ? (
          <HistoryDialog onClose={close} labels={states.labels} />
        ) : (
          <ChangeDialog
            change={dialog}
            allowed={allowed(dialog.kind)}
            canPreflight={ops[operation.PREFLIGHT] === true}
            onClose={close}
            onRefresh={reload}
          />
        ))}
    </Card>
  );
}
