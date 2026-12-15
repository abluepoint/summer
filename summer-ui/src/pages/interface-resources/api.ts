import axios from 'axios';
import { apiRequest } from '@/utils/apiRequest';

export type LogConfig = {
  resourceId: string;
  action: string | null;
  table: string | null;
  field: string | null;
  version: number;
};
export type InterfaceResource = {
  logConfig?: LogConfig | null;
  serviceCode?: string;
  serviceName?: string;
  revision?: number;
  lastSyncedAt?: string | null;
  httpMethod: string;
  normalizedPath: string;
  handler: string;
  module: string;
  resourceType: 'BUSINESS' | 'PROTOCOL' | 'INFRASTRUCTURE' | 'STATIC';
  sensitiveLevel: 'NORMAL' | 'SENSITIVE' | 'CRITICAL';
  configurable: boolean;
  contextId: string;
  source: string;
  conditions: Record<string, string[]>;
  configurationPolicy: string;
};
export type DiscoveryIssue = {
  contextId: string;
  source: string;
  code: string;
  detail: string;
};
export type InterfaceResourceCatalog = {
  items: InterfaceResource[];
  revision: number;
  complete: boolean;
  issues: DiscoveryIssue[];
};
export type InterfaceResourcePage = InterfaceResourceCatalog & {
  serviceNames?: string[];
  services?: { value: string; label: string; enabled: boolean }[];
  policies?: string[];
  total: number;
  page: number;
  size: number;
};
export type CatalogRevision = {
  revision: number;
  fingerprint: string;
  resourceCount: number;
  createdAt: string;
};
export type CatalogHistory = {
  items: CatalogRevision[];
  total: number;
  page: number;
  size: number;
};
export type CatalogDifference = {
  from: number;
  to: number;
  added: InterfaceResource[];
  removed: InterfaceResource[];
  changed: {
    before: InterfaceResource;
    after: InterfaceResource;
    kind: 'CHANGED' | 'REPLACED';
  }[];
};
export class InterfaceResourceApiError extends Error {
  constructor(
    public status: number,
    public code: number | undefined,
    message: string,
    public requestId: string
  ) {
    super(message || `HTTP ${status || 'network'}`);
    this.name = 'InterfaceResourceApiError';
  }
}
const root = '/api/v1/platform/interface-resources';
async function request<T>(
  path: string,
  params?: Record<string, number | boolean | string>,
  body?:
    | { serviceCode: string }
    | { resourceId: string; action: string; version: number }
): Promise<T> {
  return apiRequest<T>(
    () => !body
      ? axios.get(root + path, { params })
      : 'serviceCode' in body
      ? axios.post(root + path, body)
      : axios.put(root + path, body),
    (failure) => new InterfaceResourceApiError(
      failure.status, failure.code, failure.message, failure.requestId
    )
  );
}
export type CatalogFilters = {
  path?: string;
  policy?: string;
  serviceCode?: string;
  serviceName?: string;
};
export const updateLogAction = (config: LogConfig, action: string) =>
  request<{ saved: boolean }>('/log-action', undefined, {
    resourceId: config.resourceId,
    action,
    version: config.version,
  });
export const refreshInterfaceService = (serviceCode: string) =>
  request<{ serviceCode: string; serviceName: string; revision: number }>(
    '/refresh',
    undefined,
    {
      serviceCode,
    }
  );
export const listInterfaceResources = (
  page = 0,
  size = 10,
  options: CatalogFilters & {
    revision?: number;
    refresh?: boolean;
    directory?: boolean;
  } = {}
) => request<InterfaceResourcePage>('', { page, size, ...options });
export const listInterfaceResourceHistory = (page = 0, size = 20) =>
  request<CatalogHistory>('/history', { page, size });
export const getInterfaceResourceRevision = (
  revision: number,
  page = 0,
  size = 10
) => request<InterfaceResourcePage>(`/history/${revision}`, { page, size });
export const compareInterfaceResourceRevisions = (from: number, to: number) =>
  request<CatalogDifference>('/diff', { from, to });
