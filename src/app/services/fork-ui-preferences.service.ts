import { Injectable } from '@angular/core';

/**
 * Fork tech-kev (SOF-83, SOF-88): Oberflächen-Einstellungen, die nur für
 * dieses Gerät gelten und im Browser gespeichert werden (wie das Geräte-Theme
 * im AuthService). Web und App lassen sich so getrennt einstellen.
 */
@Injectable({ providedIn: 'root' })
export class ForkUiPreferencesService {
  private readonly searchFiltersKey = 'kept_show_search_filters';

  // Wie Google Keep standardmäßig ohne Filter-Button in der Suchleiste.
  showSearchFilters = this.read(this.searchFiltersKey, false);

  setShowSearchFilters(enabled: boolean) {
    this.showSearchFilters = enabled;
    try { localStorage.setItem(this.searchFiltersKey, JSON.stringify(enabled)); } catch {}
  }

  private read(key: string, fallback: boolean) {
    try {
      const value = JSON.parse(localStorage.getItem(key) ?? 'null');
      return typeof value === 'boolean' ? value : fallback;
    } catch {
      return fallback;
    }
  }
}
