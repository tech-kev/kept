import { Injectable } from '@angular/core';
import { BehaviorSubject } from 'rxjs';
import { AuthService } from './auth.service';
import { applyBrandIcons } from '../utils/brand-icons';
import { normalizeUiPreferences, resolveUiPreferences, UI_PREFERENCE_DEFAULTS, type UiPreferences } from '../../../shared/ui-preferences';

export type NotePreviewTextSize = 'compact' | 'default' | 'large' | 'extra-large' | 'huge';
export const NOTE_PREVIEW_TEXT_SIZES: readonly NotePreviewTextSize[] = ['compact', 'default', 'large', 'extra-large', 'huge'];

export interface UserPreferences {
  useTwentyFourHourTime: boolean;
  moveCompletedChecklistItemsToBottom: boolean;
  richLinkPreviews: boolean;
  notePreviewTextSize: NotePreviewTextSize;
  showPastReminders: boolean;
  defaultNoteColor: string;
  // Upstream keeps these two per device; here they belong to the account like the rest.
  tickChecklistFromOverview: boolean;
  // "I'm boring": the minimalist icon instead of the mascot.
  boringMode: boolean;
}

type UiPatch = Partial<UiPreferences>;

/**
 * Einstellungen des Kontos (bzw. des lokalen Arbeitsbereichs).
 *
 * Fork tech-kev (SOF-106): Auch die Oberflächen-Einstellungen (24-Stunden-Format,
 * Checklisten, Link-Vorschauen, Textgröße, Suchfilter, Erinnerungs-Vorgaben)
 * hängen am Konto und sind auf allen Geräten gleich. Sie laufen über die
 * synchronisierten Konto-Einstellungen (uiPreferences, shared/ui-preferences.js),
 * also auch offline über die Warteschlange. Änderungen wirken sofort; bis die
 * Speicherung durch ist, liegen sie in einer Überlagerung über dem Kontowert.
 */
@Injectable({ providedIn: 'root' })
export class UserPreferencesService {
  // Frühere Speicherorte auf dem Gerät, werden einmalig ins Konto übernommen.
  private readonly legacyKeys = {
    preferences: 'kept_user_preferences',
    searchFilters: 'kept_show_search_filters',
    presets: 'kept_reminder_presets',
    timeSlots: 'kept_reminder_time_slots'
  };
  private readonly migratedKey = 'kept_ui_preferences_migrated';
  private pendingUi: UiPatch = {};
  private loadedServerPreferenceToken = '';

  readonly preferences$: BehaviorSubject<UserPreferences>;
  readonly ui$: BehaviorSubject<UiPreferences>;

  constructor(private auth: AuthService) {
    this.ui$ = new BehaviorSubject<UiPreferences>(this.computeUi());
    this.preferences$ = new BehaviorSubject<UserPreferences>(this.compute());
    let boring: boolean | undefined;
    this.preferences$.subscribe(value => {
      if (value.boringMode !== boring) applyBrandIcons(boring = value.boringMode);
    });
    this.auth.accessChanges$.subscribe(user => {
      this.refresh();
      if (this.auth.isLocal) { this.migrateLegacy(`local:${this.auth.workspace.local?.id || 'local'}`); return; }
      if (!user) { this.loadedServerPreferenceToken = ''; return; }
      if (user.token === this.loadedServerPreferenceToken) return;
      this.loadedServerPreferenceToken = user.token;
      // Erst den aktuellen Stand vom Server holen, dann alte Gerätewerte nur
      // für Einstellungen übernehmen, die im Konto noch fehlen.
      this.auth.loadAccountPreferences()
        .then(() => this.migrateLegacy(`user:${user.id}`))
        .catch(() => {});
    });
  }

  get value() {
    return this.preferences$.value;
  }

  /** Oberflächen-Einstellungen mit Standardwerten. */
  get ui() {
    return this.ui$.value;
  }

  update(patch: Partial<UserPreferences>) {
    const ui: UiPatch = {};
    for (const key of ['useTwentyFourHourTime', 'moveCompletedChecklistItemsToBottom', 'richLinkPreviews', 'notePreviewTextSize',
      'tickChecklistFromOverview', 'boringMode'] as const) {
      if (patch[key] !== undefined) (ui as any)[key] = patch[key];
    }
    void this.updateUi(ui);
  }

  async updateUi(patch: UiPatch) {
    const clean = normalizeUiPreferences(patch);
    if (!Object.keys(clean).length) return;
    this.pendingUi = { ...this.pendingUi, ...clean };
    this.refresh();
    try {
      // Alle noch ausstehenden Änderungen mitsenden: updateAccountPreferences füllt mit dem
      // Kontostand auf, und darin fehlt eine Änderung, deren Speichern noch läuft. Sonst
      // setzte eine zweite schnelle Änderung die erste auf den alten Wert zurück.
      await this.auth.updateAccountPreferences({ uiPreferences: { ...this.pendingUi } });
    } catch (error) {
      console.warn('Could not save the setting to the account', error);
    } finally {
      for (const key of Object.keys(clean) as Array<keyof UiPreferences>) {
        if (JSON.stringify(this.pendingUi[key]) === JSON.stringify(clean[key])) delete this.pendingUi[key];
      }
      this.refresh();
    }
  }

  async updateShowPastReminders(enabled: boolean) {
    const previous = this.value.showPastReminders;
    this.preferences$.next({ ...this.value, showPastReminders: enabled });
    try {
      await this.auth.updateAccountPreferences({ showPastReminders: enabled });
    } catch (error) {
      this.preferences$.next({ ...this.value, showPastReminders: previous });
      throw error;
    }
    this.refresh();
  }

  async updateDefaultNoteColor(color: string) {
    if (color !== '' && !/^#[0-9a-f]{6}$/i.test(color)) return;
    const previous = this.value.defaultNoteColor;
    this.preferences$.next({ ...this.value, defaultNoteColor: color });
    try { await this.auth.updateAccountPreferences({ defaultNoteColor: color }); }
    catch (error) { this.preferences$.next({ ...this.value, defaultNoteColor: previous }); throw error; }
    this.refresh();
  }

  private refresh() {
    const ui = this.computeUi();
    if (JSON.stringify(ui) !== JSON.stringify(this.ui$.value)) this.ui$.next(ui);
    const value = this.compute();
    if (JSON.stringify(value) !== JSON.stringify(this.preferences$.value)) this.preferences$.next(value);
  }

  private computeUi(): UiPreferences {
    return resolveUiPreferences({ ...this.auth.uiPreferences, ...this.pendingUi });
  }

  private compute(): UserPreferences {
    const ui = this.computeUi();
    const local = this.auth.isLocal ? this.auth.workspace.local?.preferences : null;
    return {
      useTwentyFourHourTime: ui.useTwentyFourHourTime,
      moveCompletedChecklistItemsToBottom: ui.moveCompletedChecklistItemsToBottom,
      richLinkPreviews: ui.richLinkPreviews,
      notePreviewTextSize: ui.notePreviewTextSize,
      showPastReminders: local ? local.showPastReminders === true : this.auth.currentUser?.showPastReminders === true,
      defaultNoteColor: this.auth.defaultNoteColor,
      tickChecklistFromOverview: ui.tickChecklistFromOverview,
      boringMode: ui.boringMode
    };
  }

  /** Einmalig pro Konto: Gerätewerte von früher übernehmen, wenn das Konto noch keinen Wert hat. */
  private migrateLegacy(scope: string) {
    let done: string[] = [];
    try { done = JSON.parse(localStorage.getItem(this.migratedKey) || '[]'); } catch {}
    if (!Array.isArray(done) || done.includes(scope)) return;
    const legacy = this.readLegacy(scope.startsWith('local:') ? scope.slice('local:'.length) : null);
    const account = this.auth.uiPreferences;
    const patch: UiPatch = {};
    for (const [key, value] of Object.entries(legacy) as Array<[keyof UiPreferences, unknown]>) {
      if (account[key] !== undefined) continue;
      if (JSON.stringify(value) === JSON.stringify(UI_PREFERENCE_DEFAULTS[key])) continue;
      (patch as any)[key] = value;
    }
    try { localStorage.setItem(this.migratedKey, JSON.stringify([...done, scope])); } catch {}
    if (Object.keys(patch).length) void this.updateUi(patch);
  }

  private readLegacy(localWorkspaceId: string | null): UiPatch {
    const read = (key: string) => {
      try { return JSON.parse(localStorage.getItem(key) ?? 'null'); } catch { return null; }
    };
    const preferences = read(localWorkspaceId ? `${this.legacyKeys.preferences}:${localWorkspaceId}` : this.legacyKeys.preferences) || {};
    return normalizeUiPreferences({
      useTwentyFourHourTime: preferences.useTwentyFourHourTime,
      moveCompletedChecklistItemsToBottom: preferences.moveCompletedChecklistItemsToBottom,
      richLinkPreviews: preferences.richLinkPreviews,
      notePreviewTextSize: preferences.notePreviewTextSize,
      showSearchFilters: read(this.legacyKeys.searchFilters) ?? undefined,
      reminderPresets: read(this.legacyKeys.presets) ?? undefined,
      reminderTimeSlots: read(this.legacyKeys.timeSlots) ?? undefined
    });
  }
}
