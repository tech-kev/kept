/**
 * Fork tech-kev: Escape für die Fork-Overlays (Bottom Sheet, Erinnerung,
 * „In der Notiz suchen“).
 *
 * Ein HostListener auf `document:keydown.escape` reicht nicht: NotesComponent
 * hört auf dasselbe Ereignis, ist früher registriert und schloss die ganze
 * Notiz. Ein Listener in der Capture-Phase läuft vor allen Bubble-Listenern am
 * document und hält das Ereignis an. Sind mehrere Overlays offen, bekommt das
 * zuletzt geöffnete das Escape.
 *
 * Die Android-Zurück-Taste löst dasselbe Escape aus (AppComponent), solange ein
 * Overlay offen ist.
 */
const handlers: Array<() => void> = [];

function onKeydown(event: KeyboardEvent) {
  if (event.key !== 'Escape' && event.key !== 'Esc') return;
  const handler = handlers[handlers.length - 1];
  if (!handler) return;
  event.preventDefault();
  event.stopImmediatePropagation();
  handler();
}

/** Registriert den Handler und gibt die Abmeldung zurück. */
export function listenForEscape(handler: () => void): () => void {
  if (!handlers.length) document.addEventListener('keydown', onKeydown, true);
  handlers.push(handler);
  return () => {
    const index = handlers.lastIndexOf(handler);
    if (index >= 0) handlers.splice(index, 1);
    if (!handlers.length) document.removeEventListener('keydown', onKeydown, true);
  };
}

/** Schließt das oberste offene Overlay wie ein Druck auf Escape. false = keins offen. */
export function closeKeepOverlay(): boolean {
  if (!handlers.length) return false;
  document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true }));
  return true;
}
