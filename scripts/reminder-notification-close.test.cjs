// Fork tech-kev: Mitteilungen gelöschter Notizen werden gesammelt geschlossen,
// statt pro Notiz den Service Worker abzufragen (Abfragesturm in Chrome auf macOS).
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const ts = require('typescript');
const rx = require('rxjs');

function deferred() {
  let resolve, reject;
  const promise = new Promise((res, rej) => { resolve = res; reject = rej; });
  return { promise, resolve, reject };
}

function swNotification(data) {
  return { data, closed: false, close() { this.closed = true; } };
}

function harness({ serviceWorker = true, registrations = 1 } = {}) {
  const errors = [];
  const calls = { getRegistrations: 0, getNotifications: [] };
  // Hooks: getRegistrations(call) / getNotifications(index, call) ersetzen das Standardverhalten.
  const state = { notifications: [], getRegistrations: null, getNotifications: null };
  const regs = Array.from({ length: registrations }, (_, index) => {
    calls.getNotifications[index] = 0;
    return {
      async getNotifications() {
        calls.getNotifications[index] += 1;
        if (state.getNotifications) return state.getNotifications(index, calls.getNotifications[index]);
        return state.notifications;
      }
    };
  });
  const navigator = {};
  if (serviceWorker) {
    navigator.serviceWorker = {
      addEventListener() {},
      async getRegistrations() {
        calls.getRegistrations += 1;
        if (state.getRegistrations) return state.getRegistrations(calls.getRegistrations);
        return regs;
      }
    };
  }
  const testConsole = { ...console, error: (...args) => errors.push(args), warn() {} };
  const exports = {};
  const source = ts.transpileModule(fs.readFileSync('src/app/services/reminder.service.ts', 'utf8'), {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, experimentalDecorators: true }
  }).outputText;
  vm.runInNewContext(source, { exports, window: {}, navigator, console: testConsole, setTimeout, clearTimeout,
    require(name) {
      if (name.endsWith('/i18n/messages')) return require('../test-support/i18n.cjs');
      if (name === '@angular/core') return { Injectable: () => target => target };
      if (name === '@capacitor/core') return { Capacitor: { getPlatform: () => 'web' }, registerPlugin: () => ({}) };
      if (name === 'rxjs') return rx;
      if (name.endsWith('/environment')) return { environment: { apiUrl: '/api' } };
      if (name.endsWith('/note-html')) return { sanitizeNoteHtml: value => value, createNoteHtmlContainer: () => ({}) };
      if (name.endsWith('/uuid')) return { createUuid: () => 'test-id' };
      throw new Error(`Unexpected dependency: ${name}`);
    }
  });
  const auth = { accessChanges$: new rx.Subject(), isLocal: false };
  const offlineSync = { cacheChanged$: new rx.Subject() };
  const nativeWorkspace = { occurrences$: new rx.Subject(), capabilities$: new rx.BehaviorSubject(null) };
  const service = new exports.ReminderService({}, auth, {}, {}, offlineSync, {}, nativeWorkspace, {}, { run: callback => callback() });
  return { service, calls, state, errors, regs };
}

async function settle(service) {
  for (let i = 0; i < 3; i++) {
    await service.notificationCloseRun;
    await new Promise(resolve => setImmediate(resolve));
  }
}

test('5.000 gelöschte Notizen fragen die Mitteilungen nur einmal pro Registration ab', async () => {
  const h = harness({ registrations: 2 });
  h.state.notifications = [swNotification({ noteId: 4711 }), swNotification({ noteId: 999999 })];
  const notes = Array.from({ length: 5000 }, (_, index) => ({ id: index + 1, trashed: true }));
  notes.push({ id: 4711, trashed: true });
  h.service.updateNoteLifecycle(notes);
  await settle(h.service);
  assert.equal(h.calls.getRegistrations, 1);
  assert.deepEqual(h.calls.getNotifications, [1, 1]);
  assert.equal(h.state.notifications[0].closed, true);
  assert.equal(h.state.notifications[1].closed, false);

  // Erneutes Veröffentlichen derselben Notizen fragt nicht noch einmal ab.
  h.service.updateNoteLifecycle(notes);
  await settle(h.service);
  assert.equal(h.calls.getRegistrations, 1);
});

test('nur passende Mitteilungen werden geschlossen, über noteId und über reminderId', async () => {
  const h = harness();
  h.service.reminders$.next([
    { id: 10, noteId: 5, status: 'fired' },
    { id: 11, noteId: 6, status: 'fired' }
  ]);
  const displayed10 = swNotification({}), displayed11 = swNotification({});
  h.service.displayedNotifications.set(10, displayed10);
  h.service.displayedNotifications.set(11, displayed11);
  const byNote = swNotification({ noteId: 5 });
  const byReminder = swNotification({ reminderId: 10 });
  const otherReminder = swNotification({ reminderId: 11 });
  const otherNote = swNotification({ noteId: 6 });
  const withoutData = swNotification(undefined);
  const all = [byNote, byReminder, otherReminder, otherNote, withoutData];
  h.state.notifications = all;
  h.service.updateNoteLifecycle([{ id: 5, trashed: true }, { id: 6 }]);
  assert.equal(displayed10.closed, true);
  assert.equal(h.service.displayedNotifications.has(10), false);
  await settle(h.service);
  assert.deepEqual(all.map(item => item.closed), [true, true, false, false, false]);
  assert.equal(displayed11.closed, false);
  assert.equal(h.service.displayedNotifications.has(11), true);
});

test('IDs, die während eines laufenden Durchlaufs dazukommen, folgen im nächsten Durchlauf', async () => {
  const h = harness({ registrations: 2 });
  const notifications = [1, 2, 3].map(noteId => swNotification({ noteId }));
  h.state.notifications = notifications;
  const first = deferred();
  h.state.getRegistrations = call => (call === 1 ? first.promise : h.regs);
  h.service.markNoteInactive(1);
  h.service.markNoteInactive(2);
  h.service.updateNoteLifecycle([{ id: 3, trashed: true }]);
  assert.equal(h.calls.getRegistrations, 1);
  first.resolve(h.regs);
  await settle(h.service);
  assert.equal(h.calls.getRegistrations, 2);
  assert.deepEqual(h.calls.getNotifications, [2, 2]);
  assert.deepEqual(notifications.map(item => item.closed), [true, true, true]);
});

test('ein Fehler in getNotifications() blockiert den nächsten Durchlauf nicht', async () => {
  const h = harness();
  const first = swNotification({ noteId: 1 }), second = swNotification({ noteId: 2 });
  h.state.notifications = [first, second];
  h.state.getNotifications = (index, call) => {
    if (call === 1) throw new Error('getNotifications failed');
    return h.state.notifications;
  };
  h.service.markNoteInactive(1);
  await settle(h.service);
  assert.equal(h.errors.length, 1);
  assert.equal(h.service.notificationCloseRun, undefined);
  h.service.markNoteInactive(2);
  await settle(h.service);
  assert.equal(h.calls.getNotifications[0], 2);
  assert.equal(first.closed, false);
  assert.equal(second.closed, true);
});

test('eine Notiz, die vor der Verarbeitung wieder aktiv wird, behält ihre Mitteilung', async () => {
  const h = harness();
  h.service.reminders$.next([{ id: 20, noteId: 2, status: 'fired' }]);
  const kept = swNotification({ noteId: 2 }), keptByReminder = swNotification({ reminderId: 20 });
  const closed = swNotification({ noteId: 1 });
  h.state.notifications = [closed, kept, keptByReminder];
  const first = deferred();
  h.state.getRegistrations = call => (call === 1 ? first.promise : h.regs);
  h.service.markNoteInactive(1);
  h.service.updateNoteLifecycle([{ id: 2, trashed: true }]);
  h.service.updateNoteLifecycle([{ id: 2, trashed: false }]);
  first.resolve(h.regs);
  await settle(h.service);
  assert.equal(closed.closed, true);
  assert.equal(kept.closed, false);
  assert.equal(keptByReminder.closed, false);
});

test('ohne Service-Worker-Unterstützung werden nur die eigenen Mitteilungen geschlossen', async () => {
  const h = harness({ serviceWorker: false });
  h.service.reminders$.next([{ id: 30, noteId: 3, status: 'fired' }]);
  const displayed = swNotification({});
  h.service.displayedNotifications.set(30, displayed);
  h.service.updateNoteLifecycle([{ id: 3, trashed: true }]);
  await settle(h.service);
  assert.equal(displayed.closed, true);
  assert.equal(h.errors.length, 0);
});

test('archivierte Notizen behalten Mitteilung und Wecker', async () => {
  const h = harness();
  h.service.reminders$.next([{ id: 40, noteId: 4, status: 'pending', dueAtUtc: new Date(Date.now() + 3600e3).toISOString() }]);
  const shown = swNotification({ noteId: 4 });
  h.state.notifications = [shown];
  h.service.updateNoteLifecycle([{ id: 4, archived: true, trashed: false }]);
  h.service.schedulePendingReminders(h.service.reminders$.value);
  await settle(h.service);
  assert.equal(shown.closed, false);
  assert.equal(h.service.reminderTimers.size, 1);
  h.service.reminderTimers.forEach(timer => clearTimeout(timer));
});
