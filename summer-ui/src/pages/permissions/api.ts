import axios from 'axios';
import { apiRequest } from '@/utils/apiRequest';
export type Group = {
  groupId: string;
  parentGroupId: string | null;
  name: string;
  sortOrder: number;
  version: number;
};
export type Permission = {
  permissionId: string;
  code: string;
  name: string;
  description: string | null;
  type: string;
  groupId: string;
  accessMode: string;
  status: string;
  version: number;
  dataScope?: DataScopeDetail;
};
export type Page<T> = { items: T[]; total: number; page: number; size: number };
export type Failure = { status: number; code?: number; message: string; recoveryAction?: string; requestId?: string };
export async function call<T>(
  base: string,
  path: string,
  method = 'GET',
  data?: unknown,
  version?: number,
  key?: string
): Promise<T> {
  return apiRequest<T>(() => axios.request({
      url: base + path,
      method: method as 'GET',
      data,
      headers: {
        ...(key ? { 'Idempotency-Key': key } : {}),
        ...(version === undefined ? {} : { 'If-Match': `"${version}"` }),
      },
    }));
}

export type PermissionDomain = { kind: 'PLATFORM' | 'ENTERPRISE'; id: string };
export type PermissionAssociationProps = {
  domain: PermissionDomain;
  permissionId: string;
  version: number;
  onSaved: () => void;
  onDirtyChange?: (value: boolean) => void;
  onBusyChange?: (value: boolean) => void;
  disabled?: boolean;
};
export type DataScopeDetail = {
  interfacePermissionIds: string[];
  scopePreset:
    | 'SELF'
    | 'TENANT_ALL'
    | 'DEPARTMENT'
    | 'DEPARTMENT_AND_DESCENDANTS'
    | 'SPECIFIED_DEPARTMENTS'
    | 'PLATFORM_ALL_DEPARTMENTS'
    | 'PLATFORM_PRIMARY_SUBTREE'
    | 'PLATFORM_SPECIFIED_SUBTREES';
  departmentIds?: string[];
};
