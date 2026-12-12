// Fork tech-kev: erzeugt die Screenshots für README.md (Web, englisch) und
// apps/android/README.md (App, deutsch) aus dem aktuellen Stand.
//
// Voraussetzungen:
//   npm run translations:prepare && npx ng build --configuration development
//   node apps/android/scripts/prepare-web.mjs        (App-Schicht nach apps/android/www)
// Aufruf:
//   node scripts/readme-screenshots.mjs [web|app ...]
// Ohne Browser-Download: KEPT_CHROMIUM=/pfad/zu/chrome-headless-shell
//
// Die App-Ansicht ist das Frontend mit der Android-Schicht aus apps/android/www
// in einem Telefon-Viewport. Capacitor meldet dabei „android“ (Stub für
// window.androidBridge), native Plugins gibt es nicht.
import { existsSync, mkdirSync, readFileSync, statSync } from 'node:fs';
import { extname, join, resolve, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { chromium } from 'playwright';
import { startFixture } from '../test-support/session-fixture.cjs';

const repoRoot = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const outDir = join(repoRoot, 'screenshots');
const appWww = join(repoRoot, 'apps/android/www');
const targets = process.argv.slice(2).length ? process.argv.slice(2) : ['web', 'app'];
mkdirSync(outDir, { recursive: true });

const drawingSvg = `<svg xmlns="http://www.w3.org/2000/svg" width="400" height="300" viewBox="0 0 400 300">
  <g fill="none" stroke-linecap="round" stroke-linejoin="round">
    <path d="M40 240 L130 110 L185 175 L245 80 L360 240 Z" fill="#c8d8c0" stroke="#3d5a40" stroke-width="5"/>
    <path d="M245 80 L222 113 L240 108 L258 120 L268 113 Z" fill="#fff" stroke="#3d5a40" stroke-width="4"/>
    <circle cx="320" cy="70" r="26" fill="#ffd36b" stroke="#e0a100" stroke-width="4"/>
    <path d="M30 255 C110 245 290 265 370 252" stroke="#4a7fb0" stroke-width="5"/>
    <path d="M60 275 C140 268 260 282 340 272" stroke="#4a7fb0" stroke-width="4" opacity=".7"/>
  </g>
</svg>`;

// Inhalte je Sprache. Farben aus shared/note-palette.json, Hintergründe aus bgImages.
const content = {
  en: {
    language: 'en',
    labels: ['Travel', 'Recipes', 'Family', 'Work'],
    notes: [
      { title: 'Groceries', pinned: true, color: '#e6f4d7', bg: 'groceries', items: [['Oat milk', false], ['Lemons', false], ['Fresh basil', false], ['Spaghetti', false], ['Coffee beans', true], ['Bread', true]] },
      { title: 'Norway road trip', pinned: true, color: '#d2e3fc', label: 'Travel', body: 'Ferry from Kiel on Friday at 2 pm.<br><br>• Geirangerfjord<br>• Trollstigen<br>• Lofoten, if the weather holds' },
      { title: 'Dentist', color: '#fff8b8', body: 'Bring the insurance card.', reminder: { days: 1, hour: 9 } },
      { title: 'Sketch for the photo book', color: '#fddcbb', drawing: true },
      { title: 'Lemon pasta', color: '#fef7cc', label: 'Recipes', body: '200 g spaghetti, 1 lemon, parmesan, butter, black pepper.<br>Ready in 15 minutes.' },
      { title: 'Weekend ideas', color: '', body: 'Farmers market on Saturday morning, then a long walk along the river. Sunday: finally fix the bike.' },
      { title: 'Gift ideas', color: '#fdcfe8', label: 'Family', items: [['Puzzle for Mia', false], ['Cookbook for Dad', false], ['Wool socks for Grandma', false], ['Board game for the kids', false], ['Concert tickets', true]] },
      { title: 'Guest Wi-Fi', color: '#e8d7ff', body: 'Network: Homelab-Guest<br>Password: sunflower-42' },
      { title: 'Sprint review', color: '#cbf0f8', label: 'Work', body: 'Demo the new widget, collect feedback on the search filters, plan the next release.' },
      { title: 'Books to read', color: '', items: [['Project Hail Mary', true], ['The Overstory', false], ['Piranesi', false], ['Klara and the Sun', false], ['The Goldfinch', true]] }
    ],
    openNote: { light: 'Gift ideas', dark: 'Books to read' }
  },
  de: {
    language: 'de',
    labels: ['Reisen', 'Rezepte', 'Familie', 'Arbeit'],
    notes: [
      { title: 'Einkaufsliste', pinned: true, color: '#e6f4d7', bg: 'groceries', items: [['Hafermilch', false], ['Zitronen', false], ['Frisches Basilikum', false], ['Spaghetti', false], ['Kaffeebohnen', true], ['Brot', true]] },
      { title: 'Roadtrip Norwegen', pinned: true, color: '#d2e3fc', label: 'Reisen', body: 'Fähre ab Kiel am Freitag um 14 Uhr.<br><br>• Geirangerfjord<br>• Trollstigen<br>• Lofoten, wenn das Wetter hält' },
      { title: 'Zahnarzt', color: '#fff8b8', body: 'Versichertenkarte mitnehmen.', reminder: { days: 1, hour: 9 } },
      { title: 'Skizze fürs Fotobuch', color: '#fddcbb', drawing: true },
      { title: 'Zitronen-Pasta', color: '#fef7cc', label: 'Rezepte', body: '200 g Spaghetti, 1 Zitrone, Parmesan, Butter, schwarzer Pfeffer.<br>In 15 Minuten fertig.' },
      { title: 'Ideen fürs Wochenende', color: '', body: 'Samstag früh auf den Wochenmarkt, danach lange am Fluss spazieren. Sonntag endlich das Fahrrad reparieren.' },
      { title: 'Geschenkideen', color: '#fdcfe8', label: 'Familie', items: [['Puzzle für Mia', false], ['Kochbuch für Papa', false], ['Wollsocken für Oma', false], ['Brettspiel für die Kinder', false], ['Konzertkarten', true]] },
      { title: 'Gäste-WLAN', color: '#e8d7ff', body: 'Netz: Homelab-Gast<br>Passwort: sonnenblume-42' },
      { title: 'Sprint-Review', color: '#cbf0f8', label: 'Arbeit', body: 'Neues Widget zeigen, Feedback zu den Suchfiltern sammeln, nächstes Release planen.' },
      { title: 'Bücher', color: '', items: [['Der Astronaut', true], ['Die Wurzeln des Lebens', false], ['Piranesi', false], ['Klara und die Sonne', false], ['Der Distelfink', true]] }
    ],
    openNote: { light: 'Geschenkideen', dark: 'Bücher' }
  }
};

const mime = { '.js': 'text/javascript', '.css': 'text/css', '.html': 'text/html', '.json': 'application/json',
  '.png': 'image/png', '.svg': 'image/svg+xml', '.woff2': 'font/woff2', '.ico': 'image/x-icon', '.webmanifest': 'application/manifest+json' };

async function seed(fixture, set, drawingPng) {
  const credentials = { username: 'kevin', password: 'readme-screenshots-password' };
  let token;
  async function api(path, body, method = body ? 'POST' : 'GET') {
    const response = await fetch(fixture.origin + '/api' + path, {
      method,
      headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}) },
      body: body ? JSON.stringify(body) : undefined
    });
    if (!response.ok) throw new Error(`${method} ${path}: ${response.status} ${await response.text()}`);
    return response.status === 204 ? null : response.json();
  }
  await api('/setup/admin', credentials);
  const session = await api('/auth/login', credentials);
  token = session.token;
  await api('/users/me/mark-demo-notes-created', {});
  await api('/users/me/preferences', { language: set.language }, 'PATCH');
  // Gespeicherte Sitzung der App (gk_session) wie nach einem Login in der App,
  // mit gesetztem Demo-Flag, sonst legt das Frontend Beispielinhalte an.
  const user = await api('/users/me/preferences');
  const appSession = { ...user, token, demoNotesCreatedAt: user.demoNotesCreatedAt || new Date().toISOString() };
  // Zeichnungen speichert der Server nur als hochgeladene Bilddatei.
  const form = new FormData();
  form.append('image', new Blob([drawingPng], { type: 'image/png' }), 'sketch.png');
  const uploaded = await (await fetch(fixture.origin + '/api/uploads/images', {
    method: 'POST', headers: { Authorization: `Bearer ${token}` }, body: form })).json();
  const labels = {};
  for (const name of set.labels) labels[name] = await api('/labels/find-or-create', { name });
  // Umgekehrt anlegen: die zuletzt angelegte Notiz steht oben.
  for (const note of [...set.notes].reverse()) {
    const created = await api('/notes', {
      noteTitle: note.title,
      noteBody: note.body || '',
      bgColor: note.color,
      bgImage: note.bg ? `url(/assets/images/backgrounds/${note.bg}.svg)` : '',
      isCbox: !!note.items,
      checkBoxes: (note.items || []).map(([data, done], index) => ({ id: index + 1, data, done })),
      images: note.drawing ? [{ id: 'drawing', dataUrl: uploaded.url, name: 'Sketch|bg:dots', placement: 'top' }] : [],
      labels: note.label ? [{ ...labels[note.label], added: true }] : [],
      pinned: !!note.pinned, archived: false, trashed: false
    });
    if (note.reminder) {
      const due = new Date();
      due.setDate(due.getDate() + note.reminder.days);
      due.setHours(note.reminder.hour, 0, 0, 0);
      await api('/reminders', { noteId: created.id, dueAtUtc: due.toISOString(), timezone: 'Europe/Berlin' });
    }
  }
  return { credentials, session: appSession, api };
}

async function setTheme(page, api, theme) {
  await api('/users/me/preferences', { theme, followSystemTheme: false }, 'PATCH');
  await page.evaluate(theme => localStorage.setItem('kept_device_theme', JSON.stringify({ theme, followSystemTheme: false })), theme);
}

async function settle(page) {
  await page.locator('app-notes [data-note-id]').first().waitFor();
  await page.evaluate(async () => { await document.fonts.ready; window.scrollTo(0, 0); });
  // Das Masonry-Raster misst beim ersten Aufbau teils vor den Schriften; ein Resize richtet es neu aus.
  const size = page.viewportSize();
  await page.setViewportSize({ width: size.width + 1, height: size.height });
  await page.setViewportSize(size);
  await page.waitForTimeout(900);
}

async function shoot(page, name) {
  await page.screenshot({ path: join(outDir, name) });
  console.log('screenshots/' + name);
}

async function web(browser, drawingPng) {
  const fixture = await startFixture({ env: { TZ: 'Europe/Berlin' } });
  try {
    const set = content.en;
    const { credentials, api } = await seed(fixture, set, drawingPng);
    const context = await browser.newContext({ viewport: { width: 1440, height: 900 }, deviceScaleFactor: 1.5,
      serviceWorkers: 'block', locale: 'en-GB', timezoneId: 'Europe/Berlin' });
    const csrf = await (await context.request.get(fixture.origin + '/api/auth/browser/session')).json();
    const login = await context.request.post(fixture.origin + '/api/auth/browser/login', {
      data: credentials, headers: { 'X-CSRF-Token': csrf.csrfToken, Origin: fixture.origin } });
    if (!login.ok()) throw new Error('Browser-Login fehlgeschlagen: ' + await login.text());
    await context.addInitScript(() => localStorage.setItem('kept_notification_permission_prompt_dismissed', '1'));
    const page = await context.newPage();
    await page.goto(fixture.origin);
    for (const theme of ['light', 'dark']) {
      await setTheme(page, api, theme);
      await page.reload();
      await settle(page);
      await shoot(page, `web-${theme}.png`);
    }
    await setTheme(page, api, 'light');
    await page.reload();
    await settle(page);
    await page.locator('app-notes [data-note-id]', { hasText: set.openNote.light }).first().click();
    await page.waitForTimeout(900);
    await shoot(page, 'web-editor.png');
    await context.close();
  } finally {
    await fixture.close();
  }
}

async function app(browser, drawingPng) {
  if (!existsSync(join(appWww, 'index.html'))) throw new Error('apps/android/www fehlt: node apps/android/scripts/prepare-web.mjs');
  const fixture = await startFixture({ env: { TZ: 'Europe/Berlin' } });
  try {
    const set = content.de;
    const { session, api } = await seed(fixture, set, drawingPng);
    const context = await browser.newContext({
      viewport: { width: 412, height: 892 }, deviceScaleFactor: 2.5, isMobile: true, hasTouch: true,
      userAgent: 'Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Mobile Safari/537.36',
      serviceWorkers: 'block', locale: 'de-DE', timezoneId: 'Europe/Berlin'
    });
    // Frontend aus apps/android/www ausliefern, die API kommt weiter vom Testserver.
    await context.route(url => new URL(url).origin === fixture.origin && !new URL(url).pathname.startsWith('/api/'), route => {
      const pathname = decodeURIComponent(new URL(route.request().url()).pathname);
      let file = join(appWww, pathname);
      if (!file.startsWith(appWww) || !existsSync(file) || statSync(file).isDirectory()) {
        if (extname(pathname)) return route.continue();
        file = join(appWww, 'index.html');
      }
      return route.fulfill({ body: readFileSync(file), contentType: mime[extname(file)] || 'application/octet-stream' });
    });
    await context.addInitScript(({ origin, session }) => {
      window.androidBridge = { postMessage() {} };
      window.KEPT_API_URL = origin;
      if (!localStorage.getItem('gk_session')) localStorage.setItem('gk_session', JSON.stringify(session));
      localStorage.setItem('kept_notification_permission_prompt_dismissed', '1');
    }, { origin: fixture.origin, session });
    const page = await context.newPage();
    page.on('pageerror', error => console.warn('[app] ' + error.message));
    await page.goto(fixture.origin);
    for (const theme of ['light', 'dark']) {
      await setTheme(page, api, theme);
      await page.reload();
      await settle(page);
      await shoot(page, `app-${theme}.png`);
    }
    for (const theme of ['light', 'dark']) {
      await setTheme(page, api, theme);
      await page.reload();
      await settle(page);
      await page.locator('app-notes [data-note-id]', { hasText: set.openNote[theme] }).first().click();
      await page.waitForTimeout(1200);
      await shoot(page, `app-editor-${theme}.png`);
      // Die App merkt sich die offene Notiz; ohne Schließen öffnet sie nach dem Neuladen wieder.
      await page.locator('app-input .mobile-compose-mode .mobile-icon.back').first().click();
      await page.waitForTimeout(600);
    }
    await setTheme(page, api, 'light');
    await page.reload();
    await settle(page);
    await page.locator('app-navbar .menu-icon').first().click();
    await page.waitForTimeout(900);
    await shoot(page, 'app-drawer.png');
    await context.close();
  } finally {
    await fixture.close();
  }
}

const browser = await chromium.launch({ headless: true, ...(process.env.KEPT_CHROMIUM ? { executablePath: process.env.KEPT_CHROMIUM } : {}) });
let drawingPng;
try {
  const page = await browser.newPage({ viewport: { width: 400, height: 300 } });
  await page.setContent(`<body style="margin:0;background:transparent">${drawingSvg}</body>`);
  drawingPng = await page.screenshot({ omitBackground: true });
  await page.close();
  if (targets.includes('web')) await web(browser, drawingPng);
  if (targets.includes('app')) await app(browser, drawingPng);
} finally {
  await browser.close();
}
