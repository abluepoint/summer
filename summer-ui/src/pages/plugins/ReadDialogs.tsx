import React, { useCallback, useState } from 'react';
import { Alert, Button, Spin } from '@arco-design/web-react';
import {
  getPluginDiagnostic,
  getPluginHistory,
  retryPluginAudit,
  PluginApiError,
  Plugin,
  PluginStatus,
  ReleaseInfo,
} from './api';
import { usePluginText } from './locale';
import { Field, Failure, PluginDialog, usePluginRead } from './shared';
import { PluginResources, ReleaseFields } from './ReleaseFields';
import styles from './style.module.less';

export function DiagnosticDialog({
  plugin,
  canRetry,
  release,
  labels,
  onClose,
  onRefresh,
}: {
  plugin: Plugin;
  canRetry: boolean;
  release?: ReleaseInfo;
  labels: Record<PluginStatus, string>;
  onClose: () => void;
  onRefresh: () => void;
}) {
  const t = usePluginText();
  const read = useCallback(
    () => getPluginDiagnostic(plugin.pluginId),
    [plugin.pluginId]
  );
  const { value, error, loading, refresh } = usePluginRead(read);
  const [retrying, setRetrying] = useState(false);
  const [deliveryError, setDeliveryError] = useState<PluginApiError>();
  const retry = async () => {
    if (retrying || !canRetry) return;
    setRetrying(true);
    setDeliveryError(undefined);
    try {
      await retryPluginAudit(plugin.pluginId, value.revision);
      refresh();
    } catch (failure) {
      setDeliveryError(failure);
    } finally {
      setRetrying(false);
    }
  };
  const stale =
    value &&
    (value.revision !== plugin.revision || value.version !== plugin.version);
  const messages = {
    'Previous feature still draining or unloading': t.cleanup,
    'Plugin is not ready on this node': t.notReady,
    'Installed package missing or incompatible with Spring MVC': t.unsupportedPackage,
    'Incompatible plugin release': t.incompatible,
    'OSGi runtime unavailable': t.notReady,
    'Feature verified': t.verified,
    'Feature verified, waiting for enable': t.verifiedDisabled,
    'Plugin disabled': t.disabled,
    'Feature ready on this node': t.nodeReady,
  };
  return (
    <PluginDialog title={t.details} onClose={onClose} busy={retrying} wide>
      {loading && <Spin />}
      <Failure
        error={error}
        retry={<Button onClick={refresh}>{t.retry}</Button>}
      />
      {stale && <Alert type="warning" content={t.stale} />}
      {value && !stale && (
        <div
          className={styles.detailBody}
          tabIndex={0}
          role="region"
          aria-label={t.details}
        >
          {value.problems.length ? (
            <Alert
              type="warning"
              content={value.problems.map((p) => messages[p] || p).join(' · ')}
            />
          ) : (
            <Alert type="success" content={t.healthy} />
          )}
          <h2>{t.properties}</h2>
          <dl className={styles.properties}>
            <Field label={t.name}>{plugin.displayName}</Field>
            <Field label={t.id}>{value.pluginId}</Field>
            {release ? (
              <ReleaseFields info={release} />
            ) : (
              <>
                <Field label={t.publisher}>{value.publisher}</Field>
                <Field label={t.version}>{value.version}</Field>
                <Field label={t.domain}>
                  {value.domain === 'PLATFORM' ? t.platform : t.tenant}
                </Field>
              </>
            )}
            <Field label={t.bundleState}>
              {value.bundle?.state || t.inactive}
            </Field>
            {value.bundle && <Field label="Bundle ID">{value.bundle.id}</Field>}
            {value.bundle?.name && (
              <Field label={t.bundleName}>{value.bundle.name}</Field>
            )}
            {value.bundle?.vendor && (
              <Field label={t.bundleVendor}>{value.bundle.vendor}</Field>
            )}
            {value.bundle?.description && (
              <Field label={t.description} full>
                {value.bundle.description}
              </Field>
            )}
          </dl>
          <h2>{t.installation}</h2>
          <dl className={styles.properties}>
            <Field label={t.status}>{labels[plugin.compatible ? value.status : 'INCOMPATIBLE']}</Field>
            <Field label={t.revision}>{value.revision}</Field>
            <Field label={t.registeredBy}>{value.registeredBy}</Field>
            <Field label={t.created}>
              {value.createdAt && new Date(value.createdAt).toLocaleString()}
            </Field>
            <Field label={t.updated}>
              {value.updatedAt && new Date(value.updatedAt).toLocaleString()}
            </Field>
            <Field label={t.installId} full>
              <code>{value.installId || '—'}</code>
            </Field>
            <Field label={t.digest} full>
              <code>{plugin.artifactDigest}</code>
            </Field>
            <Field label={t.check} full>
              {value.diagnostic
                ?.split(' · ')
                .map(
                  (text) =>
                    messages[text] ||
                    text.replace(/^(\d+) Bundle\(s\)$/, '$1 ' + t.bundles)
                )
                .join(' · ')}
            </Field>
          </dl>
          {value.businessAudit && (
            <>
              <h2>{t.businessAudit}</h2>
              {value.businessAudit.status === 'UNAVAILABLE' ? (
                <Alert type="warning" content={t.journalUnavailable} />
              ) : (
                <dl className={styles.properties}>
                  <Field label={t.receipts}>{String(value.businessAudit.committed)}</Field>
                  <Field label={t.pendingAudit}>{String(value.businessAudit.pending)}</Field>
                </dl>
              )}
              {canRetry && value.businessAudit.status === 'PENDING' && (
                <Button loading={retrying} onClick={retry}>{t.deliverAudit}</Button>
              )}
              <Failure error={deliveryError} />
            </>
          )}
          <PluginResources
            database={value.database}
            taskTypes={value.taskTypes}
            details={value.details}
            configurationReads={value.configurationReads}
            menus={value.menus}
            endpoints={value.endpoints}
            domain={value.domain}
          />
        </div>
      )}
      <footer>
        <Button disabled={retrying} onClick={onClose}>{t.close}</Button>
        {stale && (
          <Button type="primary" onClick={onRefresh}>
            {t.refresh}
          </Button>
        )}
      </footer>
    </PluginDialog>
  );
}

const size = 10;
export function HistoryDialog({
  onClose,
  labels,
}: {
  onClose: () => void;
  labels: Record<PluginStatus, string>;
}) {
  const t = usePluginText();
  const [draft, setDraft] = useState('');
  const [expanded, setExpanded] = useState<string>();
  const [{ pluginId, page }, setQuery] = useState({ pluginId: '', page: 0 });
  const read = useCallback(
    () => getPluginHistory(page, size, pluginId || undefined),
    [page, pluginId]
  );
  const { value, loading, refresh, error } = usePluginRead(read);
  const pages = Math.ceil((value?.total || 0) / size);

  return (
    <PluginDialog title={t.history} onClose={onClose} wide>
      <form
        className={styles.historySearch}
        onSubmit={(event) => {
          event.preventDefault();
          if (pluginId === draft.trim() && page === 0) refresh();
          else setQuery({ pluginId: draft.trim(), page: 0 });
        }}
      >
        <label htmlFor="plugin-history-id">{t.id}</label>
        <input
          id="plugin-history-id"
          value={draft}
          onChange={(event) => setDraft(event.target.value)}
          maxLength={120}
          type="search"
          placeholder={t.filterHistory}
        />
        <Button htmlType="submit">{t.query}</Button>
        {pluginId && (
          <Button
            type="text"
            onClick={() => {
              setDraft('');
              setQuery({ pluginId: '', page: 0 });
            }}
          >
            {t.reset}
          </Button>
        )}
      </form>
      <Failure
        error={error}
        retry={<Button onClick={refresh}>{t.retry}</Button>}
      />
      {loading && <Spin />}
      {value &&
        !loading &&
        (value.items.length ? (
          <div
            className={styles.tableWrap}
            role="region"
            aria-label={t.history}
            tabIndex={0}
          >
            <table className={styles.history} aria-label={t.history}>
              <thead>
                <tr>
                  <th scope="col">{t.name}</th>
                  <th scope="col">{t.actions}</th>
                  <th scope="col">{t.actor}</th>
                  <th scope="col">{t.time}</th>
                </tr>
              </thead>
              <tbody>
                {value.items.map((item) => {
                  const id = item.pluginId + '-' + item.revision;
                  const release = value.releases?.[item.artifactDigest];
                  const open = expanded === id;
                  return (
                    <React.Fragment key={id}>
                      <tr>
                        <th scope="row">
                          {item.pluginId}
                          <small>
                            {item.version} · {t.revision} {item.revision}
                          </small>
                        </th>
                        <td data-label={t.actions}>
                          {t[item.action] || item.action}
                        </td>
                        <td data-label={t.actor}>{item.actor}</td>
                        <td data-label={t.time}>
                          <div>
                            <time dateTime={item.createdAt}>
                              {new Date(item.createdAt).toLocaleString()}
                            </time>
                            <button
                              type="button"
                              className={styles.expand}
                              aria-label={
                                t.releaseDetails +
                                ' · ' +
                                item.pluginId +
                                ' · ' +
                                t.revision +
                                ' ' +
                                item.revision
                              }
                              aria-expanded={open}
                              aria-controls={
                                open ? 'plugin-release-' + id : undefined
                              }
                              onClick={() => setExpanded(open ? undefined : id)}
                            >
                              {t.releaseDetails}
                            </button>
                          </div>
                        </td>
                      </tr>
                      {open && (
                        <tr
                          className={styles.expanded}
                          id={'plugin-release-' + id}
                        >
                          <td colSpan={4}>
                            <dl className={styles.properties}>
                              <Field label={t.name}>
                                {item.displayName || item.pluginId}
                              </Field>
                              <Field label={t.status}>
                                {item.status === 'UNINSTALLED'
                                  ? t.uninstalled
                                  : labels[item.status]}
                              </Field>
                              {release && (
                                <>
                                  <ReleaseFields info={release} />
                                  <Field label={t.menus}>
                                    {String(release.menuCount)}
                                  </Field>
                                  <Field label={t.endpoints}>
                                    {String(release.endpointCount)}
                                  </Field>
                                </>
                              )}
                              {item.artifactDigest && (
                                <Field label={t.digest} full>
                                  <code>{item.artifactDigest}</code>
                                </Field>
                              )}
                              <Field label={t.requestId} full>
                                <code>{item.requestId}</code>
                              </Field>
                            </dl>
                          </td>
                        </tr>
                      )}
                    </React.Fragment>
                  );
                })}
              </tbody>
            </table>
          </div>
        ) : (
          <p className={styles.empty}>{t.noHistory}</p>
        ))}
      <footer>
        {pages > 1 && (
          <>
            <Button
              size="small"
              disabled={!page}
              onClick={() => setQuery({ pluginId, page: page - 1 })}
            >
              {t.previous}
            </Button>
            <span aria-live="polite">
              {page + 1} / {pages}
            </span>
            <Button
              size="small"
              disabled={page + 1 >= pages}
              onClick={() => setQuery({ pluginId, page: page + 1 })}
            >
              {t.next}
            </Button>
          </>
        )}
        <Button onClick={onClose}>{t.close}</Button>
      </footer>
    </PluginDialog>
  );
}
