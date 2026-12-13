import { useContext, useEffect, useState } from 'react';
import { GlobalContext } from '@/context';
import { call } from '../permissions/api';

type Item = { value: string; label: string; enabled: boolean };
type Options = Record<string, Item[]>;
let pending: Promise<Options> | undefined;
const listeners = new Set<(next: Options) => void>();

function refresh() {
  if (pending) return;
  pending = call<Options>('/api/v1/profile', '/business-options');
  pending
    .then((next) => listeners.forEach((listener) => listener(next)))
    .catch(() => {
      // Keep the last snapshot during a transient error or a rolling upgrade.
    })
    .finally(() => {
      pending = undefined;
    });
}

export function useBusinessDictionary<T extends string>(
  code: string,
  defaults: Record<T, string>
) {
  const { lang } = useContext(GlobalContext);
  const [data, setData] = useState<Options>();
  useEffect(() => {
    listeners.add(setData);
    if (listeners.size === 1) {
      window.addEventListener('focus', refresh);
      window.addEventListener('summer:dictionary-version', refresh);
    }
    refresh();
    return () => {
      listeners.delete(setData);
      if (!listeners.size) {
        window.removeEventListener('focus', refresh);
        window.removeEventListener('summer:dictionary-version', refresh);
      }
    };
  }, []);

  const labels = { ...defaults };
  const items = data?.[code];
  const values: T[] = [];
  if (Array.isArray(items)) {
    for (const item of items) {
      const value = item.value.toUpperCase() as T;
      // Dictionary editors can rename and reorder choices, never extend a protocol enum.
      if (!Object.prototype.hasOwnProperty.call(defaults, value)) continue;
      if (lang !== 'en-US') labels[value] = item.label;
      if (item.enabled) values.push(value);
    }
  } else {
    values.push(...(Object.keys(defaults) as T[]));
  }
  const options = values.map((value) => ({ value, label: labels[value] }));
  return { labels, options };
}
