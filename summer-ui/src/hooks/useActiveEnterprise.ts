import { useCallback, useEffect, useRef, useState } from 'react';
import { unstable_batchedUpdates } from 'react-dom';
import { Modal } from '@arco-design/web-react';
import { User } from 'oidc-client-ts';
import useLocale from '@/utils/useLocale';
import { getAuthenticatedUser, oidcManager } from '@/auth/oidc';

export type CustomerType = 'PERSONAL' | 'ENTERPRISE' | 'FAMILY';
type Choice = { value: string; label: string; customerType?: CustomerType };

function customerChoices(claims: Record<string, unknown>) {
  const options: Choice[] = [];
  const customers = claims.customer_tenants;
  if (Array.isArray(customers)) {
    for (const customer of customers) {
      // Only pre-split tokens used the same value for both IDs.
      const id = customer?.tenantId ?? customer?.customerId;
      const type = customer?.customerType;
      if (typeof id !== 'string' || !id.trim() ||
          (type !== 'PERSONAL' && type !== 'ENTERPRISE' && type !== 'FAMILY') ||
          options.some((option) => option.value === id ||
            (type === 'PERSONAL' && option.customerType === 'PERSONAL'))) continue;
      const name = typeof customer.displayName === 'string' && customer.displayName.trim();
      options.push({ value: id, label: name || id, customerType: type });
    }
    return options;
  }
  // Tokens issued before customer tenants were introduced contain enterprises only.
  const memberships = Array.isArray(claims.enterprise_memberships) ? claims.enterprise_memberships : [];
  for (const membership of memberships) {
    const id = membership?.tenantId || membership?.enterpriseId || membership?.enterprise_id;
    if (typeof id !== 'string' || !id ||
        String(membership.status || membership.membership_status).toUpperCase() !== 'ACTIVE' ||
        options.some((option) => option.value === id)) continue;
    const name = membership.enterpriseName;
    options.push({ value: id, label: typeof name === 'string' && name.trim() ? name : id });
  }
  return options;
}

// Claims only populate the selector; every request remains server-authorized.
function choicesFor(user: User | null) {
  let access: Record<string, unknown> = {};
  if (user) {
    try { access = JSON.parse(decodeURIComponent(Array.from(atob(user.access_token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/'))).map((char) => `%${char.charCodeAt(0).toString(16).padStart(2, '0')}`).join(''))); } catch { /* Opaque access token: use authenticated profile metadata. */ }
  }
  const claims = { ...(user?.profile || {}), ...access };
  const options = customerChoices(claims);
  const enterprises = options.filter((choice) => !choice.customerType || choice.customerType === 'ENTERPRISE');
  const activeId = claims.active_tenant_id ?? claims.active_enterprise_id;
  const active = typeof activeId === 'string' ? activeId : undefined;
  const selected = enterprises.find((option) => option.value === active)?.value ||
    (enterprises.length === 1 ? enterprises[0].value :
      !enterprises.length ? options.find((o) => o.customerType === 'PERSONAL')?.value || '' : '');
  const context = claims.organization_context as
    | { tenantId?: string; enterpriseId?: string; organizationId?: string }
    | undefined;
  const organization = JSON.stringify([
    context?.tenantId ?? context?.enterpriseId ?? active,
    context?.organizationId ?? claims.organization_id,
  ]);
  return { options, selected, organization };
}
type Snapshot = { switched?: boolean; options: Choice[]; tenantId: string; ready: boolean; dirty: boolean; busy: boolean; contextVersion: number };
type Guard = { dirty: boolean; busy: boolean };
let snapshot: Snapshot = { options: [], tenantId: '', ready: false, dirty: false, busy: false, contextVersion: 0 };
const listeners = new Set<() => void>();
const guards = new Map<symbol, Guard>();
let identity = '';
let lastClaim = '';
let lastOrganization = '';
let identityRead = 0;
let stopIdentity: (() => void) | undefined;

function publish(next: Partial<Snapshot>) {
  snapshot = { ...snapshot, ...next };
  // OIDC events also arrive outside React event handlers in React 17.
  unstable_batchedUpdates(() => listeners.forEach((listener) => listener()));
}
const choiceKey = 'summer.active-customer';
function rememberChoice(value?: string) {
  try {
    if (value) sessionStorage.setItem(choiceKey, JSON.stringify([identity, lastOrganization, value, snapshot.options.find(o => o.value === value)?.customerType]));
    else sessionStorage.removeItem(choiceKey);
  } catch { /* Selection remains available in memory when storage is blocked. */ }
}
function restoredChoice(nextIdentity: string, organization: string) {
  try {
    const [owner, context, id, customerType] = JSON.parse(sessionStorage.getItem(choiceKey) || '[]');
    if (owner === nextIdentity && context === organization) return { id, customerType };
  } catch { /* Ignore inaccessible or invalid tab state. */ }
  return undefined;
}
function updateIdentity(user: User | null) {
  if (user?.expired) user = null;
  const next = choicesFor(user);
  const nextIdentity = user ? `${user.profile.iss || ''}:${user.profile.sub}` : '';
  const sameIdentity = Boolean(identity) && identity === nextIdentity;
  const stored = restoredChoice(nextIdentity, next.organization);
  const previous = sameIdentity && next.selected === lastClaim && next.organization === lastOrganization
    ? snapshot.tenantId : stored?.id;
  const selected = next.options.find((option) => option.value === previous)?.value || next.selected;
  // A reload first sees an empty in-memory token before the OIDC callback.
  // Only explicit sign-out or loss of membership invalidates a saved choice.
  if (previous && previous !== selected) rememberChoice();
  // An organization switch invalidates pending menu reads even within the same tenant.
  // An unchanged renewal preserves the page and its unsaved form guards.
  if (sameIdentity && next.organization === lastOrganization && next.selected === lastClaim && selected === snapshot.tenantId &&
      JSON.stringify(next.options) === JSON.stringify(snapshot.options)) return;
  identity = nextIdentity;
  lastClaim = next.selected;
  lastOrganization = next.organization;
  guards.clear();
  const wasFamily = stored?.customerType === 'FAMILY' && stored.id === previous ||
    (sameIdentity && snapshot.options.some(o => o.value === previous && o.customerType === 'FAMILY'));
  const lostFamily = wasFamily && !next.options.some(o => o.value === previous);
  const fallback = lostFamily && next.options.find(o => o.customerType === 'PERSONAL');
  if (fallback) rememberChoice(fallback.value);
  publish({ switched: Boolean(lostFamily), options: next.options, tenantId: fallback ? fallback.value : selected, ready: true, dirty: false, busy: false, contextVersion: snapshot.contextVersion + 1 });
}
function setGuard(owner: symbol, value: Partial<Guard>) {
  guards.set(owner, { dirty: false, busy: false, ...guards.get(owner), ...value });
  const values = Array.from(guards.values());
  const dirty = values.some((guard) => guard.dirty), busy = values.some((guard) => guard.busy);
  if (dirty !== snapshot.dirty || busy !== snapshot.busy) publish({ dirty, busy });
}
function releaseGuard(owner: symbol) {
  guards.delete(owner);
  const values = Array.from(guards.values());
  const dirty = values.some((guard) => guard.dirty), busy = values.some((guard) => guard.busy);
  if (dirty !== snapshot.dirty || busy !== snapshot.busy) publish({ dirty, busy });
}

/** Tab-local UI selection only. It never changes JWT claims or grants API access. */
export const activeEnterpriseSelection = {
  getSnapshot: () => snapshot,
  subscribe(listener: () => void) {
    listeners.add(listener);
    if (!stopIdentity) {
      const loaded = (user: User) => { identityRead++; updateIdentity(user); };
      const unloaded = () => { identityRead++; rememberChoice(); updateIdentity(null); };
      oidcManager.events.addUserLoaded(loaded);
      oidcManager.events.addUserUnloaded(unloaded);
      stopIdentity = () => {
        oidcManager.events.removeUserLoaded(loaded);
        oidcManager.events.removeUserUnloaded(unloaded);
      };
      const read = ++identityRead;
      getAuthenticatedUser().then((user) => { if (read === identityRead) updateIdentity(user); })
        .catch(() => { if (read === identityRead) updateIdentity(null); });
    }
    return () => {
      listeners.delete(listener);
      if (!listeners.size) {
        stopIdentity?.(); stopIdentity = undefined; identityRead++;
        identity = ''; lastClaim = ''; lastOrganization = ''; guards.clear();
        snapshot = { options: [], tenantId: '', ready: false, dirty: false, busy: false, contextVersion: snapshot.contextVersion + 1 };
      }
    };
  },
  setGuard,
  releaseGuard,
  change(value: string) {
    if (snapshot.busy || value === snapshot.tenantId || !snapshot.options.some((option) => option.value === value)) return;
    const version = snapshot.contextVersion;
    const apply = () => {
      if (version !== snapshot.contextVersion || snapshot.busy || !snapshot.options.some((option) => option.value === value)) return;
      guards.clear();
      rememberChoice(value);
      publish({ switched: true, tenantId: value, dirty: false, busy: false, contextVersion: version + 1 });
    };
    if (snapshot.dirty) Modal.confirm({ title: '切换租户会放弃未保存修改，是否继续？', okText: '放弃修改', cancelText: '继续编辑', onOk: apply });
    else apply();
  },
};

export default function useActiveEnterprise() {
  const [current, setCurrent] = useState(activeEnterpriseSelection.getSnapshot);
  const owner = useRef(Symbol('enterprise-consumer'));
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    const update = () => setCurrent(activeEnterpriseSelection.getSnapshot());
    const unsubscribe = activeEnterpriseSelection.subscribe(update);
    update();
    const guardOwner = owner.current;
    return () => { mounted.current = false; unsubscribe(); releaseGuard(guardOwner); };
  }, []);
  const setDirty = useCallback((dirty: boolean) => { if (mounted.current) setGuard(owner.current, { dirty }); }, []);
  const setBusy = useCallback((busy: boolean) => { if (mounted.current) setGuard(owner.current, { busy }); }, []);
  const t = useLocale();
  const options = current.options.map((option) => ({
    ...option,
    displayName: option.label,
    label: option.customerType
      ? `${t['tenant.' + option.customerType]} · ${option.label}`
      : option.label,
  }));
  const customer = options.find((option) => option.value === current.tenantId);
  return { ...current, options, customer, setDirty, setBusy, change: activeEnterpriseSelection.change };
}
