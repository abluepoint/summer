import { requestEnvelope } from './apiResponse.mjs';

export type ApiFailure = {
  status: number;
  code?: number;
  message: string;
  requestId: string;
  timestamp: string;
  recoveryAction: 'NONE' | 'CORRECT_INPUT' | 'RELOGIN' | 'CONTACT_ADMIN' | 'REFRESH' | 'RETRY_LATER';
  violations: { field: string; message: string }[];
};

export type ApiCall = () => Promise<{ data: unknown; status: number }>;

export function apiRequest<T>(
  call: ApiCall,
  adapt?: (failure: ApiFailure) => unknown
): Promise<T> {
  return requestEnvelope(call, adapt);
}
