import axios from 'axios';
import { apiRequest } from '@/utils/apiRequest';

export async function api<T>(
  url: string,
  method: 'get' | 'post' | 'put' | 'delete' = 'get',
  data?: unknown,
  signal?: AbortSignal
): Promise<T> {
  return apiRequest<T>(() => axios.request({ url, method, data, signal }));
}
