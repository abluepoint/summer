import { mayResumeLogin, watchActivity } from '../src/auth/activityClock.mjs';
import test from 'node:test';
import assert from 'node:assert/strict';
import {
  DEFAULT_ROUTE,
  DRAFT_KEY,
  safeReturnTo,
  saveCustomerDraft,
  consumeCustomerDraft,
  readCustomerDraft,
  LOGIN_START_KEY,
  UNAUTHORIZED_RESTART_KEY,
  claimLoginStart,
  completeLoginStart,
  claimUnauthorizedRestart,
  completeAuthenticatedRequest,
  clearRecoveryState,
  isBusinessApi,
  classifyBusinessFailure,
} from '../src/auth/recovery.mjs';

function memoryStorage() {
  const values = new Map();
  return {
    setItem(key, value) {
      values.set(key, value);
    },
    getItem(key) {
      return values.get(key) ?? null;
    },
    removeItem(key) {
      values.delete(key);
    },
    values,
  };
}

test('only same-origin application routes can be restored', () => {
  assert.equal(
    safeReturnTo('/customer/page?sort=asc#edit'),
    '/customer/page?sort=asc#edit'
  );
  for (const path of [
    'https://attacker.invalid',
    '//attacker.invalid',
    '/\\attacker.invalid',
    '/login',
    '/oauth2/callback',
  ]) {
    assert.equal(safeReturnTo(path), DEFAULT_ROUTE);
  }
});

test('draft recovery is single-use and stores only Customer fields', () => {
  const storage = memoryStorage();
  saveCustomerDraft(storage, {
    username: 'bluepoint',
    email: 'contact@example.test',
    displayName: 'Bluepoint',
    active: true,
    password: 'sensitive',
    access_token: 'sensitive',
    id_token: 'sensitive',
    code_verifier: 'sensitive',
  });
  assert.deepEqual(JSON.parse(storage.values.get(DRAFT_KEY)), {
    username: 'bluepoint',
    email: 'contact@example.test',
    displayName: 'Bluepoint',
    active: true,
  });
  assert.equal(readCustomerDraft(storage).username, 'bluepoint');
  assert.equal(readCustomerDraft(storage).username, 'bluepoint');
  assert.deepEqual(consumeCustomerDraft(storage), {
    username: 'bluepoint',
    email: 'contact@example.test',
    displayName: 'Bluepoint',
    active: true,
  });
  assert.equal(consumeCustomerDraft(storage), undefined);
});

test('invalid interrupted draft is discarded', () => {
  const storage = memoryStorage();
  storage.setItem(DRAFT_KEY, '{');
  assert.equal(consumeCustomerDraft(storage), undefined);
  assert.equal(storage.getItem(DRAFT_KEY), null);
});

test('edit recovery persists only target, fields and original values', () => {
  const storage = memoryStorage();
  saveCustomerDraft(storage, {
    username: 'alice',
    email: 'new@example.test',
    displayName: 'New',
    editUsername: 'alice',
    originalEmail: 'old@example.test',
    originalDisplayName: 'Old',
    mode: 'modal',
    access_token: 'sensitive',
    password: 'sensitive',
  });
  assert.deepEqual(
    Object.keys(readCustomerDraft(storage)).sort(),
    [
      'displayName',
      'editUsername',
      'email',
      'originalDisplayName',
      'originalEmail',
      'username',
      'mode',
    ].sort()
  );
  assert.equal(readCustomerDraft(storage).mode, 'modal');
  saveCustomerDraft(storage, { editUsername: 'alice', mode: 'invalid' });
  assert.deepEqual(readCustomerDraft(storage), { editUsername: 'alice' });
});

test('missing or expired token starts one login until callback completes', () => {
  const storage = memoryStorage();
  assert.equal(claimLoginStart(storage), true);
  assert.equal(storage.getItem(LOGIN_START_KEY), '1');
  assert.equal(claimLoginStart(storage), false);
  completeLoginStart(storage);
  assert.equal(claimLoginStart(storage), true);
});

test('401 restart is single-use until a successful business response', () => {
  const storage = memoryStorage();
  assert.equal(claimUnauthorizedRestart(storage), true);
  assert.equal(claimUnauthorizedRestart(storage), false);
  assert.equal(storage.getItem(UNAUTHORIZED_RESTART_KEY), '1');
  completeLoginStart(storage);
  assert.equal(claimUnauthorizedRestart(storage), false);
  completeAuthenticatedRequest(storage);
  assert.equal(claimUnauthorizedRestart(storage), true);
  clearRecoveryState(storage);
  assert.equal(storage.getItem(UNAUTHORIZED_RESTART_KEY), null);
});

test('business API failures distinguish 401, 403, and network errors', () => {
  assert.equal(isBusinessApi('/api/customers'), true);
  assert.equal(isBusinessApi('/api/customers?size=20'), true);
  assert.equal(isBusinessApi('/internal/v1/release/readiness'), true);
  assert.equal(isBusinessApi('/internal/v1/release/rollback:dry-run'), false);
  assert.equal(isBusinessApi('https://elsewhere.invalid/internal/v1/release/readiness'), false);
  assert.equal(isBusinessApi('/oauth2/token'), false);
  assert.equal(isBusinessApi('/apiary'), false);
  assert.equal(classifyBusinessFailure(401, true), 'unauthorized');
  assert.equal(classifyBusinessFailure(403, true), 'forbidden');
  assert.equal(classifyBusinessFailure(undefined, false), 'network');
  assert.equal(classifyBusinessFailure(409, true), 'other');
});

function activityTab(localStorage, ping = async () => 200, rememberUntil = null) {
  const listeners = new Map();
  const expired = [];
  let checks = 0;
  const win = {
    localStorage,
    document: { hidden: false, addEventListener: () => undefined, removeEventListener: () => undefined },
    addEventListener: (type, handler) => listeners.set(type, handler),
    removeEventListener: (type) => listeners.delete(type),
    setInterval(callback, ms) {
      assert.equal(ms, 300000);
      this.check = callback;
    },
    setTimeout(callback, ms) {
      this.deadline = callback;
      this.delay = ms;
    },
    clearInterval: () => undefined,
    clearTimeout: () => undefined,
  };
  const stop = watchActivity(win, 'same-session', (shared) => expired.push(shared), () => {
    checks++;
    return ping();
  }, rememberUntil);
  return {
    win, stop, expired, checks: () => checks,
    input: (type = 'keydown', isTrusted = true) => listeners.get(type)?.({ type, isTrusted }),
  };
}

test('remembered tabs survive inactivity but input and reload never extend the original week', async (t) => {
  let now = 0;
  t.mock.method(Date, 'now', () => now);
  const storage = memoryStorage();
  const week = 7 * 24 * 60 * 60 * 1000;
  const tab = activityTab(storage, undefined, week);
  assert.equal(tab.win.delay, week);
  assert.equal(mayResumeLogin(tab.win), true);
  now = 31 * 60000;
  await tab.win.check();
  assert.deepEqual(tab.expired, []);
  tab.input();
  now = week - 1000;
  await tab.win.check();
  assert.equal(tab.checks(), 0);
  const reopened = activityTab(storage, undefined, week);
  assert.equal(reopened.win.delay, 1000);
  reopened.input();
  await reopened.win.check();
  assert.equal(reopened.checks(), 1);
  now = week;
  tab.win.deadline();
  reopened.input();
  assert.deepEqual(tab.expired, [false]);
  assert.deepEqual(reopened.expired, [false]);
  assert.equal(mayResumeLogin(tab.win), false);
});

test('revocation still ends a remembered login on the next activity report', async (t) => {
  let now = 0;
  t.mock.method(Date, 'now', () => now);
  const tab = activityTab(memoryStorage(), async () => 401, 604800000);
  now = 3600000;
  tab.input();
  await tab.win.check();
  assert.deepEqual(tab.expired, [false]);
  assert.equal(mayResumeLogin(tab.win), false);
});

test('five-minute checks count real input across tabs and expire at last input + 30 minutes', async (t) => {
  let now = 0;
  t.mock.method(Date, 'now', () => now);
  const storage = memoryStorage();
  const first = activityTab(storage);
  const second = activityTab(storage);
  now = 1000;
  first.input('click', false);
  first.win.document.hidden = true;
  first.input();
  now = 300000;
  await first.win.check();
  assert.equal(first.checks(), 0);
  for (let i = 1; i <= 8; i++) {
    now += 290000;
    second.input(i % 2 ? 'touchstart' : 'pointermove');
    now += 10000;
    await first.win.check();
    await second.win.check();
    assert.equal(first.checks(), i);
    assert.equal(second.checks(), 0);
  }
  now += 1789999;
  first.win.deadline();
  assert.equal(first.win.delay, 1);
  assert.deepEqual(first.expired, []);
  now++;
  first.win.deadline();
  second.input();
  assert.deepEqual(first.expired, [true]);
  assert.deepEqual(second.expired, [true]);
  assert.equal(second.checks(), 0);
});

test('resume before expiry, retry network errors, and stop after session rejection', async (t) => {
  let now = 0;
  t.mock.method(Date, 'now', () => now);
  let offline = true;
  const tab = activityTab(memoryStorage(), async () => {
    if (offline) throw Error('offline');
    return 401;
  });
  now = 29 * 60000;
  tab.input();
  await Promise.resolve();
  assert.equal(tab.checks(), 1);
  assert.deepEqual(tab.expired, []);
  offline = false;
  await tab.win.check();
  assert.deepEqual(tab.expired, [false]);
  tab.input();
  await tab.win.check();
  assert.equal(tab.checks(), 2);
});
