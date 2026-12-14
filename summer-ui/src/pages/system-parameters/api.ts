import axios from 'axios';
import { readEnvelope, readFailure } from '../customer/contract.mjs';

export type Parameter = {
  id: string; key: string; type: 'STRING' | 'INTEGER' | 'DECIMAL' | 'BOOLEAN'; value: unknown;
  pattern?: string;
  description?: string; status: 'ACTIVE' | 'INACTIVE'; version?: number;
  revision?: number; state?: 'DRAFT' | 'PUBLISHED' | 'ROLLED_BACK' | 'INACTIVE';
};
export type ParameterSummary = Pick<Parameter, 'id' | 'key' | 'type' | 'status' | 'description'>;
export type ParameterPage = { items: Array<Parameter | ParameterSummary>; page: number; size: number; totalElements: number; totalPages: number; projection: 'summary' | 'detail' };
export type ParameterEvent = {
  eventId: string; parameterKey: string; eventType: string; version: number; requestId?: string;
  status: 'PENDING' | 'PUBLISHED' | 'DEAD_LETTER'; attempts: number; nextAttemptAt: string;
  lastError?: string; createdAt: string; updatedAt: string;
  event: { eventId: string; parameterKey: string; eventType: string; version: number; requestId?: string };
};
export type ParameterEventPage = { items: ParameterEvent[]; totalElements: number };
export type ParameterVersion = { revision: number; state: 'DRAFT' | 'PUBLISHED' | 'ROLLED_BACK' | 'INACTIVE'; parameterKey: string; baseVersion: number; principal: string; createdAt: string; value: unknown; status: 'ACTIVE' | 'INACTIVE'; currentVersion: number };
export type ParameterVersionPage = { items: ParameterVersion[]; currentVersion: number; currentState: ParameterVersion['state'] };
export type ParameterListQuery = {
  page: number; size: number; key?: string; keyword?: string; type?: Parameter['type']; status?: Parameter['status'];
  sort: 'key' | 'type' | 'status' | 'createdAt' | 'updatedAt' | 'version';
  direction: 'asc' | 'desc'; projection: 'summary' | 'detail';
};

export type ParameterViolation = { field: string; message: string };
export class ParameterApiError extends Error {
  status: number; code: number | undefined; requestId: string; violations: ParameterViolation[];
  constructor(status: number, code: number | undefined, message: string, requestId: string,
              violations: unknown[] = [], public readonly recoveryAction = 'NONE') {
    super(message); this.name = 'ParameterApiError'; this.status = status; this.code = code; this.requestId = requestId;
    this.violations = violations.flatMap((violation) => {
      if (!violation || typeof violation !== 'object') return [];
      const { field, message: detail } = violation as Record<string, unknown>;
      return typeof field === 'string' && typeof detail === 'string' ? [{ field, message: detail }] : [];
    });
  }
}

async function request<T>(call: () => Promise<{ data: unknown; status: number }>): Promise<T> {
  try { const response = await call(); return readEnvelope(response.data, response.status) as T; }
  catch (error) {
    if (!axios.isAxiosError(error)) throw error;
    const status = error.response?.status || 0;
    const failure = readFailure(error.response?.data, status, String(error.response?.headers?.['x-request-id'] || ''));
    throw new ParameterApiError(failure.status, failure.code, failure.message, failure.requestId, failure.violations, failure.recoveryAction);
  }
}

const parameterRoot = '/api/v1/platform/system-parameters';
const eventRoot = '/api/v1/platform/system-parameter-events';

export const listParameters = (params: ParameterListQuery) =>
  request<ParameterPage>(() => axios.get(parameterRoot, { params }));
export const createParameter = (payload: Record<string, unknown>) =>
  request<Parameter>(() => axios.post(parameterRoot, payload));
export const updateParameter = (key: string, payload: Record<string, unknown>) =>
  request<Parameter>(() => axios.patch(`${parameterRoot}/${encodeURIComponent(key)}`, payload));
export const setParameterStatus = (key: string, status: 'ACTIVE' | 'INACTIVE') =>
  request<Parameter>(() => axios.post(`${parameterRoot}/${encodeURIComponent(key)}/${status === 'ACTIVE' ? 'enable' : 'disable'}`));
export const listParameterEvents = (key?: string) =>
  request<ParameterEventPage>(() => axios.get(eventRoot, { params: key ? { key } : undefined }));
export const retryParameterEvent = (eventId: string) =>
  request<ParameterEvent>(() => axios.post(`${eventRoot}/${encodeURIComponent(eventId)}/retry`));
export const listParameterVersions = (key: string) =>
  request<ParameterVersionPage>(() => axios.get(`${parameterRoot}/${encodeURIComponent(key)}/versions`));
export const saveParameterDraft = (key: string, payload: Record<string, unknown>) =>
  request<Parameter>(() => axios.post(`${parameterRoot}/${encodeURIComponent(key)}/draft`, payload));
export const publishParameterVersion = (key: string, payload: Record<string, unknown>) =>
  request<Parameter>(() => axios.post(`${parameterRoot}/${encodeURIComponent(key)}/publish`, payload));
export const rollbackParameterVersion = (key: string, payload: Record<string, unknown>) =>
  request<Parameter>(() => axios.post(`${parameterRoot}/${encodeURIComponent(key)}/rollback`, payload));
export const deactivateParameterVersion = (key: string, payload: Record<string, unknown>) =>
  request<Parameter>(() => axios.post(`${parameterRoot}/${encodeURIComponent(key)}/deactivate`, payload));
