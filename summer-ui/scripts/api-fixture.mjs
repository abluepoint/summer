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
  const recoveryAction = [30104, 31503, 31603].includes(code)
    ? 'REFRESH'
    : code === 20000
    ? 'RELOGIN'
    : code === 20001
    ? 'CONTACT_ADMIN'
    : code === 40109
    ? 'RETRY_LATER'
    : code < 20000
    ? 'CORRECT_INPUT'
    : 'NONE';
  return {
    code,
    data: { error: { message, recoveryAction, violations } },
    requestId,
    timestamp,
  };
}
