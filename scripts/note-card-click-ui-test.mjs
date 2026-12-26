import assert from 'node:assert/strict';
import { chromium } from 'playwright';
import { startFixture } from '../test-support/session-fixture.cjs';

// Fork tech-kev: a click anywhere on a card opens its note, except on its
// controls (npm run build first).
const fixture = await startFixture();
let browser;
try {
  const credentials = { username: 'owner', displayName: 'Owner', password: 'test-password-123' };
  let token;
  const api = async (path, data) => {
    const response = await fetch(fixture.origin + '/api' + path, { method: 'POST', body: JSON.stringify(data),
      headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}) } });
    assert.ok(response.ok, await response.clone().text());
    return response.status === 204 ? null : response.json();
  };
  await api('/setup/admin', credentials);
  token = (await api('/auth/login', credentials)).token;
  await api('/users/me/mark-demo-notes-created', {});
  const note = await api('/notes', { noteTitle: 'With reminder', noteBody: 'Short text', images: [], labels: [], checkBoxes: [] });
  await api('/reminders', { noteId: note.id, title: 'With reminder', timezone: 'UTC', dueAtUtc: new Date(Date.now() + 26 * 3600e3).toISOString() });

  browser = await chromium.launch({ headless: true });
  const context = await browser.newContext({ viewport: { width: 1280, height: 900 }, locale: 'en-US', serviceWorkers: 'block' });
  const session = await (await context.request.get(fixture.origin + '/api/auth/browser/session')).json();
  assert.ok((await context.request.post(fixture.origin + '/api/auth/browser/login', {
    data: credentials, headers: { 'X-CSRF-Token': session.csrfToken, Origin: fixture.origin }
  })).ok());
  const page = await context.newPage(); page.setDefaultTimeout(12000);
  const card = page.locator(`app-notes .note-container[data-note-id="${note.id}"]`);
  const modal = page.locator('app-notes .modal-container');
  const load = async () => {
    await page.goto(fixture.origin);
    await card.locator('.reminder-chip').waitFor();
    await page.waitForTimeout(600); // The grid moves its cards into place.
  };

  for (const spot of ['text', 'beside the reminder', 'top edge', 'bottom edge']) {
    await load();
    const box = await card.boundingBox(), chip = await card.locator('.reminder-chip').boundingBox();
    const [x, y] = { text: [40, 50], 'beside the reminder': [box.width - 25, chip.y - box.y + chip.height / 2],
      'top edge': [box.width / 2, 6], 'bottom edge': [box.width / 2, box.height - 3] }[spot];
    await page.mouse.click(box.x + x, box.y + y);
    await modal.locator('app-input').waitFor({ timeout: 5000 }).catch(() => assert.fail(`a click on the ${spot} opens the note`));
    assert.equal(await modal.locator('app-input').count(), 1, `${spot}: one editor`);
  }
  for (const control of ['.reminder-chip', '.icons .alarm', '.icons .color', '.icons .more', '.icons .archive']) {
    await load();
    await card.hover();
    await card.locator(control).first().click();
    await page.waitForTimeout(600);
    assert.equal(await modal.isVisible(), false, `${control} keeps its own action`);
  }
  console.log('chromium: cards open from every empty part, controls keep their action');
} finally { await browser?.close(); await fixture.close(); }
