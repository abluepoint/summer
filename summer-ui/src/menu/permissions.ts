import { MenuManifest } from './api';
import { UserPermission } from '@/utils/authentication';

/** A manifest write failure must not prevent an ordinary user reading their own grants. */
export async function loadMenuPermissions(
  sync: () => Promise<unknown>,
  read: () => Promise<MenuManifest>,
  onVisible?: (
    items: MenuManifest['items'],
    mode?: MenuManifest['engineMode']
  ) => void
): Promise<UserPermission | undefined> {
  try {
    await sync();
  } catch {
    // Only a platform administrator can publish the frontend manifest.
  }
  try {
    const visible = await read();
    onVisible?.(visible.items, visible.engineMode);
    if (visible.engineMode === 'MANAGED') return {};
    const permissions: UserPermission = {};
    visible.items.forEach((item) => {
      if (item.navOnly || item.pageEligible === false) return;
      const actions = item.actions || [];
      if (!actions.length) return;
      permissions[item.menuId] = actions;
      if (item.capabilityCode) {
        const separator = item.capabilityCode.lastIndexOf('.');
        const resource =
          separator > 0
            ? item.capabilityCode.slice(0, separator)
            : item.capabilityCode;
        permissions[resource] = Array.from(
          new Set([...(permissions[resource] || []), ...actions])
        );
      }
    });
    return permissions;
  } catch (error) {
    // An unavailable navigation service has supplied no new authorization decision.
    const status = error?.status;
    if (status === 0 || status === 408 || status === 421 || status === 429 || (status >= 500 && status < 600))
      return undefined;
    onVisible?.([]);
    return {};
  }
}
