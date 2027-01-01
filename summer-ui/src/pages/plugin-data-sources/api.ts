import axios from 'axios';
import { apiRequest } from '@/utils/apiRequest';
import { useInterfaceOperations } from '@/auth/useInterfaceOperations';
import { mutationHeaders } from '../plugins/api';

export type Binding = {
  pluginId: string;
  mode: 'TABLE_PREFIX' | 'SCHEMA';
  tablePrefix?: string;
  schema?: string;
  sourceBean: string;
  initialize: boolean;
  migrationBean?: string;
};
export type SourceRow = {
  binding: Binding;
  revision: number;
  removed: boolean;
  updatedBy: string;
  updatedAt: string;
};
export type SourcePage = {
  items: SourceRow[];
  sources: string[];
  defaultSource?: string;
  locked: string[];
  pluginIds: string[];
};

export function useSourceActions() {
  const { actions, pending: checking } = useInterfaceOperations({ kind: 'PLATFORM' }, [
    'plugins.sources.list',
    'plugins.sources.save',
    'plugins.sources.check',
    'plugins.sources.remove',
  ]);
  return {
    checking,
    list: actions['plugins.sources.list'] === true,
    save: actions['plugins.sources.save'] === true,
    check: actions['plugins.sources.check'] === true,
    remove: actions['plugins.sources.remove'] === true,
  };
}

const url = '/api/v1/platform/plugins/data-sources';
export const listSources = () => apiRequest<SourcePage>(() => axios.get(url));
export const checkSource = (input: Binding) =>
  apiRequest<{ product: string }>(() => axios.post(url + ':check', input));
export const saveSource = (input: Binding, revision: number, key: string) =>
  apiRequest<SourceRow>(() =>
    axios.put(url, input, mutationHeaders(revision, key))
  );
export const removeSource = (row: SourceRow, key: string) =>
  apiRequest<SourceRow>(() =>
    axios.delete(url, {
      ...mutationHeaders(row.revision, key),
      params: { pluginId: row.binding.pluginId },
    })
  );
