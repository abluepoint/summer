import { User } from 'oidc-client-ts';
import { isAuthRedirecting, oidcManager, signOut } from './oidc';
import { watchActivity } from './activityClock.mjs';

async function keepAlive(ageMillis: number) {
  // Bearer requests bypass the shared session repository. Use only its cookie.
  const controller = new AbortController();
  const timer = window.setTimeout(() => controller.abort(), 15000);
  try {
    const response = await fetch('/api/v1/session', {
      credentials: 'same-origin',
      cache: 'no-store',
      redirect: 'error',
      headers: {
        Accept: 'application/json',
        'X-Summer-Activity-Age-Ms': String(ageMillis),
      },
      signal: controller.signal,
    });
    return response.status;
  } finally {
    window.clearTimeout(timer);
  }
}

async function expire(shared: boolean) {
  if (isAuthRedirecting()) return;
  if (!shared) {
    window.location.replace('/login');
    return;
  }
  try {
    await signOut();
  } catch {
    window.location.replace('/login?logoutError');
  }
}

export function configureSessionActivity() {
  if (window.parent !== window) return;
  let active: string | undefined;
  let stop: ((signedOut?: boolean) => void) | undefined;
  function clear(signedOut = false) {
    active = undefined;
    stop?.(signedOut);
    stop = undefined;
  }
  const unloaded = () => clear(true);
  async function loaded(user: User) {
    const until = user.profile.summer_remember_until;
    const parsed = typeof until === 'string' ? Date.parse(until) : NaN;
    const rememberUntil = Number.isFinite(parsed) ? parsed : null;
    const id = JSON.stringify([
      user.profile.iss,
      user.profile.sub,
      user.profile.sid,
      ...(rememberUntil == null ? [] : [rememberUntil]),
    ]);
    if (active === id || isAuthRedirecting()) return;
    clear();
    active = id;
    const digest = await crypto.subtle.digest(
      'SHA-256',
      new TextEncoder().encode(id)
    );
    if (active !== id || isAuthRedirecting()) return;
    stop = watchActivity(
      window,
      Array.from(new Uint8Array(digest)).join('-'),
      expire,
      keepAlive,
      rememberUntil
    );
  }
  oidcManager.events.addUserLoaded(loaded);
  oidcManager.events.addUserUnloaded(unloaded);
  return () => {
    clear();
    oidcManager.events.removeUserLoaded(loaded);
    oidcManager.events.removeUserUnloaded(unloaded);
  };
}
