import { Capacitor, registerPlugin } from '@capacitor/core';

/**
 * Fork tech-kev (SOF-106): „Senden“ im Notizmenü wie in Google Keep.
 * App: Android-Teilen-Dialog über das Plugin KeptShareText.
 * Browser: Web Share API, sonst wird der Text in die Zwischenablage kopiert.
 */
interface KeptShareTextPlugin {
  share(options: { title: string; text: string }): Promise<void>;
}

const KeptShareText = registerPlugin<KeptShareTextPlugin>('KeptShareText');

export type ShareOutcome = 'shared' | 'copied' | 'failed';

export async function shareText(title: string, text: string): Promise<ShareOutcome> {
  const full = [title, text].filter(Boolean).join('\n\n');
  if (!full) return 'failed';
  if (Capacitor.isNativePlatform() && Capacitor.isPluginAvailable('KeptShareText')) {
    try { await KeptShareText.share({ title, text: full }); return 'shared'; } catch { /* Fallback unten */ }
  }
  if (typeof navigator.share === 'function') {
    try { await navigator.share({ title: title || undefined, text: full }); return 'shared'; }
    catch (error: any) { if (error?.name === 'AbortError') return 'shared'; }
  }
  try { await navigator.clipboard.writeText(full); return 'copied'; } catch { return 'failed'; }
}

/** Text der geöffneten Notiz: Titel, Text und Checklisten (☐/☑). */
export function noteShareContent(root: HTMLElement | null | undefined): { title: string; text: string } {
  if (!root) return { title: '', text: '' };
  const visible = (el: HTMLElement) => !el.closest('[hidden]');
  const title = [...root.querySelectorAll<HTMLElement>('.note-title:not(.ph)')].filter(visible).map(el => el.innerText.trim()).filter(Boolean).join(' ');
  const parts: string[] = [];
  root.querySelectorAll<HTMLElement>('.note-body:not(.ph), [data-cbox-id]').forEach(el => {
    if (!visible(el)) return;
    const value = el.innerText.trim();
    if (!value) return;
    parts.push(el.hasAttribute('data-cbox-id') ? `${el.classList.contains('cbox-done') ? '☑' : '☐'} ${value}` : value);
  });
  return { title, text: parts.join('\n') };
}
