import React, { useEffect, useRef, useState } from 'react';
import { Button, Message } from '@arco-design/web-react';
import { ReturnCode } from '@/utils/returnCodes';
import {
  Plugin,
  PluginApiError,
  PluginPackage,
  registerPlugin,
  enablePlugin,
  disablePlugin,
  uninstallPlugin,
  mutationKey,
} from './api';
import PackageUpload from './PackageUpload';
import { Failure, Field, PluginDialog } from './shared';
import { usePluginText } from './locale';
import styles from './style.module.less';

export type Change =
  | { kind: 'REGISTER'; uploadMaxBytes: number }
  | { kind: 'ENABLE' | 'DISABLE' | 'UNINSTALL'; plugin: Plugin };

function apply(change: Change, upload: PluginPackage | undefined, key: string) {
  if (change.kind === 'REGISTER') {
    if (!upload) throw new Error('Missing package preview');
    const { pluginId, version, artifactDigest } = upload;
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
  }
}

export default function ChangeDialog({
  change,
  onClose,
  onRefresh,
  allowed,
}: {
  change: Change;
  onClose: () => void;
  onRefresh: () => void;
  allowed: boolean;
}) {
  const t = usePluginText();
  const plugin = 'plugin' in change ? change.plugin : undefined;
  const [upload, setUpload] = useState<PluginPackage>();
  const action = change.kind;
  const canSubmit =
    allowed &&
    (action !== 'REGISTER' ||
      (!!upload?.artifactDigest &&
        !upload.installedVersion &&
        upload.database?.mode !== 'UNBOUND'));
  const [error, setError] = useState<PluginApiError>();
  const [busy, setBusy] = useState(false);
  const mounted = useRef(true);
  const sending = useRef(false);
  const key = useRef<string>();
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
      await apply(change, upload, key.current);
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
  const title = action === 'REGISTER' ? t.install : t[action];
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
      {(action !== 'REGISTER' || canSubmit) && (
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
