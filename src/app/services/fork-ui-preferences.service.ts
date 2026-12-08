import { Injectable } from '@angular/core';
import { UI_PREFERENCE_DEFAULTS, type ReminderPreset, type ReminderPresetDay, type ReminderTimeSlots } from '../../../shared/ui-preferences';
import { UserPreferencesService } from './user-preferences.service';

export type { ReminderPreset, ReminderPresetDay, ReminderTimeSlots };

export const REMINDER_PRESET_DAYS: ReminderPresetDay[] = ['today', 'tomorrow', 'day_after_tomorrow',
  'next_monday', 'next_tuesday', 'next_wednesday', 'next_thursday', 'next_friday', 'next_saturday', 'next_sunday'];

/**
 * Fork tech-kev (SOF-83, SOF-88, SOF-106): Zugriff auf die Oberflächen-Einstellungen
 * des Forks. Gespeichert werden sie am Konto (UserPreferencesService, uiPreferences)
 * und sind damit auf allen Geräten gleich.
 */
@Injectable({ providedIn: 'root' })
export class ForkUiPreferencesService {
  constructor(private preferences: UserPreferencesService) {}

  /** Filter-Button in der Suchleiste (wie Google Keep standardmäßig aus). */
  get showSearchFilters() { return this.preferences.ui.showSearchFilters; }

  /** Die drei Zeilen unter „Später erinnern“. */
  get reminderPresets(): ReminderPreset[] { return this.preferences.ui.reminderPresets; }

  /** Tageszeiten im Dialog „Datum und Uhrzeit auswählen“. */
  get reminderTimeSlots(): ReminderTimeSlots { return this.preferences.ui.reminderTimeSlots; }

  /** Notiz nach oben schieben, wenn eine Erinnerung auslöst. */
  get reminderMoveToTop() { return this.preferences.ui.reminderMoveToTop; }

  setShowSearchFilters(enabled: boolean) {
    void this.preferences.updateUi({ showSearchFilters: enabled });
  }

  setReminderPreset(index: number, preset: ReminderPreset) {
    if (index < 0 || index >= this.reminderPresets.length) return;
    void this.preferences.updateUi({ reminderPresets: this.reminderPresets.map((item, i) => i === index ? { ...preset } : item) });
  }

  setReminderTimeSlot(slot: keyof ReminderTimeSlots, time: string) {
    void this.preferences.updateUi({ reminderTimeSlots: { ...this.reminderTimeSlots, [slot]: time } });
  }

  setReminderMoveToTop(enabled: boolean) {
    void this.preferences.updateUi({ reminderMoveToTop: enabled });
  }

  resetReminderDefaults() {
    void this.preferences.updateUi({
      reminderPresets: UI_PREFERENCE_DEFAULTS.reminderPresets.map(preset => ({ ...preset })),
      reminderTimeSlots: { ...UI_PREFERENCE_DEFAULTS.reminderTimeSlots }
    });
  }
}
