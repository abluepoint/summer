export const SUCCESS_CODE = 10000;

const actions = new Set([
  'NONE',
  'CORRECT_INPUT',
  'RELOGIN',
  'CONTACT_ADMIN',
  'REFRESH',
  'RETRY_LATER',
]);

export function readFailure(body, status, headerRequestId = '') {
  // Only an envelope without a top-level code can be from the previous server.
  const legacy = body?.code === undefined && body?.success === false;
  const error = legacy ? body.error : body?.data?.error;
  const code = legacy ? error?.code : body?.code;
  return {
    status,
    code:
      legacy && code === SUCCESS_CODE
        ? 10003
        : Number.isInteger(code) && code > SUCCESS_CODE && code <= 49999
        ? code
        : undefined,
    message: typeof error?.message === 'string' ? error.message : '',
    recoveryAction: actions.has(error?.recoveryAction)
      ? error.recoveryAction
      : 'NONE',
    violations: Array.isArray(error?.violations) ? error.violations : [],
    requestId:
      typeof body?.requestId === 'string' && body.requestId
        ? body.requestId
        : headerRequestId,
    timestamp: typeof body?.timestamp === 'string' ? body.timestamp : '',
  };
}

export function readEnvelope(body, status) {
  if (
    (body?.code === SUCCESS_CODE ||
      (body?.code === undefined && body?.success === true)) &&
    status >= 200 &&
    status < 300
  )
    return body.data;
  throw readFailure(body, status);
}
