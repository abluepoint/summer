import axios from 'axios';
import { readEnvelope, readFailure } from './contract.mjs';

export type Customer = {
  username: string;
  email: string;
  displayName: string;
  active: boolean;
};

export type CustomerPage = {
  items: Customer[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  projection: string;
};

export type CustomerApiFailure = {
  status: number;
  code: number | undefined;
  message: string;
  violations: unknown[];
  requestId: string;
  timestamp: string;
  recoveryAction?: string;
};

export class SummerApiError extends Error implements CustomerApiFailure {
  status: number;
  code: number | undefined;
  violations: unknown[];
  requestId: string;
  timestamp: string;
  recoveryAction?: string;

  constructor(failure: CustomerApiFailure) {
    super(failure.message || `HTTP ${failure.status || 'network'}`);
    this.name = 'SummerApiError';
    Object.assign(this, failure);
  }
}

async function businessData<T>(
  request: () => Promise<{ data: unknown; status: number }>
): Promise<T> {
  try {
    const response = await request();
    return readEnvelope(response.data, response.status) as T;
  } catch (error) {
    if (axios.isAxiosError(error)) {
      const status = error.response?.status || 0;
      const requestId = String(error.response?.headers?.['x-request-id'] || '');
      throw new SummerApiError(
        readFailure(error.response?.data, status, requestId)
      );
    }
    if (error && typeof error === 'object' && 'status' in error)
      throw new SummerApiError(error as CustomerApiFailure);
    throw error;
  }
}

function getBusinessData<T>(url: string, params?: Record<string, unknown>) {
  return businessData<T>(() => axios.get(url, { params }));
}

export function listCustomers(state: {
  page: number;
  size: number;
  active: string;
  sort: string;
  direction: string;
}) {
  return getBusinessData<CustomerPage>('/api/customers', {
    page: state.page,
    size: state.size,
    ...(state.active ? { active: state.active } : {}),
    sort: state.sort,
    direction: state.direction,
    projection: 'detail',
  });
}

export function getCustomer(username: string) {
  return getBusinessData<Customer>(
    `/api/customers/${encodeURIComponent(username)}`
  );
}

export async function deleteCustomer(username: string): Promise<void> {
  try {
    // DELETE is a raw 204 response, outside the business success envelope.
    const response = await axios.delete(
      `/api/customers/${encodeURIComponent(username)}`
    );
    if (response.status !== 204) throw new Error('Unexpected delete response');
  } catch (error) {
    if (axios.isAxiosError(error)) {
      throw new SummerApiError(
        readFailure(
          error.response?.data,
          error.response?.status || 0,
          String(error.response?.headers?.['x-request-id'] || '')
        )
      );
    }
    throw error;
  }
}

export function createCustomer(payload: {
  username: string;
  email: string;
  displayName: string;
}) {
  return businessData<Customer>(() => axios.post('/api/customers', payload));
}

export function updateCustomer(
  username: string,
  payload: Partial<Pick<Customer, 'email' | 'displayName' | 'active'>>
) {
  return businessData<Customer>(() =>
    axios.patch(`/api/customers/${encodeURIComponent(username)}`, payload)
  );
}
