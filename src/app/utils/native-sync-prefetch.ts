import { Capacitor, registerPlugin } from '@capacitor/core';
import { sha256 } from '@noble/hashes/sha2.js';
import { bytesToHex } from '@noble/hashes/utils.js';

/**
 * Fork tech-kev (SOF-168): Notiz-Änderungen, die die Android-App im Hintergrund
 * vorab geholt hat (`apps/android/.../sync/NoteSyncPrefetch.kt`).
 *
 * Nach jedem Abgleich meldet das Frontend seinen Cursor, der native Job holt ab
 * dort GET /api/sync/changes und legt die Antworten unverändert ab. Beim nächsten
 * Abgleich übernimmt `OfflineSyncService.pullChanges` sie wie Antworten aus dem
 * Netz, nur ohne darauf zu warten. Außerhalb der App tun beide Funktionen nichts.
 */
export interface PrefetchedChangesPage<T> {
  from: number;
  response: T;
}

interface KeptSyncPrefetchPlugin {
  report(options: { partition: string; tokenHash: string; cursor: number }): Promise<void>;
  take<T>(options: { partition: string; tokenHash: string; cursor: number }): Promise<{ pages: PrefetchedChangesPage<T>[] }>;
}

const KeptSyncPrefetch = registerPlugin<KeptSyncPrefetchPlugin>('KeptSyncPrefetch');

function available() {
  return Capacitor.isNativePlatform() && Capacitor.isPluginAvailable('KeptSyncPrefetch');
}

// Der Job nutzt das Token, das die App für Widgets übernimmt. Über den Hash
// erkennt er, dass es zum gemeldeten Konto gehört, ohne es zu speichern.
function tokenHash(token: string) {
  return bytesToHex(sha256(new TextEncoder().encode(token)));
}

export async function reportSyncCursor(partition: string, token: string, cursor: number) {
  if (!available() || !partition || !token || !(cursor > 0)) return;
  try { await KeptSyncPrefetch.report({ partition, tokenHash: tokenHash(token), cursor }); }
  catch (error) { console.warn('Could not report the sync cursor', error); }
}

/** Die vorab geholten Seiten ab [cursor], in Reihenfolge; leer, wenn nichts passt. */
export async function takePrefetchedChanges<T>(partition: string, token: string, cursor: number): Promise<PrefetchedChangesPage<T>[]> {
  if (!available() || !partition || !token) return [];
  try {
    const { pages } = await KeptSyncPrefetch.take<T>({ partition, tokenHash: tokenHash(token), cursor });
    return Array.isArray(pages) ? pages : [];
  } catch (error) {
    console.warn('Could not read prefetched changes', error);
    return [];
  }
}
