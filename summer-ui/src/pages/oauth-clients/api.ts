import axios from 'axios';
import { SummerApiError } from '../customer/api';
import { readEnvelope, readFailure } from '../customer/contract.mjs';
import type { Group, Permission } from '../permissions/api';

export type OAuthClient = {
  clientId: string;
  clientName: string;
  authenticationMethods: string[];
  grantTypes: string[];
  redirectUris: string[];
  postLogoutRedirectUris: string[];
  scopes: string[];
  status: string;
  version: number;
  builtIn?: boolean;
  hasSecret?: boolean;
  applicationId?: string;
  accessType?: 'USER_LOGIN' | 'SERVICE' | 'LEGACY';
};

export type ApplicationProfile = {
  applicationId: string;
  name: string;
  description: string;
  serviceUrl?: string | null;
  servicePath?: string | null;
  proxyProtocol?: 'HTTP_2' | 'HTTP_1_1' | null;
  inAppLoginUrl?: string | null;
  owner?: string | null;
  iconUrl?: string | null;
  version: number;
};

type OAuthClientWriteResult = {
  clientId: string;
  status: string;
  clientSecret?: string;
};

export type ApplicationProfileWriteResult = {
  applicationId: string;
  version: number;
  clientId?: string;
  clientSecret?: string;
};

function requestId(headers: unknown): string {
  if (!headers || typeof headers !== 'object') return '';
  const value = headers as {
    [key: string]: unknown;
    get?: (name: string) => unknown;
  };
  return String(value['x-request-id'] || value.get?.('x-request-id') || '');
}

async function request<T>(
  call: () => Promise<{ data: unknown; status: number; headers: unknown }>
): Promise<T> {
  try {
    const response = await call();
    const value = readEnvelope(response.data, response.status);
    return value as T;
  } catch (error) {
    if (error instanceof SummerApiError) throw error;
    if (axios.isAxiosError(error)) {
      const status = error.response?.status || 0;
      const failure = readFailure(
        error.response?.data,
        status,
        requestId(error.response?.headers)
      );
      throw new SummerApiError({
        ...failure,
        message: failure.message || `HTTP ${status || 'network'}`,
      });
    }
    throw error;
  }
}

export async function listApplicationConnections() {
  const data = await request<{
    items: OAuthClient[];
    applications?: ApplicationProfile[];
  }>(() => axios.get('/api/security/oauth-clients'));
  return { clients: data.items, applications: data.applications || [] };
}

export function saveApplicationProfile(
  body: FormData,
  application: ApplicationProfile | undefined,
  enterpriseId: string
) {
  if (application) {
    return request<ApplicationProfileWriteResult>(() =>
      axios.patch(
        `/api/security/applications/${encodeURIComponent(
          application.applicationId
        )}`,
        body
      )
    );
  }
  return request<ApplicationProfileWriteResult>(() =>
    axios.post('/api/security/applications', body, {
      headers: { 'X-Enterprise-Id': enterpriseId },
    })
  );
}

export function deleteApplicationProfile(application: ApplicationProfile) {
  return request(() =>
    axios.delete(
      `/api/security/applications/${encodeURIComponent(
        application.applicationId
      )}`,
      { params: { version: application.version } }
    )
  );
}

function applicationPath(application: ApplicationProfile) {
  return `/api/security/applications/${encodeURIComponent(
    application.applicationId
  )}`;
}

export function readApplicationCredentials(application: ApplicationProfile) {
  return request<{ clientId?: string; clientSecret?: string }>(() =>
    axios.post(`${applicationPath(application)}/credentials`)
  );
}

export function rotateApplicationCredentials(application: ApplicationProfile) {
  return request<OAuthClientWriteResult>(() =>
    axios.post(
      `${applicationPath(application)}/credentials/rotate`,
      undefined,
      {
        params: { version: application.version },
      }
    )
  );
}

export type SecuritySettings = {
  ipAllowlist: string[];
  redirectUris: string[];
  inAppLoginUrls: string[];
};

export type ApplicationPermissions = {
  version: number;
  permissionIds: string[];
  choices: Permission[];
  groups: Group[];
  assignablePermissionIds: string[];
  legacyProfileAccess: boolean;
};

export function readApplicationSecurity(application: ApplicationProfile) {
  return request<SecuritySettings & { version: number }>(() =>
    axios.get(`${applicationPath(application)}/security`)
  );
}

export function saveApplicationSecurity(
  application: ApplicationProfile,
  version: number,
  settings: { [Key in keyof SecuritySettings]: string }
) {
  return request(() =>
    axios.put(`${applicationPath(application)}/security`, {
      ...settings,
      version,
    })
  );
}

export function readApplicationPermissions(application: ApplicationProfile) {
  return request<ApplicationPermissions>(() =>
    axios.get(`${applicationPath(application)}/permissions`)
  );
}

export function saveApplicationPermissions(
  application: ApplicationProfile,
  version: number,
  permissionIds: string[]
) {
  return request(() =>
    axios.put(`${applicationPath(application)}/permissions`, {
      version,
      permissionIds: permissionIds.join('\n'),
    })
  );
}

export async function setOAuthClientStatus(
  clientId: string,
  status: string,
  version: number
) {
  return request<{ clientId: string; status: string }>(() =>
    axios.patch(`/api/security/oauth-clients/${encodeURIComponent(clientId)}`, {
      status,
      version,
    })
  );
}
