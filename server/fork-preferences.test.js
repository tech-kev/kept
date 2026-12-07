// Fork tech-kev (SOF-106): Konto-Einstellungen des Forks (/api/fork/preferences).
const test = require('node:test');
const assert = require('node:assert/strict');
const { startFixture } = require('../test-support/session-fixture.cjs');

test('Fork-Einstellungen: Standard, Speichern und Prüfung der Werte', async () => {
  const fixture = await startFixture();
  try {
    const call = async (path, { method = 'GET', body, token } = {}) => {
      const response = await fetch(fixture.origin + '/api' + path, { method,
        headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}) },
        body: body === undefined ? undefined : JSON.stringify(body) });
      return { status: response.status, json: await response.json().catch(() => null) };
    };
    await call('/setup/admin', { method: 'POST', body: { username: 'owner', password: 'fork-preferences-password' } });
    const owner = (await call('/auth/login', { method: 'POST', body: { username: 'owner', password: 'fork-preferences-password' } })).json.token;

    assert.equal((await call('/fork/preferences')).status, 401);
    assert.deepEqual((await call('/fork/preferences', { token: owner })).json, { reminderMoveToTop: false });

    const saved = await call('/fork/preferences', { method: 'PATCH', token: owner, body: { reminderMoveToTop: true } });
    assert.equal(saved.status, 200);
    assert.deepEqual(saved.json, { reminderMoveToTop: true });
    assert.deepEqual((await call('/fork/preferences', { token: owner })).json, { reminderMoveToTop: true });

    assert.equal((await call('/fork/preferences', { method: 'PATCH', token: owner, body: { reminderMoveToTop: 'ja' } })).status, 400);
    assert.equal((await call('/fork/preferences', { method: 'PATCH', token: owner, body: { unknown: true } })).status, 400);
    assert.equal((await call('/fork/preferences', { method: 'PATCH', token: owner, body: [true] })).status, 400);

    const rows = await fixture.sql('SELECT userId, key, value FROM fork_user_preferences');
    assert.deepEqual(rows.map(row => [row.key, row.value]), [['reminderMoveToTop', 'true']]);
  } finally {
    await fixture.close();
  }
});
