// Fork tech-kev (SOF-106): Oberflächen-Einstellungen, die am Konto hängen und auf
// allen Geräten gleich sind. Server und Frontend nutzen dieselben Regeln.
//
// Gespeichert als JSON in users.uiPreferences und als Teil der synchronisierten
// Konto-Einstellungen (Ressource „preferences“). Unbekannte oder ungültige
// Werte werden verworfen, fehlende Werte haben feste Standardwerte.

const TEXT_SIZES = ['compact', 'default', 'large', 'extra-large', 'huge'];
const PRESET_DAYS = ['today', 'tomorrow', 'day_after_tomorrow',
  'next_monday', 'next_tuesday', 'next_wednesday', 'next_thursday', 'next_friday', 'next_saturday', 'next_sunday'];
const isTime = value => typeof value === 'string' && /^([01]\d|2[0-3]):[0-5]\d$/.test(value);
const isBoolean = value => typeof value === 'boolean';

const UI_PREFERENCE_DEFAULTS = Object.freeze({
  useTwentyFourHourTime: false,
  moveCompletedChecklistItemsToBottom: true,
  richLinkPreviews: true,
  notePreviewTextSize: 'default',
  showSearchFilters: false,
  reminderPresets: [
    { day: 'today', time: '18:00' },
    { day: 'tomorrow', time: '08:00' },
    { day: 'next_monday', time: '08:00' }
  ],
  reminderTimeSlots: { morning: '08:00', afternoon: '13:00', evening: '18:00' },
  reminderMoveToTop: false,
  tickChecklistFromOverview: true,
  boringMode: false
});

const VALIDATORS = {
  useTwentyFourHourTime: isBoolean,
  moveCompletedChecklistItemsToBottom: isBoolean,
  richLinkPreviews: isBoolean,
  notePreviewTextSize: value => TEXT_SIZES.includes(value),
  showSearchFilters: isBoolean,
  reminderPresets: value => Array.isArray(value) && value.length === 3
    && value.every(item => item && PRESET_DAYS.includes(item.day) && isTime(item.time)),
  reminderTimeSlots: value => !!value && typeof value === 'object'
    && ['morning', 'afternoon', 'evening'].every(slot => isTime(value[slot])),
  reminderMoveToTop: isBoolean,
  tickChecklistFromOverview: isBoolean,
  boringMode: isBoolean
};

function clean(key, value) {
  if (key === 'reminderPresets') return value.map(item => ({ day: item.day, time: item.time }));
  if (key === 'reminderTimeSlots') return { morning: value.morning, afternoon: value.afternoon, evening: value.evening };
  return value;
}

/** Nur gültige, bekannte Werte; nichts wird mit Standardwerten aufgefüllt. */
function normalizeUiPreferences(value) {
  let parsed = value;
  if (typeof value === 'string') {
    try { parsed = JSON.parse(value); } catch { return {}; }
  }
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return {};
  const result = {};
  for (const [key, valid] of Object.entries(VALIDATORS)) {
    if (parsed[key] !== undefined && valid(parsed[key])) result[key] = clean(key, parsed[key]);
  }
  return result;
}

/**
 * Prüft eine Änderung. Fehler bei ungültigen Werten. Unbekannte Schlüssel werden
 * verworfen: Die App bringt ihr eigenes Frontend mit und kann neuer sein als der
 * Server. Würde der Server sie ablehnen, hinge der ganze Abgleich der Einstellungen
 * (auch Sprache und Design) fest.
 */
function validateUiPreferencesPatch(patch) {
  if (!patch || typeof patch !== 'object' || Array.isArray(patch)) return { ok: false, error: 'uiPreferences must be an object.' };
  for (const [key, value] of Object.entries(patch)) {
    const valid = VALIDATORS[key];
    if (valid && !valid(value)) return { ok: false, error: `Invalid value for ${key}.` };
  }
  return { ok: true, value: normalizeUiPreferences(patch) };
}

/** Gespeicherte Werte mit den Standardwerten aufgefüllt. */
function resolveUiPreferences(value) {
  return { ...JSON.parse(JSON.stringify(UI_PREFERENCE_DEFAULTS)), ...normalizeUiPreferences(value) };
}

module.exports = { UI_PREFERENCE_DEFAULTS, normalizeUiPreferences, validateUiPreferencesPatch, resolveUiPreferences };
