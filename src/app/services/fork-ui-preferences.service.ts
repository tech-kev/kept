import { Injectable } from '@angular/core';

/** Tag einer Erinnerungs-Vorgabe: heute, in n Tagen oder der nächste Wochentag (1 = Montag … 7 = Sonntag). */
export type ReminderPresetDay = 'today' | 'tomorrow' | 'day_after_tomorrow'
  | 'next_monday' | 'next_tuesday' | 'next_wednesday' | 'next_thursday' | 'next_friday' | 'next_saturday' | 'next_sunday';

export interface ReminderPreset {
  day: ReminderPresetDay;
  /** Uhrzeit als HH:MM (24 Stunden). */
  time: string;
}

export interface ReminderTimeSlots {
  morning: string;
  afternoon: string;
  evening: string;
}

export const REMINDER_PRESET_DAYS: ReminderPresetDay[] = ['today', 'tomorrow', 'day_after_tomorrow',
  'next_monday', 'next_tuesday', 'next_wednesday', 'next_thursday', 'next_friday', 'next_saturday', 'next_sunday'];

// Wie Google Keep: „Heute im Laufe des Tages“, „Morgen Vormittag“, „Nächsten Montag“.
const DEFAULT_PRESETS: ReminderPreset[] = [
  { day: 'today', time: '18:00' },
  { day: 'tomorrow', time: '08:00' },
  { day: 'next_monday', time: '08:00' }
];

const DEFAULT_TIME_SLOTS: ReminderTimeSlots = { morning: '08:00', afternoon: '13:00', evening: '18:00' };

/**
 * Fork tech-kev (SOF-83, SOF-88, SOF-106): Oberflächen-Einstellungen, die nur für
 * dieses Gerät gelten und im Browser gespeichert werden (wie das Geräte-Theme
 * im AuthService und das 24-Stunden-Format). Web und App lassen sich so
 * getrennt einstellen.
 */
@Injectable({ providedIn: 'root' })
export class ForkUiPreferencesService {
  private readonly searchFiltersKey = 'kept_show_search_filters';
  private readonly reminderPresetsKey = 'kept_reminder_presets';
  private readonly reminderTimeSlotsKey = 'kept_reminder_time_slots';
  private readonly reminderMoveToTopKey = 'kept_reminder_move_to_top';

  // Wie Google Keep standardmäßig ohne Filter-Button in der Suchleiste.
  showSearchFilters = this.read(this.searchFiltersKey, false);

  /** Die drei Zeilen unter „Später erinnern“ (SOF-106). */
  reminderPresets: ReminderPreset[] = this.readPresets();

  /** Tageszeiten im Dialog „Datum und Uhrzeit auswählen“ (SOF-106). */
  reminderTimeSlots: ReminderTimeSlots = this.readTimeSlots();

  /** Notiz nach oben schieben, wenn die Erinnerung auslöst – gilt für alle Erinnerungen, die hier gesetzt werden (SOF-106). */
  reminderMoveToTop = this.read(this.reminderMoveToTopKey, false);

  setShowSearchFilters(enabled: boolean) {
    this.showSearchFilters = enabled;
    try { localStorage.setItem(this.searchFiltersKey, JSON.stringify(enabled)); } catch {}
  }

  setReminderMoveToTop(enabled: boolean) {
    this.reminderMoveToTop = enabled;
    try { localStorage.setItem(this.reminderMoveToTopKey, JSON.stringify(enabled)); } catch {}
  }

  setReminderPreset(index: number, preset: ReminderPreset) {
    if (index < 0 || index >= DEFAULT_PRESETS.length || !isPreset(preset)) return;
    this.reminderPresets = this.reminderPresets.map((item, i) => i === index ? { ...preset } : item);
    try { localStorage.setItem(this.reminderPresetsKey, JSON.stringify(this.reminderPresets)); } catch {}
  }

  setReminderTimeSlot(slot: keyof ReminderTimeSlots, time: string) {
    if (!isTime(time)) return;
    this.reminderTimeSlots = { ...this.reminderTimeSlots, [slot]: time };
    try { localStorage.setItem(this.reminderTimeSlotsKey, JSON.stringify(this.reminderTimeSlots)); } catch {}
  }

  resetReminderDefaults() {
    this.reminderPresets = DEFAULT_PRESETS.map(preset => ({ ...preset }));
    this.reminderTimeSlots = { ...DEFAULT_TIME_SLOTS };
    try {
      localStorage.removeItem(this.reminderPresetsKey);
      localStorage.removeItem(this.reminderTimeSlotsKey);
    } catch {}
  }

  private read(key: string, fallback: boolean) {
    try {
      const value = JSON.parse(localStorage.getItem(key) ?? 'null');
      return typeof value === 'boolean' ? value : fallback;
    } catch {
      return fallback;
    }
  }

  private readPresets(): ReminderPreset[] {
    try {
      const value = JSON.parse(localStorage.getItem(this.reminderPresetsKey) ?? 'null');
      if (Array.isArray(value)) {
        return DEFAULT_PRESETS.map((fallback, index) => isPreset(value[index]) ? { day: value[index].day, time: value[index].time } : { ...fallback });
      }
    } catch {}
    return DEFAULT_PRESETS.map(preset => ({ ...preset }));
  }

  private readTimeSlots(): ReminderTimeSlots {
    try {
      const value = JSON.parse(localStorage.getItem(this.reminderTimeSlotsKey) ?? 'null');
      if (value && typeof value === 'object') {
        return {
          morning: isTime(value.morning) ? value.morning : DEFAULT_TIME_SLOTS.morning,
          afternoon: isTime(value.afternoon) ? value.afternoon : DEFAULT_TIME_SLOTS.afternoon,
          evening: isTime(value.evening) ? value.evening : DEFAULT_TIME_SLOTS.evening
        };
      }
    } catch {}
    return { ...DEFAULT_TIME_SLOTS };
  }
}

function isTime(value: unknown): value is string {
  return typeof value === 'string' && /^([01]\d|2[0-3]):[0-5]\d$/.test(value);
}

function isPreset(value: any): value is ReminderPreset {
  return !!value && REMINDER_PRESET_DAYS.includes(value.day) && isTime(value.time);
}
