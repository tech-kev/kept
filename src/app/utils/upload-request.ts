import { HttpClient, HttpEventType, HttpHeaders } from '@angular/common/http';
import type { Subscription } from 'rxjs';

// Fork tech-kev (SOF-31): Anhänge bis 5 GiB brauchen je nach Leitung viele
// Minuten. Statt einer festen Frist bricht der Upload erst ab, wenn eine Weile
// weder Daten fließen noch eine Antwort kommt (wie beim ersten Sync-Download).
// Nach dem letzten Byte prüft der Server die Datei (SHA-256) und speichert sie,
// daher ist die Leerlaufzeit großzügig.
export const UPLOAD_IDLE_TIMEOUT_MS = 2 * 60_000;

// Ab dieser Größe wird eine Datei nicht mehr als Kopie im Arbeitsspeicher
// hochgeladen (siehe OfflineSyncService.uploadCopy).
export const UPLOAD_COPY_MAX_BYTES = 256 * 1024 * 1024;

export function postWithIdleTimeout<T>(http: HttpClient, url: string, body: FormData, headers: HttpHeaders,
  idleMs = UPLOAD_IDLE_TIMEOUT_MS): Promise<T> {
  return new Promise<T>((resolve, reject) => {
    let idle: ReturnType<typeof setTimeout> | undefined;
    let subscription: Subscription | undefined;
    const finish = () => { clearTimeout(idle); subscription?.unsubscribe(); };
    const waitForData = () => {
      clearTimeout(idle);
      idle = setTimeout(() => {
        finish();
        const error = new Error('Request timed out.');
        error.name = 'KeptRequestTimeout';
        reject(error);
      }, idleMs);
    };
    subscription = http.post<T>(url, body, { headers, observe: 'events', reportProgress: true }).subscribe({
      next: event => {
        waitForData();
        if (event.type === HttpEventType.Response) { finish(); resolve(event.body as T); }
      },
      error: error => { finish(); reject(error); }
    });
    waitForData();
  });
}
