// The authenticated shell owns navigation refreshes, independently of inbox eligibility.
// Multiplex the two invalidation signals over one same-origin session connection.
type Signal = 'navigation' | 'changed';
const subscribers: Record<Signal, Set<() => void>> = {
  navigation: new Set(), changed: new Set(),
};
let source: EventSource | undefined;
let retry: number | undefined;
let ready = false;

function notify(kind: Signal) {
  subscribers[kind].forEach(refresh => refresh());
}

function connect() {
  retry = undefined;
  const stream = new EventSource('/api/v1/profile/messages/events');
  source = stream;
  stream.addEventListener('ready', () => {
    if (source !== stream) return;
    ready = true;
    notify('navigation');
    notify('changed');
  });
  stream.addEventListener('navigation', () => { if (source === stream) notify('navigation'); });
  stream.addEventListener('changed', () => { if (source === stream) notify('changed'); });
  stream.onerror = () => {
    if (source !== stream) return;
    ready = false;
    source = undefined;
    stream.close();
    retry = window.setTimeout(connect, 5000);
  };
}

export function subscribeInvalidation(kind: Signal, refresh: () => void) {
  subscribers[kind].add(refresh);
  if (!source && retry === undefined) connect();
  else if (ready) refresh();
  return () => {
    subscribers[kind].delete(refresh);
    if (subscribers.navigation.size || subscribers.changed.size) return;
    window.clearTimeout(retry);
    retry = undefined;
    ready = false;
    source?.close();
    source = undefined;
  };
}
