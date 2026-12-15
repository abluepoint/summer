import { readFileSync } from 'node:fs';

const { failures } = JSON.parse(
  readFileSync(new URL('../../docs/guides/return-codes.json', import.meta.url), 'utf8')
);
const actions = new Map(failures.map(({ code, recoveryAction }) => [code, recoveryAction]));

// The HTTP status alone only determines a default for a simulated failure.
export function fixtureCode(status) {
  return (
    {
      400: 10003,
      401: 20000,
      403: 20001,
      404: 30000,
      409: 30001,
      412: 30104,
      413: 10001,
      415: 10004,
      429: 30004,
      502: 40001,
      503: 40109,
    }[status] ?? 40000
  );
}

export function failureEnvelope({
  code,
  message,
  violations = [],
  requestId = 'fixture',
  timestamp = '2026-12-14T01:30:00Z',
}) {
  if (!Number.isInteger(code) || code <= 10000 || code > 49999) {
    throw new Error('Invalid fixture failure code');
  }
  const recoveryAction = actions.get(code) || 'NONE';
  return {
    code,
    data: { error: { message, recoveryAction, violations } },
    requestId,
    timestamp,
  };
}
