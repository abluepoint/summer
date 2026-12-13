const CHECK = 5 * 60_000;
const IDLE = 30 * 60_000;
const KEY = 'summer.auth.activity';
const events = [
  'keydown',
  'pointerdown',
  'pointermove',
  'wheel',
  'touchstart',
  'touchmove',
  'input',
  'click',
];

// Only a hint for a direct visit to /login. PKCE still verifies the HttpOnly cookie.
export function mayResumeLogin(win) {
  try {
    const until = JSON.parse(win.localStorage.getItem(KEY))?.rememberUntil;
    return Number.isFinite(until) && until > Date.now();
  } catch {
    return false;
  }
}

// Keep one clock for the browser's session. Never persist the cookie, tokens,
// raw OIDC session ID, input contents or pointer coordinates.
export function watchActivity(win, session, expire, ping, rememberUntil = null) {
  let last = Date.now();
  let checked = last;
  let stopped = false;
  let deadline;
  let interval;
  let pending = false;
  const expiresAt = () => rememberUntil ?? last + IDLE;
  const read = () => {
    try {
      const value = JSON.parse(win.localStorage.getItem(KEY));
      if (
        typeof value?.session !== 'string' ||
        !Number.isFinite(value.last) ||
        !Number.isFinite(value.checked) ||
        value.last > Date.now() ||
        value.checked > value.last
      )
        return null;
      return value;
    } catch {
      return null;
    }
  };
  const save = () => {
    try {
      win.localStorage.setItem(
        KEY,
        JSON.stringify({ session, last, checked, rememberUntil })
      );
    } catch {
      // Storage disabled: still enforce this document's idle limit.
    }
  };
  const previous = read();
  if (previous?.session === session) {
    last = previous.last;
    checked = previous.checked;
  } else save();

  function stop(signedOut = false) {
    if (signedOut && rememberUntil != null && read()?.session === session) {
      try {
        win.localStorage.removeItem(KEY);
      } catch {
        // Storage may be disabled. Only the server can authorize a new login.
      }
    }
    stopped = true;
    win.clearTimeout(deadline);
    win.clearInterval(interval);
    events.forEach((type) => win.removeEventListener(type, activity, true));
    win.document.removeEventListener('visibilitychange', schedule);
    win.removeEventListener('pageshow', schedule);
    win.removeEventListener('storage', sync);
  }

  function current() {
    if (stopped) return false;
    const shared = read();
    if (shared && shared.session !== session) {
      stop();
      expire(false); // Never sign out a new session from an obsolete tab.
      return false;
    }
    if (shared) {
      last = Math.max(last, shared.last);
      checked = Math.max(checked, shared.checked);
    }
    if (Date.now() < expiresAt()) return true;
    stop();
    // A fixed deadline needs no logout request with an already expired token.
    expire(rememberUntil == null);
    return false;
  }

  function schedule() {
    win.clearTimeout(deadline);
    if (current())
      deadline = win.setTimeout(schedule, expiresAt() - Date.now());
  }

  function sync(event) {
    if (event.key === KEY) schedule();
  }

  function activity(event) {
    if (!event.isTrusted || win.document.hidden) return;
    const now = Date.now();
    if (event.type === 'pointermove' && now - last < 1000) return;
    // Check the old deadline before accepting the first input after sleep.
    if (!current()) return;
    const returning = rememberUntil == null && now - last >= IDLE - CHECK;
    last = now;
    save();
    // The next interval might fall after the server expires the cookie.
    if (returning) void check();
  }

  async function check() {
    if (pending || !current() || last <= checked) return;
    const observed = last;
    // A suspended tab may wake with input older than the server's reporting window.
    if (Date.now() - observed >= IDLE) return;
    pending = true;
    try {
      const status = await ping(Math.max(0, Date.now() - observed));
      if (!current()) return;
      if (status === 401) {
        stop(true);
        expire(false);
      } else if (status === 200) {
        checked = Math.max(checked, observed);
        save();
      }
    } catch {
      // A network failure is not a logout. Retry on the next check.
    } finally {
      pending = false;
    }
  }

  events.forEach((type) =>
    win.addEventListener(type, activity, { capture: true, passive: true })
  );
  win.document.addEventListener('visibilitychange', schedule);
  win.addEventListener('pageshow', schedule);
  win.addEventListener('storage', sync);
  interval = win.setInterval(check, CHECK);
  schedule();
  return stop;
}
