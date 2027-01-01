import assert from 'node:assert/strict';
import { chromium } from 'playwright';
import sharp from 'sharp';
import { startFixture } from '../test-support/session-fixture.cjs';

// Fork tech-kev: search finds archived notes, the Reminders page lists them, and
// a note's image opens full screen with zoom (npm run build first).
// SCREENSHOT_DIR saves pictures of both.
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
  const picture = await sharp({ create: { width: 1200, height: 1600, channels: 3, background: '#dfe6ee' } })
    .composite([{ input: Buffer.from('<svg width="1200" height="1600"><text x="100" y="300" font-size="120">Zähler 4711</text><rect x="100" y="400" width="1000" height="900" fill="#4285f4"/></svg>') }])
    .jpeg().toBuffer();
  const empty = { labels: [], checkBoxes: [], images: [] };
  const active = await api('/notes', { ...empty, noteTitle: 'Zähler im Keller', noteBody: 'aktiv' });
  const archived = await api('/notes', { ...empty, noteTitle: 'Zählerstand ablesen', noteBody: '', archived: true,
    images: [{ id: 'photo', name: 'Brief.jpg', placement: 'top', dataUrl: `data:image/jpeg;base64,${picture.toString('base64')}` }] });
  await api('/notes', { ...empty, noteTitle: 'Zähler gelöscht', noteBody: '', trashed: true });
  await api('/reminders', { noteId: archived.id, title: 'Zählerstand ablesen', timezone: 'UTC', dueAtUtc: new Date(Date.now() + 26 * 3600e3).toISOString() });

  browser = await chromium.launch({ headless: true });
  const context = await browser.newContext({ viewport: { width: 412, height: 900 }, hasTouch: true, isMobile: true, locale: 'de-DE', serviceWorkers: 'block' });
  const session = await (await context.request.get(fixture.origin + '/api/auth/browser/session')).json();
  assert.ok((await context.request.post(fixture.origin + '/api/auth/browser/login', {
    data: credentials, headers: { 'X-CSRF-Token': session.csrfToken, Origin: fixture.origin }
  })).ok());
  const page = await context.newPage(); page.setDefaultTimeout(12000);
  const shot = name => process.env.SCREENSHOT_DIR ? page.screenshot({ path: `${process.env.SCREENSHOT_DIR}/${name}.png` }) : null;
  const ids = () => page.locator('app-notes .note-container[data-note-id]').evaluateAll(cards => cards.filter(card => card.getClientRects().length).map(card => Number(card.dataset.noteId)));
  const card = page.locator(`app-notes .note-container[data-note-id="${archived.id}"]`);

  await page.goto(fixture.origin);
  await page.locator(`app-notes .note-container[data-note-id="${active.id}"]`).waitFor();
  assert.deepEqual(await ids(), [active.id], 'the overview still hides the archive');

  await page.goto(`${fixture.origin}/?q=${encodeURIComponent('zähler')}`);
  await card.waitFor();
  assert.deepEqual(await ids(), [active.id, archived.id], 'search lists active notes, then archived ones, no Trash');
  assert.equal(await card.locator('.note-badge').count(), 1);
  await page.waitForTimeout(600);
  await shot('suche');

  await page.goto(`${fixture.origin}/reminders`);
  await card.waitFor();
  assert.deepEqual(await ids(), [archived.id], 'an archived note with a reminder is listed under Reminders');

  await page.waitForTimeout(600);
  await card.locator('.note-main').tap();
  const image = page.locator('app-notes .modal-container app-input .note-image img');
  await image.waitFor();
  await page.waitForTimeout(500);
  await image.tap();
  const viewer = page.locator('app-keep-image-viewer');
  const shown = viewer.locator('.kv-image');
  await shown.waitFor();
  await page.waitForTimeout(300);
  const width = async () => (await shown.boundingBox()).width;
  const fitted = await width();
  assert.ok(fitted > 400, `the image fills the screen width (${fitted})`);
  await shot('bild');

  // Pinch with two fingers, then drag with one.
  const cdp = await context.newCDPSession(page);
  const touch = (type, points) => cdp.send('Input.dispatchTouchEvent', { type, touchPoints: points.map(([x, y], id) => ({ x, y, id })) });
  await touch('touchStart', [[180, 450]]);
  await touch('touchStart', [[180, 450], [230, 450]]);
  for (let step = 1; step <= 5; step++) await touch('touchMove', [[180 - step * 10, 450], [230 + step * 10, 450]]);
  await touch('touchEnd', []);
  const pinched = await width();
  assert.ok(pinched > fitted * 2, `two fingers zoom in (${fitted} → ${pinched})`);
  await shot('zoom');
  const before = (await shown.boundingBox()).x;
  await touch('touchStart', [[200, 450]]);
  for (let step = 1; step <= 5; step++) await touch('touchMove', [[200 - step * 12, 450]]);
  await touch('touchEnd', []);
  assert.ok((await shown.boundingBox()).x < before - 30, 'one finger moves the enlarged image');
  assert.equal(await viewer.count(), 1, 'dragging does not close it');

  const doubleTap = async () => {
    for (let tap = 0; tap < 2; tap++) await page.touchscreen.tap(200, 450);
    await page.waitForTimeout(350);
  };
  await doubleTap();
  assert.ok(Math.abs(await width() - fitted) < 1, 'a double tap shows the whole image again');
  await doubleTap();
  assert.ok(await width() > fitted * 2, 'a double tap zooms in');

  // Escape (also sent by Android's Back button) closes the image, not the note.
  await page.keyboard.press('Escape');
  await viewer.waitFor({ state: 'detached' });
  assert.equal(await image.isVisible(), true, 'the note stays open');
  await image.tap();
  await viewer.locator('.kv-close').tap();
  await viewer.waitFor({ state: 'detached' });
  await image.tap();
  await shown.waitFor();
  await page.waitForTimeout(400);
  await page.touchscreen.tap(200, 880);
  await viewer.waitFor({ state: 'detached' });
  assert.equal(await image.isVisible(), true, 'a tap beside the image closes only the image');
  console.log('chromium: archived notes are found, images open full screen and zoom');
} finally { await browser?.close(); await fixture.close(); }
