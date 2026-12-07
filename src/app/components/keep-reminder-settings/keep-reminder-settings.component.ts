import { Component } from '@angular/core';
import { uiLocale, uiText } from 'src/app/i18n/messages';
import { ForkAccountPreferencesService } from 'src/app/services/fork-account-preferences.service';
import { ForkUiPreferencesService, REMINDER_PRESET_DAYS, ReminderPresetDay, ReminderTimeSlots } from 'src/app/services/fork-ui-preferences.service';

/**
 * Fork tech-kev (SOF-106): Einstellungen für „Später erinnern“ (drei Vorschläge)
 * und die Tageszeiten im Dialog „Datum und Uhrzeit auswählen“. Gilt nur für
 * dieses Gerät, wie das 24-Stunden-Format. „Notiz nach oben schieben“ hängt am Konto
 * (ForkAccountPreferencesService).
 */
@Component({
  selector: 'app-keep-reminder-settings',
  templateUrl: './keep-reminder-settings.component.html',
  standalone: false
})
export class KeepReminderSettingsComponent {
  readonly days = REMINDER_PRESET_DAYS;
  readonly slots: Array<{ key: keyof ReminderTimeSlots; label: string }> = [
    { key: 'morning', label: 'keep_reminder.morning' },
    { key: 'afternoon', label: 'keep_reminder.afternoon' },
    { key: 'evening', label: 'keep_reminder.evening' }
  ];

  constructor(public forkUi: ForkUiPreferencesService, public account: ForkAccountPreferencesService) {}

  dayLabel(day: ReminderPresetDay) {
    switch (day) {
      case 'today': return uiText('keep_reminder.today');
      case 'tomorrow': return uiText('keep_reminder.tomorrow');
      case 'day_after_tomorrow': return uiText('keep_reminder.day_after_tomorrow');
      default: {
        const weekday = REMINDER_PRESET_DAYS.indexOf(day) - 2; // next_monday = 1 … next_sunday = 7
        const name = new Intl.DateTimeFormat(uiLocale(), { weekday: 'long' }).format(new Date(2024, 0, 7 + (weekday % 7), 12));
        return uiText('keep_reminder.next_weekday', { day: name });
      }
    }
  }

  setDay(index: number, day: string) {
    const preset = this.forkUi.reminderPresets[index];
    this.forkUi.setReminderPreset(index, { ...preset, day: day as ReminderPresetDay });
  }

  setTime(index: number, time: string) {
    const preset = this.forkUi.reminderPresets[index];
    if (time) this.forkUi.setReminderPreset(index, { ...preset, time: time.slice(0, 5) });
  }

  setSlot(slot: keyof ReminderTimeSlots, time: string) {
    if (time) this.forkUi.setReminderTimeSlot(slot, time.slice(0, 5));
  }
}
