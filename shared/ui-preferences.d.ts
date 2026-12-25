export type NotePreviewTextSize = 'compact' | 'default' | 'large' | 'extra-large' | 'huge';
export type ReminderPresetDay = 'today' | 'tomorrow' | 'day_after_tomorrow'
  | 'next_monday' | 'next_tuesday' | 'next_wednesday' | 'next_thursday' | 'next_friday' | 'next_saturday' | 'next_sunday';
export interface ReminderPreset { day: ReminderPresetDay; time: string }
export interface ReminderTimeSlots { morning: string; afternoon: string; evening: string }
export interface UiPreferences {
  useTwentyFourHourTime: boolean;
  moveCompletedChecklistItemsToBottom: boolean;
  richLinkPreviews: boolean;
  notePreviewTextSize: NotePreviewTextSize;
  showSearchFilters: boolean;
  reminderPresets: ReminderPreset[];
  reminderTimeSlots: ReminderTimeSlots;
  reminderMoveToTop: boolean;
  tickChecklistFromOverview: boolean;
  boringMode: boolean;
}
export const UI_PREFERENCE_DEFAULTS: Readonly<UiPreferences>;
export function normalizeUiPreferences(value: unknown): Partial<UiPreferences>;
export function validateUiPreferencesPatch(patch: unknown): { ok: true; value: Partial<UiPreferences> } | { ok: false; error: string };
export function resolveUiPreferences(value: unknown): UiPreferences;
