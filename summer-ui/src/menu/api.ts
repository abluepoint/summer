import axios from 'axios';
import { apiRequest as request } from '@/utils/apiRequest';
import { MenuGroup, MenuManifestItem } from './manifest';
import { menuClientCode, businessMenuClientCode } from './client';
import {
  managedUserPages,
  managementNavigation,
  withPlatformEntries,
} from './managementNavigation';

export type PluginPage = {
  domain: 'TENANT' | 'PLATFORM';
  pluginId: string;
  installId: string;
  revision: number;
  pageId: string;
  moduleDigest: string;
  styleDigest?: string;
  endpoints: Record<string, {
    method: 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE';
    path: string;
    idempotent?: boolean;
    fileAction?: 'UPLOAD' | 'LINK' | 'LIST' | 'DOWNLOAD' | 'DELETE';
  }>;
};
export type VisibleMenuItem = MenuManifestItem & {
  group?: MenuGroup | null;
  pluginPage?: PluginPage;
  enabled: boolean;
  navOnly?: boolean;
  pageEligible?: boolean;
  actions: string[];
  version: number;
};
export type MenuManifest = {
  manifestVersion: number;
  groups?: MenuGroup[];
  clientOptions?: { value: string; label: string; enabled: boolean }[];
  engineMode?: 'LEGACY' | 'MANAGED';
  items: VisibleMenuItem[];
};

const navigationClients = {
  clientCode: menuClientCode,
  ...(businessMenuClientCode ? { businessClientCode: businessMenuClientCode } : {}),
};


export function syncMenuManifest(manifest: {
  manifestVersion: number;
  items: MenuManifestItem[];
}) {
  return request<MenuManifest>(() =>
    axios.put('/api/v1/platform/menu-manifest', manifest, {
      expectedAccessProbe: true,
      headers: {
        'Idempotency-Key': `ui-menu-manifest-${manifest.manifestVersion}`,
      },
    })
  );
}

export async function getVisibleMenuManifest(tenantId: string) {
  const base = `/api/v1/enterprises/${encodeURIComponent(tenantId)}`;
  const current = await request<MenuManifest>(() =>
    axios.get(`${base}/authorization/navigation`, {
      timeout: 10000,
      params: navigationClients,
    })
  );
  if (current.engineMode === 'MANAGED') {
    // Independent platform qualification never derives from tenant membership.
    // A denied/unavailable platform read leaves tenant navigation usable.
    const platform = await getManagedMenuManifest().catch(() => null);
    return {
      ...current,
      items: withPlatformEntries(
        managementNavigation(current.items, 'TENANT', menuClientCode, businessMenuClientCode),
        platform?.items || []
      ),
    };
  }
  if (current.engineMode !== 'LEGACY')
    throw new Error('Unknown navigation authorization mode');
  // Only an explicit authoritative LEGACY response permits this bounded compatibility read.
  const legacy = await request<MenuManifest>(() =>
    axios.get(`${base}/menu-manifest`, { timeout: 10000 })
  );
  const platform = await getManagedMenuManifest().catch(() => null);
  return {
    ...legacy,
    items: withPlatformEntries(
      managementNavigation(
        legacy.items.filter(
          (item) => !managedUserPages.has(item.menuId) &&
            item.menuId !== 'user-management'
        ),
        'TENANT',
        menuClientCode,
        businessMenuClientCode
      ),
      platform?.items || [],
      managedUserPages
    ),
    engineMode: 'LEGACY' as const,
  };
}

/** The platform shell has its own explicit domain, distinct from enterprise ID platform. */
export async function getManagedMenuManifest(
  tenantId?: string
): Promise<MenuManifest> {
  if (tenantId) return getVisibleMenuManifest(tenantId);
  const current = await request<MenuManifest>(() =>
    axios.get('/api/v1/platform/authorization/navigation', {
      timeout: 10000,
      params: navigationClients,
      expectedAccessProbe: true,
    })
  );
  if (current.engineMode === 'LEGACY') return { ...current, items: [] };
  if (current.engineMode !== 'MANAGED')
    throw new Error('Unknown navigation authorization mode');
  return {
    ...current,
    items: managementNavigation(current.items, 'PLATFORM', menuClientCode, businessMenuClientCode),
  };
}
