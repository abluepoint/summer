import React, { useEffect, useRef, useState } from 'react';
import { Alert, Button, Spin, Tag } from '@arco-design/web-react';
import { IconUpload } from '@arco-design/web-react/icon';
import { inspectPluginPackage, PluginApiError, PluginPackage } from './api';
import { Failure, Field } from './shared';
import ConfigureSource from '../plugin-data-sources/ConfigureSource';
import { PluginResources } from './ReleaseFields';
import { usePluginText } from './locale';
import styles from './style.module.less';

export default function PackageUpload({
  maxBytes,
  value,
  busy,
  onChange,
}: {
  maxBytes: number;
  value?: PluginPackage;
  busy: boolean;
  onChange: (preview?: PluginPackage) => void;
}) {
  const t = usePluginText();
  const input = useRef<HTMLInputElement>(null);
  const pending = useRef<AbortController>();
  const [file, setFile] = useState<File>();
  const [error, setError] = useState<PluginApiError>();
  const [loading, setLoading] = useState(false);
  const hint = t.fileHint.replace('{size}', String(maxBytes / 1048576));
  useEffect(() => () => pending.current?.abort(), []);

  async function inspect(next?: File) {
    if (busy) return;
    pending.current?.abort();
    onChange(undefined);
    setFile(next);
    setError(undefined);
    setLoading(false);
    if (
      !next ||
      !next.size ||
      !/\.jar$/i.test(next.name) ||
      next.size > maxBytes
    ) {
      setError({ status: 400, message: next?.size === 0 ? t.emptyFile : hint });
      return;
    }
    const controller = new AbortController();
    pending.current = controller;
    setLoading(true);
    try {
      const preview = await inspectPluginPackage(next, controller.signal);
      if (!controller.signal.aborted) onChange(preview);
    } catch (failure) {
      if (!controller.signal.aborted) {
        setError(
          failure.status === 400
            ? { ...failure, message: t.invalidPackage }
            : failure
        );
      }
    } finally {
      if (!controller.signal.aborted) setLoading(false);
    }
  }

  return (
    <div className={styles.detailBody}>
      <input
        ref={input}
        type="file"
        accept=".jar"
        aria-label={t.upload}
        hidden
        disabled={busy}
        onChange={(event) => {
          const next = event.target.files?.[0];
          event.target.value = '';
          if (next) inspect(next);
        }}
      />
      <button
        type="button"
        className={styles.upload}
        disabled={busy}
        onClick={() => input.current.click()}
        onDragOver={(event) => event.preventDefault()}
        onDrop={(event) => {
          event.preventDefault();
          const files = event.dataTransfer.files;
          inspect(files.length === 1 ? files[0] : undefined);
        }}
      >
        {loading ? <Spin size={16} /> : <IconUpload />}
        <span>{file?.name || t.upload}</span>
        {file && <span>{t.replaceFile}</span>}
        {!file && !error && <small>{hint}</small>}
      </button>
      {loading && (
        <p role="status" className={styles.hint}>
          {t.inspecting}
        </p>
      )}
      <Failure
        error={error}
        retry={
          file &&
          error &&
          (!error.status || error.status >= 500) && (
            <Button onClick={() => inspect(file)}>{t.retry}</Button>
          )
        }
      />
      {value && <PackageDetails info={value} />}
      {value?.database?.mode === 'UNBOUND' && !value.installedVersion && (
        <ConfigureSource
          key={value.pluginId}
          pluginId={value.pluginId}
          onRefresh={() => inspect(file)}
        />
      )}
    </div>
  );
}

function PackageDetails({ info }: { info: PluginPackage }) {
  const t = usePluginText();
  const approved = !!info.artifactDigest;
  return (
    <>
      <div className={styles.packageTitle} role="status">
        <strong>{info.displayName}</strong>
        <span>{info.version}</span>
        <Tag color={approved ? 'green' : 'orange'}>
          {approved ? t.approved : t.revoked}
        </Tag>
      </div>
      {!approved ? (
        <Alert type="warning" content={t.notApproved} />
      ) : info.installedVersion ? (
        <Alert
          type="warning"
          content={t.alreadyInstalled.replace(
            '{version}',
            info.installedVersion
          )}
        />
      ) : null}
      <dl className={styles.properties}>
        <Field label={t.id}>{info.pluginId}</Field>
        <Field label={t.domain}>
          {info.domain === 'PLATFORM' ? t.platform : t.tenant}
        </Field>
        <Field label={t.symbolicName}>{info.symbolicName}</Field>
        <Field label={t.publisher}>{info.publisher}</Field>
        {info.bundleName && (
          <Field label={t.bundleName}>{info.bundleName}</Field>
        )}
        {info.vendor && <Field label={t.bundleVendor}>{info.vendor}</Field>}
        {info.description && (
          <Field label={t.description} full>
            {info.description}
          </Field>
        )}
      </dl>
      <details className={styles.packageDigests}>
        <summary>{t.compatibility}</summary>
        <dl className={styles.properties}>
          <Field label={t.spiRange}>{info.spiRange}</Field>
          <Field label={t.sdkRange}>{info.uiSdkRange}</Field>
          <Field label="JAR SHA-256" full>
            <code>{info.sha256}</code>
          </Field>
          {approved && (
            <Field label={t.digest} full>
              <code>{info.artifactDigest}</code>
            </Field>
          )}
        </dl>
      </details>
      <PluginResources
        database={info.database}
        configurationReads={info.configurationReads}
        menus={info.menus}
        endpoints={info.endpoints}
        domain={info.domain}
      />
    </>
  );
}
