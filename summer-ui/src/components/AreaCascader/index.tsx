import React, { useEffect, useRef, useState } from 'react';
import { Alert, Cascader } from '@arco-design/web-react';
import axios from 'axios';
import { readEnvelope } from '@/pages/customer/contract.mjs';

type Area = { id: string; name: string };
type Option = { value: string; label: string; isLeaf: boolean };
type Messages = {
  placeholder: string;
  loading: string;
  empty: string;
  failed: string;
};
const defaultMessages: Messages = {
  placeholder: '请选择省 / 市 / 区县',
  loading: '正在加载区划…',
  empty: '暂无下级区划',
  failed: '区划加载失败，请重新展开重试',
};

export default function AreaCascader({
  endpoint,
  value,
  onChange,
  id = 'enterprise-info-area',
  label = '省市区',
  required = true,
  clearable = false,
  disabled = false,
  messages = defaultMessages,
}: {
  endpoint: string;
  value: string[];
  onChange: (names: string[]) => void;
  id?: string;
  label?: string;
  required?: boolean;
  clearable?: boolean;
  disabled?: boolean;
  messages?: Messages;
}) {
  const [roots, setRoots] = useState<Option[]>([]);
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(false);
  const [selection, setSelection] =
    useState<{ names: string[]; ids: string[] }>();
  const requests = useRef(new Map<string, Promise<Option[]>>());
  const [abort] = useState(() => new AbortController());
  useEffect(() => () => abort.abort(), [abort]);

  function load(path: string[]): Promise<Option[]> {
    const key = JSON.stringify(path);
    const pending = requests.current.get(key);
    if (pending) return pending;
    const level = path.length + 1;
    setError('');
    const request = axios
      .get(endpoint, {
        params: { level, parentId: path[path.length - 1] },
        signal: abort.signal,
      })
      .then((response) => {
        const areas = readEnvelope(response.data, response.status) as Area[];
        return areas.map((area) => ({
          value: area.id,
          label: area.name,
          isLeaf: level === 3,
        }));
      })
      .catch((e) => {
        requests.current.delete(key);
        if (!abort.signal.aborted) setError(messages.failed);
        throw e;
      });
    requests.current.set(key, request);
    return request;
  }

  async function open(visible: boolean) {
    if (!visible || roots.length || loading) return;
    setLoading(true);
    try {
      const provinces = await load([]);
      if (!abort.signal.aborted) setRoots(provinces);
    } catch {
      /* load displays the retry message. */
    } finally {
      if (!abort.signal.aborted) setLoading(false);
    }
  }

  return (
    <>
      <Cascader
        id={id}
        aria-label={label}
        placeholder={messages.placeholder}
        aria-required={required}
        disabled={disabled}
        allowClear={clearable}
        value={
          selection && selection.names.join(' / ') === value.join(' / ')
            ? selection.ids
            : value
        }
        renderFormat={() => value.join(' / ')}
        options={roots}
        loadMore={load}
        onVisibleChange={open}
        notFoundContent={loading ? messages.loading : messages.empty}
        onChange={(path, options: Option[]) => {
          if (clearable && !path?.length) {
            setSelection(undefined);
            onChange([]);
            return;
          }
          if (path.length !== 3) return;
          const names = options.map((option) => option.label);
          setSelection({ names, ids: path as string[] });
          onChange(names);
        }}
      />
      {error && <Alert type="error" content={error} />}
    </>
  );
}
