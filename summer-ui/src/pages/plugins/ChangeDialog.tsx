import React, { useEffect, useRef, useState } from 'react';
import { Button, Message } from '@arco-design/web-react';
import { ReturnCode } from '@/utils/returnCodes';
import {
  ApprovedRelease,
  Plugin,
  PluginAction,
  PluginApiError,
  PluginPackage,
  SchemaPreflight,
  preflightPlugin,
  registerPlugin,
  enablePlugin,
  disablePlugin,
  upgradePlugin,
  uninstallPlugin,
  mutationKey,
} from './api';
import PackageUpload from './PackageUpload';
import { Failure, Field, PluginDialog } from './shared';
import { usePluginText } from './locale';
import styles from './style.module.less';

export type Change =
  | { kind: 'REGISTER'; uploadMaxBytes: number }
  | { kind: 'SWITCH'; plugin: Plugin; releases: ApprovedRelease[] }
  | { kind: 'ENABLE' | 'DISABLE' | 'UNINSTALL'; plugin: Plugin };

function apply(
  change: Change,
  release:
    | Pick<ApprovedRelease, 'pluginId' | 'version' | 'artifactDigest'>
    | undefined,
  key: string,
  planDigest?: string
) {
  if (change.kind === 'REGISTER') {
    const { pluginId, version, artifactDigest } = release;
    return registerPlugin({ pluginId, version, artifactDigest }, key);
  }
  const { pluginId, revision } = change.plugin;
  switch (change.kind) {
    case 'ENABLE':
      return enablePlugin(pluginId, revision, key);
    case 'DISABLE':
      return disablePlugin(pluginId, revision, key);
    case 'UNINSTALL':
      return uninstallPlugin(pluginId, revision, key);
    case 'SWITCH': {
      const { version, artifactDigest } = release;
      return upgradePlugin(
        pluginId,
        revision,
        { version, artifactDigest, ...(planDigest ? { planDigest } : {}) },
        key
      );
    }
  }
}

export default function ChangeDialog({
  change,
  onClose,
  onRefresh,
  allowed,
  canPreflight,
}: {
  change: Change;
  onClose: () => void;
  onRefresh: () => void;
  allowed: boolean;
  canPreflight: boolean;
}) {
  const t = usePluginText();
  const plugin = 'plugin' in change ? change.plugin : undefined;
  const versions = change.kind === 'SWITCH' ? change.releases : [];
  const [digest, setDigest] = useState('');
  const [upload, setUpload] = useState<PluginPackage>();
  const release =
    versions.find((item) => item.artifactDigest === digest) || versions[0];
  const inspect = release?.change === 'UPGRADE' && !!plugin?.dataResources?.length;
  const [preview, setPreview] = useState<{ digest: string; data: SchemaPreflight }>();
  const plan = preview?.digest === release?.artifactDigest && preview?.data.revision === plugin?.revision
    ? preview?.data : undefined;
  const target =
    change.kind === 'REGISTER'
      ? upload?.artifactDigest &&
        !upload.installedVersion &&
        upload.database?.mode !== 'UNBOUND'
        ? {
            pluginId: upload.pluginId,
            version: upload.version,
            artifactDigest: upload.artifactDigest,
          }
        : undefined
      : release;
  const canSubmit =
    allowed && (!['REGISTER', 'SWITCH'].includes(change.kind) || !!target) &&
    (!inspect || !canPreflight || (!!plan?.planDigest && !plan.problem));
  const action: PluginAction =
    change.kind === 'SWITCH'
      ? release?.change === 'ROLLBACK'
        ? 'ROLLBACK'
        : 'UPGRADE'
      : change.kind;
  const [error, setError] = useState<PluginApiError>();
  const [busy, setBusy] = useState(false);
  const mounted = useRef(true);
  const sending = useRef(false);
  const key = useRef<string>();
  useEffect(() => {
    setPreview(undefined);
    if (!inspect || !allowed || !canPreflight) return;
    const controller = new AbortController();
    preflightPlugin(plugin.pluginId, plugin.revision, release, controller.signal)
      .then(data => {
        if (!controller.signal.aborted) setPreview({ digest: release.artifactDigest, data });
      })
      .catch(failure => {
        if (!controller.signal.aborted) setError(failure);
      });
    return () => controller.abort();
  }, [plugin, release, inspect, allowed, canPreflight]);
  useEffect(
    () => () => {
      mounted.current = false;
    },
    []
  );

  const resetRequest = () => {
    key.current = undefined;
    setError(undefined);
  };
  const confirm = async () => {
    if (sending.current || !canSubmit) return;
    sending.current = true;
    setBusy(true);
    setError(undefined);
    try {
      // An explicit retry of this exact request reuses its receipt after a lost response.
      key.current ||= mutationKey();
      await apply(change, target, key.current, plan?.planDigest);
      if (!mounted.current) return;
      Message.success(t[action + 'Done']);
      onRefresh();
    } catch (failure) {
      if (mounted.current) {
        setBusy(false);
        setError(failure);
        sending.current = false;
      }
    }
  };
  const destructive = action === 'UNINSTALL' || action === 'DISABLE';
  const title =
    change.kind === 'REGISTER'
      ? t.install
      : change.kind === 'SWITCH'
      ? t.switchVersion
      : t[action];
  const stale =
    error?.code === ReturnCode.SUMMER_CONFLICT || error?.status === 403;
  return (
    <PluginDialog
      title={title}
      busy={busy}
      onClose={onClose}
      wide={action === 'REGISTER'}
    >
      {plugin && (
        <dl>
          <Field label={t.name}>
            {plugin.displayName && plugin.displayName !== plugin.pluginId
              ? plugin.displayName + ' · ' + plugin.pluginId
              : plugin.pluginId}
          </Field>
          <Field label={t.currentVersion}>{plugin.version}</Field>
        </dl>
      )}
      {change.kind === 'REGISTER' && (
        <PackageUpload
          maxBytes={change.uploadMaxBytes}
          busy={busy}
          value={upload}
          onChange={(next) => {
            resetRequest();
            setUpload(next);
          }}
        />
      )}
      {release && (
        <>
          <div className={styles.choice}>
            <label htmlFor="plugin-version">{t.selectVersion}</label>
            <select
              id="plugin-version"
              value={release.artifactDigest}
              onChange={(e) => {
                resetRequest();
                setPreview(undefined);
                setDigest(e.target.value);
              }}
              disabled={busy}
            >
              {versions.map((item) => (
                <option key={item.artifactDigest} value={item.artifactDigest}>
                  {item.version}
                  {change.kind === 'SWITCH' ? ' · ' + t[item.change] : ''}
                </option>
              ))}
            </select>
          </div>
          <dl>
            <Field label={t.publisher}>{release.publisher}</Field>
            <Field label={t.mainBundle}>
              {release.symbolicName}
              {release.bundleCount
                ? ' · ' + release.bundleCount + ' ' + t.bundles
                : ''}
            </Field>
            <Field label={t.digest}>
              <code>{release.artifactDigest}</code>
            </Field>
          </dl>
        </>
      )}
      {inspect && (
        <section aria-label={t.schemaCheck}>
          <h2>{t.schemaCheck}</h2>
          {!canPreflight && <p>{t.schemaGrant}</p>}
          {canPreflight && !plan && !error && <p role="status">{t.checkingSchema}</p>}
          {canPreflight && plan && (
            <>
              <p>{t[plan.mode]} · {t.bindingRevision} {plan.bindingRevision}</p>
              {plan.tables.map(table => <div key={table}><code>{table}</code></div>)}
              {plan.steps.map(step => (
                <div key={step.table + '.' + step.column + '.' + step.kind}>
                  {{ ADD_COLUMN: t.addColumn, ASSIGN_OWNERSHIP: t.ownership,
                    CREATE_JOURNAL: t.createJournal, BACKFILL: t.backfill }[step.kind] || step.kind} ·{' '}
                  <code>{step.table}{step.column && '.' + step.column}</code>
                  {step.kind !== 'CREATE_JOURNAL' && <> · {step.kind === 'ADD_COLUMN' ? step.type : step.rows}</>}
                </div>
              ))}
              {plan.problem ? (
                <p role="alert">{plan.problem === 'VERIFY_ONLY' ? t.verifyOnly :
                  plan.problem === 'OWNERSHIP_REQUIRED' ? t.ownershipRequired : t.incompatibleSchema} ({plan.problem})</p>
              ) : <p className={styles.hint}>{plan.steps.length ? t.schemaWarning : t.noSchemaChange}</p>}
            </>
          )}
        </section>
      )}
      {action !== 'REGISTER' && (
        <p className={styles.hint}>{t[action + 'Hint']}</p>
      )}
      <Failure error={error} />
      <footer>
        <Button disabled={busy} onClick={onClose}>
          {t.cancel}
        </Button>
        {stale ? (
          <Button type="primary" onClick={onRefresh}>
            {t.refresh}
          </Button>
        ) : (
          <Button
            type="primary"
            status={destructive ? 'danger' : 'default'}
            loading={busy}
            disabled={!canSubmit}
            onClick={confirm}
          >
            {t[action]}
          </Button>
        )}
      </footer>
    </PluginDialog>
  );
}
