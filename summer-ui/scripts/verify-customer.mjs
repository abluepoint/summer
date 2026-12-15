import { failureEnvelope, fixtureCode } from './api-fixture.mjs';
import { requestEnvelope } from '../src/utils/apiResponse.mjs';
import test from 'node:test';
import assert from 'node:assert/strict';
import {
  readListState,
  listSearch,
  detailPath,
  detailSource,
  detailUsername,
  readEnvelope,
  readFailure,
  canConfirmDeletion,
  pageAfterDeletion,
} from '../src/pages/customer/contract.mjs';

test('list URL restores valid pagination, filter and sort and rejects invalid values', () => {
  assert.deepEqual(
    readListState('?page=2&size=50&active=false&sort=email&direction=desc'),
    {
      page: 2,
      size: 50,
      active: 'false',
      sort: 'email',
      direction: 'desc',
    }
  );
  assert.deepEqual(
    readListState('?page=-1&size=500&active=maybe&sort=id&direction=down'),
    {
      page: 0,
      size: 20,
      active: '',
      sort: 'username',
      direction: 'asc',
    }
  );
  assert.equal(
    listSearch({
      page: 2,
      size: 50,
      active: 'false',
      sort: 'email',
      direction: 'desc',
    }),
    '?page=2&size=50&active=false&sort=email&direction=desc'
  );
});

test('deletion needs exact username and falls back only when the page is gone', () => {
  assert.equal(canConfirmDeletion('alice', 'alice'), true);
  for (const typed of ['Alice', 'alice ', ' alice', 'ali', ''])
    assert.equal(canConfirmDeletion(typed, 'alice'), false);
  assert.equal(pageAfterDeletion(2, 10, 20), 1);
  assert.equal(pageAfterDeletion(2, 10, 21), 2);
  assert.equal(pageAfterDeletion(0, 10, 0), 0);
});

test('Customer detail links use username and preserve list state', () => {
  assert.equal(
    detailPath('drawer', 'alice_1', '?page=2'),
    '/customer/detail/alice_1?page=2'
  );
  assert.equal(detailUsername('/customer/detail/alice_1', 'drawer'), 'alice_1');
  assert.equal(
    detailUsername('/customer/detail/summer.demo', 'page'),
    'summer.demo'
  );
  assert.equal(
    detailPath('page', 'summer.demo'),
    '/customer/detail/summer.demo'
  );
  assert.equal(detailUsername('/customer/drawer', 'drawer'), null);
  assert.equal(detailUsername('/customer/detail/not%2Fvalid', 'drawer'), null);
  assert.equal(detailUsername('/customer/detail/Abc', 'drawer'), null);
  assert.equal(detailUsername('/customer/detail/abc-', 'drawer'), null);
  assert.deepEqual(detailSource('/customer/modal?page=2#list'), {
    mode: 'modal',
    url: '/customer/modal?page=2#list',
  });
  assert.equal(detailSource('//outside.example/customer/modal'), null);
  assert.equal(detailSource('/customer/modal/other'), null);
});

test('numeric response codes discriminate data and structured errors', () => {
  const data = { error: 'a business field', username: 'alice' };
  assert.deepEqual(readEnvelope({ code: 10000, data }, 200), data);
  assert.equal(readEnvelope({ code: 10000, data: null }, 201), null);
  const error = {
    message: 'Stale',
    recoveryAction: 'REFRESH',
    violations: [{ field: 'version', message: 'stale' }],
  };
  const failure = {
    code: 31503,
    data: { error },
    requestId: 'req-2',
    timestamp: '2026-09-30T00:00:00Z',
  };
  assert.deepEqual(readFailure(failure, 409), {
    status: 409,
    code: 31503,
    ...error,
    requestId: failure.requestId,
    timestamp: failure.timestamp,
  });
  assert.throws(() => readEnvelope(failure, 200), { code: 31503 });
  assert.throws(() => readEnvelope({ code: 10000, data }, 500));
  assert.throws(() =>
    readEnvelope({ code: '10000', success: true, data }, 200)
  );
  for (const code of [
    10001, 10003, 19999, 20000, 29999, 30000, 39999, 40000, 49999,
  ]) {
    assert.equal(readFailure({ code, data: { error } }, 400).code, code);
  }
  for (const code of [0, 9999, 10000, 50000, '30000', 10000.5]) {
    assert.equal(readFailure({ code, data: { error } }, 400).code, undefined);
  }
  for (const status of [401, 403, 404, 500]) {
    assert.equal(readFailure(undefined, status, 'header-id').status, status);
    assert.equal(
      readFailure(undefined, status, 'header-id').requestId,
      'header-id'
    );
  }
  assert.equal(
    readFailure({ code: 40000, data: null }, 500).recoveryAction,
    'NONE'
  );
});

test('the previous nested 10000 is invalid input, never success', () => {
  assert.equal(readEnvelope({ success: true, data: 42 }, 200), 42);
  const legacy = { success: false, error: { code: 10000, message: 'Invalid' } };
  assert.throws(() => readEnvelope(legacy, 400), {
    code: 10003,
    message: 'Invalid',
  });
  assert.throws(
    () => readEnvelope({ ...legacy, success: true, code: 31503 }, 200),
    { code: 31503 }
  );
});

test('HTTP status, identifier and recoverable failures survive the shared adapter', async () => {
  assert.equal(await requestEnvelope(async () => ({ status: 204 })), undefined);
  await assert.rejects(requestEnvelope(async () => ({
    status: 202, data: { code: 10000 }, headers: { 'x-request-id': 'incomplete' },
  })), { status: 202, requestId: 'incomplete' });
  let writes = 0;
  await assert.rejects(requestEnvelope(async () => {
    writes++;
    throw { isAxiosError: true, response: { status: 503, headers: { 'x-request-id': 'op' },
      data: { code: 40109, data: { error: { recoveryAction: 'RETRY_LATER' } } } } };
  }), { status: 503, code: 40109, recoveryAction: 'RETRY_LATER', requestId: 'op' });
  assert.equal(writes, 1);
  await assert.rejects(requestEnvelope(async () => ({
    status: 409, data: { code: 31503, data: { error: { recoveryAction: 'FUTURE', violations: [null, {}] } } },
  })), { status: 409, recoveryAction: 'NONE', violations: [] });
});

test('test fixtures use the generated action for every known code', () => {
  for (const [code, action] of [
    [32803, 'REFRESH'], [32804, 'REFRESH'], [32903, 'REFRESH'],
    [30114, 'NONE'], [40112, 'RETRY_LATER'], [fixtureCode(429), 'RETRY_LATER'],
  ]) {
    assert.equal(failureEnvelope({ code }).data.error.recoveryAction, action);
  }
});
