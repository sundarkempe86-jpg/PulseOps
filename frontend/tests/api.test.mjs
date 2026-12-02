import test from 'node:test';
import assert from 'node:assert/strict';
import { api, ApiError } from '../src/api.ts';

test('accepts a bodyless member creation response and sends the bearer token', async t => {
  t.mock.method(globalThis, 'fetch', async (url, options) => {
    assert.equal(url, '/api/auth/members');
    assert.equal(options.method, 'POST');
    assert.equal(options.headers.get('Authorization'), 'Bearer sample');
    assert.deepEqual(JSON.parse(options.body), { email: 'operator@example.test' });
    return new Response('', { status: 201, headers: { 'Content-Type': 'application/json' } });
  });
  assert.equal(await api('/auth/members', {
    token: 'sample', method: 'POST', data: { email: 'operator@example.test' },
  }), undefined);
});

test('preserves an API problem status and detail', async t => {
  t.mock.method(globalThis, 'fetch', async () =>
    Response.json({ detail: 'Workspace name is already taken' }, { status: 409 }));
  await assert.rejects(api('/auth/register'),
    error => error instanceof ApiError && error.status === 409 && error.message === 'Workspace name is already taken');
});
