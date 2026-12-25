// Fork tech-kev (SOF-106): every display setting belongs to the account
// (shared/ui-preferences.js), including the two upstream keeps per device.
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const ts = require('typescript');
const { BehaviorSubject } = require('rxjs');
const uiPreferences = require('../shared/ui-preferences');

const plain = value => JSON.parse(JSON.stringify(value));

function device(account, saved) {
  const storage = new Map(saved ? [['kept_user_preferences', JSON.stringify(saved)]] : []);
  const icons = [], sent = [];
  const user = { id: 1, token: 'token' };
  const auth = {
    isLocal: false, currentUser: user, defaultNoteColor: '', accessChanges$: new BehaviorSubject(user),
    get uiPreferences() { return account; },
    loadAccountPreferences: async () => {},
    updateAccountPreferences: async patch => { sent.push(plain(patch.uiPreferences)); Object.assign(account, patch.uiPreferences); }
  };
  const exports = {};
  vm.runInNewContext(ts.transpileModule(fs.readFileSync('src/app/services/user-preferences.service.ts', 'utf8'), {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, experimentalDecorators: true }
  }).outputText, {
    exports, console, localStorage: { getItem: key => storage.get(key) ?? null, setItem: (key, value) => storage.set(key, value) },
    require(name) {
      if (name === '@angular/core') return { Injectable: () => value => value };
      if (name === 'rxjs') return { BehaviorSubject };
      if (name === '../utils/brand-icons') return { applyBrandIcons: value => icons.push(value) };
      if (name.endsWith('/shared/ui-preferences')) return uiPreferences;
      return {};
    }
  });
  return { preferences: new exports.UserPreferencesService(auth), icons, sent };
}
const settled = () => new Promise(resolve => setImmediate(resolve));

test('"I\'m boring" and ticking from the overview are saved on the account and reach other devices', async () => {
  const account = {};
  const first = device(account);
  assert.equal(first.preferences.value.boringMode, false);
  assert.equal(first.preferences.value.tickChecklistFromOverview, true);
  first.preferences.update({ boringMode: true });
  first.preferences.update({ tickChecklistFromOverview: false });
  assert.equal(first.preferences.value.boringMode, true, 'a change applies at once');
  await settled();
  assert.equal(account.boringMode, true);
  assert.equal(account.tickChecklistFromOverview, false);
  assert.deepEqual(first.icons, [false, true]);

  const second = device(account);
  assert.equal(second.preferences.value.boringMode, true);
  assert.equal(second.preferences.value.tickChecklistFromOverview, false);
  assert.deepEqual(second.icons, [true]);
});

test('a choice from before settings were on the account is copied up once, and the account wins', async () => {
  const account = {};
  const phone = device(account, { useTwentyFourHourTime: true, moveCompletedChecklistItemsToBottom: true });
  await settled();
  assert.deepEqual(phone.sent, [{ useTwentyFourHourTime: true }], 'defaults are not copied');
  const other = device({ useTwentyFourHourTime: false }, { useTwentyFourHourTime: true });
  await settled();
  assert.deepEqual(other.sent, []);
  assert.equal(other.preferences.value.useTwentyFourHourTime, false);
});
