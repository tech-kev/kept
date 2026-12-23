// Fork tech-kev (SOF-168): clients ask for a pong to notice a dead connection.
const test = require('node:test');
const assert = require('node:assert/strict');
const { once } = require('node:events');
const { WebSocket } = require('ws');
const { startFixture } = require('../test-support/session-fixture.cjs');

test('an authenticated realtime client gets a pong for its ping', async () => {
  const fixture = await startFixture();
  const credentials = { username: 'owner', displayName: 'Owner', password: 'test-password-123' };
  const post = (route, body) => fetch(fixture.origin + route, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
  let ws;
  try {
    assert.equal((await post('/api/setup/admin', credentials)).status, 201);
    const { token } = await (await post('/api/auth/login', credentials)).json();
    ws = new WebSocket(fixture.origin.replace('http', 'ws') + '/api/realtime');
    const next = async () => JSON.parse((await once(ws, 'message', { signal: AbortSignal.timeout(5000) }))[0]);
    assert.equal((await next()).type, 'auth-required');
    ws.send(JSON.stringify({ type: 'authenticate', token }));
    assert.equal((await next()).type, 'ready');
    ws.send(JSON.stringify({ type: 'ping' }));
    let message;
    do message = await next(); while (message.type !== 'pong' && message.type === 'global-presence');
    assert.equal(message.type, 'pong');
  } finally {
    ws?.close();
    await fixture.close();
  }
});
