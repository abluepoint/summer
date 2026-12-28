import { useEffect, useState } from 'react';
import { api } from './api';
import type { ModelOption } from './ModelPicker';

export type ModelCatalog = {
  options: ModelOption[];
  defaultModel?: string;
  defaultEffort?: string;
};

// The session index contains Codex's catalog. A native bridge has its own
// model identifiers, including per-provider keys and model-specific levels.
export default function useNativeModels(base: string, runtimeId?: string) {
  const [attempt, retry] = useState(0);
  const [result, setResult] = useState<{
    url: string;
    attempt: number;
    catalog?: ModelCatalog;
  }>();
  const url =
    runtimeId &&
    base + '/runtimes/' + encodeURIComponent(runtimeId) + '/models';
  useEffect(() => {
    if (!url) {
      setResult(undefined);
      return;
    }
    const controller = new AbortController();
    let timer: ReturnType<typeof setTimeout>;
    async function load(background = false) {
      try {
        const catalog = await api<ModelCatalog>(
          url,
          'get',
          undefined,
          controller.signal
        );
        if (controller.signal.aborted) return;
        if (!background || catalog?.options?.length)
          setResult({ url, attempt, catalog });
        // A newly started ACP host can initially report just its configured
        // default. Recheck once after the short default-only cache expires.
        if (
          !background &&
          catalog?.options?.length === 1 &&
          !catalog.options[0].efforts?.length
        ) {
          timer = setTimeout(() => load(true), 3500);
        }
      } catch {
        if (!background && !controller.signal.aborted)
          setResult({ url, attempt });
      }
    }
    void load();
    return () => {
      clearTimeout(timer);
      controller.abort();
    };
  }, [url, attempt]);
  const current = result && result.url === url && result.attempt === attempt;
  return {
    catalog: current ? result.catalog : undefined,
    loading: !!url && !current,
    reload: () => retry((value) => value + 1),
  };
}
