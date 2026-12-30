import React, {
  useCallback,
  useEffect,
  useLayoutEffect,
  useRef,
  useState,
} from 'react';
import { Alert } from '@arco-design/web-react';
import { ReturnCode } from '@/utils/returnCodes';
import { PluginApiError } from './api';
import { usePluginText } from './locale';
import styles from './style.module.less';

export function usePluginRead<T>(read: () => Promise<T>) {
  const generation = useRef(0);
  const [value, setValue] = useState<T>();
  const [error, setError] = useState<PluginApiError>();
  const [loading, setLoading] = useState(true);

  const refresh = useCallback(async () => {
    const current = ++generation.current;
    setLoading(true);
    setError(undefined);
    try {
      const next = await read();
      if (current === generation.current) setValue(next);
    } catch (failure) {
      if (current !== generation.current) return;
      setValue(undefined);
      setError(failure);
    } finally {
      if (current === generation.current) setLoading(false);
    }
  }, [read]);

  useEffect(() => {
    const requests = generation;
    setValue(undefined);
    refresh();
    return () => {
      requests.current++;
    };
  }, [refresh]);
  return { value, error, loading, refresh };
}

export function Failure({
  error,
  retry,
}: {
  error?: PluginApiError;
  retry?: React.ReactNode;
}) {
  const t = usePluginText();
  if (!error) return null;
  let text = error.message || t.error;
  if (error.status === 403) text = t.denied;
  if (error.code === ReturnCode.SAMPLE_PLUGIN_INCOMPATIBLE) text = t.badVersion;
  if (error.code === ReturnCode.SAMPLE_PLUGIN_UNTRUSTED) text = t.packageMismatch;
  if (error.code === ReturnCode.SUMMER_CONFLICT) text = t.stale;
  return (
    <div role="alert">
      <Alert
        type="error"
        content={text + (error.requestId ? ' · ' + error.requestId : '')}
        action={retry}
      />
    </div>
  );
}

type DialogElement = HTMLDialogElement & { showModal(): void; close(): void };
export function PluginDialog({
  title,
  onClose,
  busy = false,
  children,
  wide = false,
}: React.PropsWithChildren<{
  title: string;
  onClose: () => void;
  busy?: boolean;
  wide?: boolean;
}>) {
  const dialog = useRef<DialogElement>(null);
  useLayoutEffect(() => {
    const node = dialog.current;
    const cancel = (event: Event) => {
      event.preventDefault();
      if (!busy) onClose();
    };
    node.addEventListener('cancel', cancel);
    return () => node.removeEventListener('cancel', cancel);
  }, [busy, onClose]);
  useLayoutEffect(() => {
    const node = dialog.current;
    node.showModal();
    return () => node.close();
  }, []);
  return (
    <dialog
      ref={dialog}
      className={[styles.dialog, wide && styles.largeDialog]
        .filter(Boolean)
        .join(' ')}
      aria-label={title}
      aria-busy={busy}
    >
      <h1>{title}</h1>
      {children}
    </dialog>
  );
}

export function Field({
  label,
  children,
  full,
}: React.PropsWithChildren<{ label: string; full?: boolean }>) {
  return (
    <div
      className={styles.field}
      style={full ? { gridColumn: '1 / -1' } : undefined}
    >
      <dt>{label}</dt>
      <dd>{children || '—'}</dd>
    </div>
  );
}
