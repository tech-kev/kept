// Fork tech-kev (SOF-86, SOF-87, SOF-91): Start mit großer lokaler Bibliothek und
// Speichern neuer Notizen, nachdem der Server ihre ID ersetzt hat.
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const ts = require('typescript');
const { createStore } = require('../test-support/workspace-store.cjs');

function loadClass(file, name) {
  const exports = {};
  const decorator = () => value => value;
  vm.runInNewContext(ts.transpileModule(fs.readFileSync(file, 'utf8'), {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, experimentalDecorators: true }
  }).outputText, { exports, console: { ...console, error() {} }, navigator: { onLine: true }, setTimeout, require(id) {
    if (id === '@angular/core') return { Injectable: decorator };
    if (id === '@capacitor/core') return { registerPlugin: () => ({}) };
    if (id.endsWith('/i18n/messages')) return require('../test-support/i18n.cjs');
    return {};
  } });
  return exports[name];
}
const Notes = loadClass('src/app/services/notes.service.ts', 'NotesService');
const deferred = () => { let resolve; const promise = new Promise(done => { resolve = done; }); return { promise, resolve }; };

async function serverFixture() {
  const store = createStore();
  const workspace = await store.ensureServerWorkspace('offline-start');
  const service = Object.create(Notes.prototype);
  Object.assign(service, {
    offlineStore: store, localNoteSyncIds: new Map(),
    offlineSync: { writesLocally: true, partition: workspace.partition, generation: workspace.generation,
      commit: (type, syncId, note) => store.commitMutation(workspace, type, syncId, note) },
    auth: { currentUser: { id: 1 }, defaultNoteColor: '' },
    canonicalizeNoteMedia: note => note, cachedOrLoadedNote: async () => undefined,
    prependNotesIntoList() {}, mergeNoteIntoList: note => { service.merged = note; }, refreshLocalReminderContent() {}
  });
  return { store, workspace, service };
}

test('a new note still saves after the server replaced its temporary ID (SOF-91)', async () => {
  const { store, workspace, service } = await serverFixture();
  const localId = await service.add({ syncId: 'note-dice', noteTitle: 'Würfel für game', noteBody: '', bgColor: '' });
  assert.ok(localId < 0, 'a new note starts with a temporary ID');
  // The server accepts the note and gives it its own ID.
  const [sent] = await store.listOutbox(workspace.partition);
  await store.reconcile(workspace, { sent: [sent], results: [{ ok: true, operationId: sent.operationId,
    canonical: { ...sent.payload, id: 501 } }] });
  assert.equal(await store.getNote(workspace.partition, localId), undefined);
  // The open editor still knows only the temporary ID.
  await service.update({ noteTitle: 'Würfel für game', noteBody: 'zwei Würfel' }, localId);
  const stored = await store.getNoteBySyncId(workspace.partition, 'note-dice');
  assert.equal(stored.id, 501);
  assert.equal(stored.noteBody, 'zwei Würfel');
  assert.equal(service.merged.id, 501, 'the overview gets the server ID, not the temporary one');
  assert.ok((await store.listOutbox(workspace.partition)).some(entry => entry.syncId === 'note-dice' && entry.payload.noteBody === 'zwei Würfel'));
});

test('an unknown note ID is still reported instead of saving somewhere else', async () => {
  const { service } = await serverFixture();
  await assert.rejects(service.update({ noteBody: 'x' }, -12345), /unavailable on this device/);
});

function publishFixture(listNotes) {
  const publications = [];
  const service = Object.create(Notes.prototype);
  Object.assign(service, { auth: { usesBrowserSession: false }, cachedNotesPublishVersion: 0, pendingCachedNoteIds: new Set(), pendingCachedContentIds: new Set(),
    offlineSync: { partition: 'server', generation: 'one', writesLocally: true }, offlineStore: { listNotes },
    withOptimisticNotes: notes => notes, publishNotes: notes => { publications.push(notes); service.notesList$.value = notes; },
    notesList$: { value: null }, mediaFillQueue: [], mediaFillFailedAt: new Map(), firstMediaNotes: 60, deferredMediaRun: 0 });
  return { service, publications };
}

test('the first overview is shown even while changes keep arriving (SOF-86)', async () => {
  let reads = 0, readsAtFirstShow = 0;
  const { service, publications } = publishFixture(async () => {
    const read = ++reads;
    // A sync or save reports a change during every one of the first ten reads.
    await new Promise(resolve => setImmediate(resolve));
    if (read <= 10) void service.publishCachedNotes('');
    await new Promise(resolve => setImmediate(resolve));
    return [{ id: 1, syncId: 's1', noteTitle: `Read ${read}` }];
  });
  service.hydrateOfflineNoteMedia = async note => note;
  const publish = service.publishNotes;
  service.publishNotes = notes => { readsAtFirstShow ||= reads; publish(notes); };
  await service.publishCachedNotes('');
  while (service.cachedNotesPublish) await service.cachedNotesPublish;
  assert.ok(readsAtFirstShow <= 3, `shown after ${readsAtFirstShow} reads, not after the changes stopped`);
  assert.equal(publications.at(-1)[0].noteTitle, `Read ${reads}`, 'the newest read wins');
});

test('reading the library never waits for images from the server (SOF-86)', async () => {
  const notes = Array.from({ length: 100 }, (_, index) => ({ id: index + 1, syncId: `s${index}`, sortOrder: 100 - index,
    images: [{ id: `i${index}`, dataUrl: `/api/uploads/images/${index}.jpg` }] }));
  const { service, publications } = publishFixture(async () => notes.map(note => ({ ...note })));
  let networkRequests = 0;
  const filled = [];
  Object.assign(service, {
    auth: { isLocal: false, usesBrowserSession: false, canonicalImageUrl: url => url, authenticatedImageUrl: url => `https://kept.test${url}`,
      prepareImageUrl: () => { networkRequests++; return new Promise(() => {}); } },
    offlineStore: { ...service.offlineStore, offlineMediaUrl: async (_partition, url) => url,
      getNotesBySyncIds: async (_partition, ids) => notes.filter(note => ids.includes(note.syncId)) },
    fillMissingNoteMedia: list => filled.push(...list)
  });
  await service.publishCachedNotes('');
  assert.equal(networkRequests, 0);
  assert.equal(publications[0].length, 100, 'all notes are shown at once');
  assert.ok(filled.length > 0, 'missing images are fetched afterwards');
  assert.deepEqual(filled.map(note => note.syncId), filled.map(note => note.syncId).slice().sort((a, b) => Number(a.slice(1)) - Number(b.slice(1))),
    'in display order');
});
