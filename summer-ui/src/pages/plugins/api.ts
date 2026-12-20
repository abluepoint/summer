import axios from 'axios';
import { apiRequest as request } from '@/utils/apiRequest';

export type PluginStatus = 'REGISTERED' | 'ENABLED' | 'DISABLED' | 'INCOMPATIBLE';
export type PluginMenu = { menuId: string; path: string; titleKey: string; capabilityCode: string };
export type PluginConfiguration = { key: string; type: string; required: boolean; publicValue: boolean; configured?: boolean; value?: unknown; status?: string };
export type Plugin = { source: 'OSGI'; pluginId: string; displayName: string; version: string; artifactDigest: string; status: PluginStatus; trusted: boolean; diagnostic: string; revision: number; capabilities: string[]; menus: PluginMenu[]; configuration: PluginConfiguration[]; apiBasePath: string; dataResources: string[] };
export type PluginPage = { items: Plugin[]; revision: number };
export type PluginDiagnostic = { pluginId: string; version: string; trusted: boolean; compatible: boolean; status: PluginStatus; diagnostic: string; problems: string[] };
export type PluginApiError = { status: number; code: number | undefined; message: string; requestId: string };

const platform = '/api/v1/platform/plugins';
const enterprise = (enterpriseId: string) => `/api/v1/enterprises/${encodeURIComponent(enterpriseId)}/plugins`;
function mutationHeaders(revision: number) {
  const key = Array.from(crypto.getRandomValues(new Uint8Array(16)), (v) => v.toString(16).padStart(2, '0')).join('');
  return { headers: { 'If-Match': `"${revision}"`, 'Idempotency-Key': `plugin-${key}` } };
}

export const listPlugins = () => request<PluginPage>(() => axios.get(platform));
export const registerPlugin = (payload: { pluginId: string; version: string; artifactDigest: string }) => request<Plugin>(() => axios.post(platform, payload, mutationHeaders(0)));
export const enablePlugin = (pluginId: string, revision: number) => request<Plugin>(() => axios.post(`${platform}/${encodeURIComponent(pluginId)}:enable`, null, mutationHeaders(revision)));
export const disablePlugin = (pluginId: string, revision: number) => request<Plugin>(() => axios.post(`${platform}/${encodeURIComponent(pluginId)}:disable`, null, mutationHeaders(revision)));
export const upgradePlugin = (pluginId: string, revision: number, payload: { version: string; artifactDigest: string }) => request<Plugin>(() => axios.post(`${platform}/${encodeURIComponent(pluginId)}:upgrade`, payload, mutationHeaders(revision)));
export const getPluginDiagnostic = (pluginId: string) => request<PluginDiagnostic>(() => axios.get(`${platform}/${encodeURIComponent(pluginId)}/diagnostic`));
export const listEnterprisePlugins = (enterpriseId: string) => request<PluginPage>(() => axios.get(enterprise(enterpriseId)));
