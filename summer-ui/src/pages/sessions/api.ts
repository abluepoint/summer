import axios from 'axios';
import { CustomerApiFailure, SummerApiError } from '../customer/api';
import { apiRequest, ApiCall } from '@/utils/apiRequest';

export type SessionItem = {
  sessionRef: string;
  principal: string;
  clientId: string;
  status: 'ACTIVE' | 'REVOKED';
  createdAt: string;
  lastSeenAt: string;
  expiresAt: string;
  current: boolean;
  device?: { browser: string | null; operatingSystem: string | null } | null;
};

export type SessionPage = { availability: 'AVAILABLE' | 'UNAVAILABLE'; items: SessionItem[] };

export class SessionApiError extends SummerApiError {
  constructor(failure: CustomerApiFailure) {
    super(failure);
    this.name = 'SessionApiError';
  }
}

function request<T>(call: ApiCall): Promise<T> {
  return apiRequest<T>(call, (failure) => new SessionApiError(failure));
}

export function listSessions(principal?: string) {
  return request<SessionPage>(() => axios.get('/api/v1/sessions', principal ? { params: { principal } } : undefined));
}

export function revokeSession(sessionRef: string) {
  return request<{ sessionRef: string; status: string; jwtStatus: string }>(() => axios.delete(`/api/v1/sessions/${encodeURIComponent(sessionRef)}`));
}
