import axios from 'axios';
import { apiRequest as request } from '@/utils/apiRequest';

export type PluginStatus =
  | 'REGISTERED'
  | 'ENABLED'
  | 'DISABLED'
  | 'INCOMPATIBLE';
export type PluginMenu = {
  menuId: string;
  path: string;
  titleKey: string;
  capabilityCode: string;
};
export type PluginConfiguration = {
  key: string;
  type: string;
  required: boolean;
  publicValue: boolean;
  configured?: boolean;
  value?: unknown;
  status?: string;
};
type Release = { version: string; artifactDigest: string };
export type SchemaPreflight = {
  version: string;
  revision: number;
  bindingRevision: number;
  mode: 'TABLE_PREFIX' | 'SCHEMA';
  tables: string[];
  steps: { kind: string; table: string; column: string; type: string; rows: number }[];
  problem?: string;
  planDigest?: string;
};
export type ApprovedRelease = Release & {
  pluginId: string;
  publisher: string;
  change: 'REGISTER' | 'CURRENT' | 'UPGRADE' | 'ROLLBACK';
  symbolicName: string;
  bundleCount: number;
};
type Bundle = { symbolicName: string; version: string; sharedFeature?: string };
export type ReleaseInfo = {
  publisher: string;
  domain: 'PLATFORM' | 'TENANT';
  featureName: string;
  mainBundle: Bundle;
  dependencies: Bundle[];
  spiRange: string;
  uiSdkRange?: string;
  menuCount: number;
  endpointCount: number;
  dataResources?: string[];
};
export type Plugin = Release & {
  source: 'OSGI';
  pluginId: string;
  displayName: string;
  status: PluginStatus;
  trusted: boolean;
  diagnostic: string;
  revision: number;
  capabilities: string[];
  menus: PluginMenu[];
  configuration: PluginConfiguration[];
  apiBasePath: string;
  dataResources: string[];
};
export type PluginCatalog = {
  runtimeStatus: 'READY' | 'DISABLED' | 'UNAVAILABLE';
  uploadMaxBytes?: number;
  approved: ApprovedRelease[];
  pendingCleanup: string[];
  unavailable: string[];
  releases: Record<string, ReleaseInfo>;
};
export type PluginPage = {
  items: Plugin[];
  revision: number;
  catalog?: PluginCatalog;
};
export type PluginDatabase = {
  mode: 'TABLE_PREFIX' | 'SCHEMA' | 'UNBOUND';
  resources: {
    id: string;
    read: string[];
    write: string[];
    scope?: { owner: string; department: string } | null;
  }[];
};
export type PluginDiagnostic = {
  database?: PluginDatabase;
  businessAudit?: {
    status: 'READY' | 'PENDING' | 'UNAVAILABLE';
    committed: number | null;
    pending: number | null;
  };
  configurationReads?: {
    operation: string;
    dictionaries: string[];
    parameters: string[];
  }[];
  pluginId: string;
  version: string;
  trusted: boolean;
  compatible: boolean;
  status: PluginStatus;
  diagnostic: string;
  problems: string[];
  revision: number;
  domain: 'PLATFORM' | 'TENANT';
  publisher: string;
  menus: string[];
  endpoints: { method: string; path: string }[];
  installId: string;
  registeredBy: string;
  createdAt: string;
  updatedAt: string;
  bundle?: {
    id: number;
    state: string;
    name?: string;
    vendor?: string;
    description?: string;
  };
};
export type PluginPackage = {
  database?: PluginDatabase;
  configurationReads?: PluginDiagnostic['configurationReads'];
  pluginId: string;
  displayName: string;
  version: string;
  domain: PluginDiagnostic['domain'];
  symbolicName: string;
  bundleName?: string;
  vendor?: string;
  description?: string;
  spiRange: string;
  uiSdkRange?: string;
  sha256: string;
  publisher?: string;
  artifactDigest?: string;
  installedVersion?: string;
  menus: { menuId: string; title: string; clientCode: string }[];
  endpoints: PluginDiagnostic['endpoints'];
};
export type PluginAction =
  | 'REGISTER'
  | 'ENABLE'
  | 'DISABLE'
  | 'UPGRADE'
  | 'ROLLBACK'
  | 'UNINSTALL';
export type PluginHistory = {
  items: {
    pluginId: string;
    displayName: string;
    artifactDigest: string;
    action: PluginAction;
    actor: string;
    version: string;
    revision: number;
    status: PluginStatus | 'UNINSTALLED';
    createdAt: string;
    requestId: string;
  }[];
  total: number;
  releases: Record<string, ReleaseInfo>;
};
export type PluginApiError = {
  status: number;
  code?: number;
  message: string;
  requestId?: string;
};

const platform = '/api/v1/platform/plugins';
const pluginPath = (id: string) => `${platform}/${encodeURIComponent(id)}`;
const enterprise = (id: string) =>
  `/api/v1/enterprises/${encodeURIComponent(id)}/plugins`;

export function mutationKey() {
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  return (
    'plugin-' +
    Array.from(bytes, (v) => v.toString(16).padStart(2, '0')).join('')
  );
}

export function mutationHeaders(revision: number, key = mutationKey()) {
  return { headers: { 'If-Match': `"${revision}"`, 'Idempotency-Key': key } };
}

export const listPlugins = () => request<PluginPage>(() => axios.get(platform));
export const listEnterprisePlugins = (id: string) =>
  request<PluginPage>(() => axios.get(enterprise(id)));
export const getPluginDiagnostic = (id: string) =>
  request<PluginDiagnostic>(() => axios.get(pluginPath(id) + '/diagnostic'));
export const retryPluginAudit = (id: string, revision: number) =>
  request<PluginDiagnostic['businessAudit']>(() =>
    axios.post(pluginPath(id) + ':retry-audit', null, { headers: { 'If-Match': `"${revision}"` } })
  );
export const getPluginHistory = (
  page: number,
  size: number,
  pluginId?: string
) =>
  request<PluginHistory>(() =>
    axios.get(platform + '/operations', { params: { page, size, pluginId } })
  );
export function inspectPluginPackage(file: File, signal: AbortSignal) {
  const data = new FormData();
  data.append('file', file);
  return request<PluginPackage>(() =>
    axios.post(platform + '/package', data, { signal })
  );
}
export const registerPlugin = (
  payload: Release & { pluginId: string },
  key?: string
) =>
  request<Plugin>(() => axios.post(platform, payload, mutationHeaders(0, key)));
export const enablePlugin = (id: string, revision: number, key?: string) =>
  request<Plugin>(() =>
    axios.post(pluginPath(id) + ':enable', null, mutationHeaders(revision, key))
  );
export const disablePlugin = (id: string, revision: number, key?: string) =>
  request<Plugin>(() =>
    axios.post(
      pluginPath(id) + ':disable',
      null,
      mutationHeaders(revision, key)
    )
  );
export const preflightPlugin = (id: string, revision: number, release: Release, signal: AbortSignal) =>
  request<SchemaPreflight>(() =>
    axios.post(pluginPath(id) + ':preflight', {
      version: release.version,
      artifactDigest: release.artifactDigest,
    }, { signal, headers: { 'If-Match': `"${revision}"` } })
  );
export const upgradePlugin = (
  id: string,
  revision: number,
  payload: Release & { planDigest?: string },
  key?: string
) =>
  request<Plugin>(() =>
    axios.post(
      pluginPath(id) + ':upgrade',
      payload,
      mutationHeaders(revision, key)
    )
  );
export const uninstallPlugin = (id: string, revision: number, key?: string) =>
  request<Omit<Plugin, 'status'> & { status: 'UNINSTALLED' }>(() =>
    axios.post(
      pluginPath(id) + ':uninstall',
      null,
      mutationHeaders(revision, key)
    )
  );
