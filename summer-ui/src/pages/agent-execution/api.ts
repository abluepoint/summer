import axios from 'axios';
import { readEnvelope, readFailure } from '@/pages/customer/contract.mjs';

export async function api<T>(
  url: string,
  method: 'get' | 'post' | 'put' | 'delete' = 'get',
  data?: unknown,
  signal?: AbortSignal
): Promise<T> {
  try {
    const response = await axios.request({ url, method, data, signal });
    return readEnvelope(response.data, response.status);
  } catch (error) {
    if (!axios.isAxiosError(error)) throw error;
    throw readFailure(
      error.response?.data,
      error.response?.status || 0,
      String(error.response?.headers?.['x-request-id'] || '')
    );
  }
}
