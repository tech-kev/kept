// Fork tech-kev (SOF-106): Oberflächen-Einstellungen am Konto (shared/ui-preferences.js).
const { test } = require('node:test');
const assert = require('node:assert/strict');
const { normalizeUiPreferences, validateUiPreferencesPatch, resolveUiPreferences, UI_PREFERENCE_DEFAULTS } = require('../shared/ui-preferences');
const { startFixture } = require('../test-support/session-fixture.cjs');

test('Prüfung: gültige Werte bleiben, ungültige und unbekannte fallen weg', () => {
  assert.deepEqual(normalizeUiPreferences('{"useTwentyFourHourTime":true,"unknown":1,"notePreviewTextSize":"riesig"}'), { useTwentyFourHourTime: true });
  assert.deepEqual(normalizeUiPreferences('kein json'), {});
  assert.deepEqual(normalizeUiPreferences([1]), {});
  assert.equal(validateUiPreferencesPatch({ reminderMoveToTop: 'ja' }).ok, false);
  // Unbekannte Schlüssel (neuere App, älterer Server) werden verworfen statt abgelehnt.
  assert.deepEqual(validateUiPreferencesPatch({ nope: true, reminderMoveToTop: true }), { ok: true, value: { reminderMoveToTop: true } });
  assert.equal(validateUiPreferencesPatch({ reminderPresets: [{ day: 'today', time: '25:00' }, { day: 'today', time: '08:00' }, { day: 'today', time: '08:00' }] }).ok, false);
  assert.equal(validateUiPreferencesPatch({ reminderTimeSlots: { morning: '07:30', afternoon: '12:00', evening: '19:00' } }).ok, true);
  assert.deepEqual(resolveUiPreferences({}), JSON.parse(JSON.stringify(UI_PREFERENCE_DEFAULTS)));
  assert.equal(resolveUiPreferences({ richLinkPreviews: false }).richLinkPreviews, false);
});

test('Konto: PATCH führt zusammen, Sync-Mutation und Bootstrap tragen die Werte, Benutzer sind getrennt', async () => {
  const fixture = await startFixture();
  let token, counter = 0;
  async function request(route, body, method = body ? 'POST' : 'GET', status = 200) {
    const response = await fetch(fixture.origin + '/api' + route, { method, headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}) }, body: body ? JSON.stringify(body) : undefined });
    assert.equal(response.status, status, await response.clone().text());
    return response.json();
  }
  async function send(payload) {
    return (await request('/sync/mutations', { protocolVersion: 2, mutations: [{ type: 'preferences.patch', syncId: 'account-preferences', payload, operationId: `ui-${++counter}`,
      lww: { physicalMs: Date.now() + counter, logical: counter, deviceId: 'ui-test', operationId: `ui-${counter}` } }] })).results[0];
  }
  try {
    const credentials = { username: 'kevin', password: 'test-ui-preferences-password' };
    await request('/setup/admin', credentials, 'POST', 201);
    token = (await request('/auth/login', credentials)).token;
    assert.deepEqual((await request('/users/me/preferences')).uiPreferences, {});

    assert.deepEqual((await request('/users/me/preferences', { uiPreferences: { useTwentyFourHourTime: true } }, 'PATCH')).uiPreferences, { useTwentyFourHourTime: true });
    const merged = await request('/users/me/preferences', { uiPreferences: { reminderMoveToTop: true } }, 'PATCH');
    assert.deepEqual(merged.uiPreferences, { useTwentyFourHourTime: true, reminderMoveToTop: true });
    await request('/users/me/preferences', { uiPreferences: { notePreviewTextSize: 'riesig' } }, 'PATCH', 400);

    const synced = await send({ uiPreferences: { showSearchFilters: true } });
    assert.equal(synced.ok, true);
    assert.deepEqual(synced.canonical.uiPreferences, { useTwentyFourHourTime: true, reminderMoveToTop: true, showSearchFilters: true });
    assert.equal((await send({ uiPreferences: { showSearchFilters: 'ja' } })).ok, false);
    const boot = await request('/sync/bootstrap?protocolVersion=2');
    assert.equal(boot.preferences[0].uiPreferences.showSearchFilters, true);

    await fixture.restart();
    assert.equal((await request('/users/me/preferences')).uiPreferences.useTwentyFourHourTime, true);

    await request('/users', { username: 'another', password: 'another-test-password' }, 'POST', 201);
    token = (await request('/auth/login', { username: 'another', password: 'another-test-password' })).token;
    assert.deepEqual((await request('/users/me/preferences')).uiPreferences, {});
  } finally {
    await fixture.close();
  }
});

test('Übergang: Werte aus der Tabelle fork_user_preferences landen in uiPreferences', async () => {
  const fixture = await startFixture();
  try {
    const credentials = { username: 'kevin', password: 'test-ui-migration-password' };
    await fetch(fixture.origin + '/api/setup/admin', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(credentials) });
    const [user] = await fixture.sql('SELECT id FROM users');
    await fixture.sql(`CREATE TABLE fork_user_preferences (userId INTEGER NOT NULL, key TEXT NOT NULL, value TEXT NOT NULL, updatedAt TEXT NOT NULL, PRIMARY KEY (userId, key))`);
    await fixture.sql(`INSERT INTO fork_user_preferences VALUES (?, 'reminderMoveToTop', 'true', ?)`, [user.id, new Date().toISOString()]);
    await fixture.restart();
    const [row] = await fixture.sql('SELECT uiPreferences FROM users WHERE id = ?', [user.id]);
    assert.deepEqual(JSON.parse(row.uiPreferences), { reminderMoveToTop: true });
    assert.equal((await fixture.sql("SELECT name FROM sqlite_master WHERE name = 'fork_user_preferences'")).length, 0);
  } finally {
    await fixture.close();
  }
});
