// Fork tech-kev (SOF-90): Links einer Notizkarte für die Vorschau-Streifen.
// Wie bei Google Keep bleibt der Link als Text in der Karte stehen. Die
// Vorschauen werden nicht mehr an der Stelle des Links eingesetzt, sondern
// gesammelt am Kartenende angezeigt. Erkannt werden dieselben Links wie in
// NotesComponent.buildBodySegments: <a href> mit http(s) und nackte URLs im
// Text, nicht in Code-Blöcken, keine zusammengeklebten URLs.
import { createNoteHtmlContainer, hasJoinedNoteUrls, sanitizeNoteHtml } from './note-html';

const URL_PATTERN = /https?:\/\/[^\s"'<>]+/g;
const TRAILING_PUNCTUATION = /[),.;:!?]+$/;

export function keepLinkUrls(html: string): string[] {
  const div = createNoteHtmlContainer();
  div.innerHTML = sanitizeNoteHtml(html || '');
  div.querySelectorAll('app-link-preview, .editor-link-previews, .editor-link-preview-slot, .lp-card').forEach(el => el.remove());

  const urls: string[] = [];
  const add = (url: string) => {
    const clean = url.replace(TRAILING_PUNCTUATION, '');
    if (!clean || hasJoinedNoteUrls(clean) || urls.includes(clean)) return;
    urls.push(clean);
  };
  const walk = (node: Node) => {
    for (const child of Array.from(node.childNodes)) {
      if (child.nodeType === Node.TEXT_NODE) {
        for (const match of (child.textContent || '').matchAll(URL_PATTERN)) add(match[0]);
      } else if (child instanceof Element) {
        if (child.matches('pre, code')) continue;
        if (child instanceof HTMLAnchorElement && child.hasAttribute('href')) {
          if (child.querySelector('img')) continue;
          const href = child.href || child.getAttribute('href') || '';
          const text = (child.textContent || '').trim();
          const url = /^https?:\/\//i.test(href) ? href : (/^https?:\/\//i.test(text) ? text : '');
          if (url) add(url);
          continue;
        }
        walk(child);
      }
    }
  };
  walk(div);
  return urls;
}
