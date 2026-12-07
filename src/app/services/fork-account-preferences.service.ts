import { HttpClient } from '@angular/common/http';
import { Injectable } from '@angular/core';
import { firstValueFrom } from 'rxjs';
import { environment } from 'src/environments/environment';
import { AuthService } from './auth.service';

interface ForkAccountPreferences {
  reminderMoveToTop: boolean;
}

/**
 * Fork tech-kev (SOF-106): Einstellungen, die am Konto hängen und damit auf allen
 * Geräten gleich sind (Server: server/fork-preferences.js).
 *
 * Der letzte Wert liegt zusätzlich im localStorage, damit er offline und direkt
 * nach dem Start gilt. Eine Änderung ohne Verbindung wird gemerkt und beim
 * nächsten Laden an den Server geschickt. Im Modus „Nur auf diesem Gerät“
 * gibt es keinen Server, dort bleibt es beim lokalen Wert.
 */
@Injectable({ providedIn: 'root' })
export class ForkAccountPreferencesService {
  private readonly cacheKey = 'kept_reminder_move_to_top';
  private readonly pendingKey = 'kept_fork_preferences_pending';
  private loadedFor: number | null = null;

  /** Notiz nach oben schieben, wenn eine Erinnerung auslöst. */
  reminderMoveToTop = this.readCache();

  constructor(private http: HttpClient, private auth: AuthService) {
    this.auth.accessChanges$.subscribe(user => {
      if (this.auth.isLocal || !user) { this.loadedFor = null; return; }
      if (this.loadedFor === user.id) return;
      this.loadedFor = user.id;
      void this.sync();
    });
  }

  async setReminderMoveToTop(enabled: boolean) {
    this.reminderMoveToTop = enabled;
    this.writeCache(enabled);
    if (this.auth.isLocal) return;
    this.writePending(true);
    await this.push();
  }

  /** Server-Wert übernehmen bzw. eine offline gemachte Änderung nachreichen. */
  private async sync() {
    if (this.readPending()) { await this.push(); return; }
    try {
      const preferences = await firstValueFrom(this.http.get<ForkAccountPreferences>(this.url, { headers: this.auth.authHeaders() }));
      this.apply(preferences);
    } catch {
      // Server alter Stand oder nicht erreichbar: lokaler Wert gilt weiter.
    }
  }

  private async push() {
    try {
      const preferences = await firstValueFrom(this.http.patch<ForkAccountPreferences>(this.url,
        { reminderMoveToTop: this.reminderMoveToTop }, { headers: this.auth.authHeaders() }));
      this.writePending(false);
      this.apply(preferences);
    } catch {
      // Bleibt vorgemerkt und geht beim nächsten Laden raus.
    }
  }

  private apply(preferences: ForkAccountPreferences | null) {
    if (typeof preferences?.reminderMoveToTop !== 'boolean') return;
    this.reminderMoveToTop = preferences.reminderMoveToTop;
    this.writeCache(preferences.reminderMoveToTop);
  }

  private get url() { return `${environment.apiUrl}/fork/preferences`; }

  private readCache() {
    try { return JSON.parse(localStorage.getItem(this.cacheKey) ?? 'false') === true; } catch { return false; }
  }

  private writeCache(value: boolean) {
    try { localStorage.setItem(this.cacheKey, JSON.stringify(value)); } catch {}
  }

  private readPending() {
    try { return localStorage.getItem(this.pendingKey) === '1'; } catch { return false; }
  }

  private writePending(pending: boolean) {
    try {
      if (pending) localStorage.setItem(this.pendingKey, '1');
      else localStorage.removeItem(this.pendingKey);
    } catch {}
  }
}
