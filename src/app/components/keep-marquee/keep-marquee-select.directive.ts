import { Directive, ElementRef, NgZone, OnDestroy, OnInit } from '@angular/core';
import { SharedService } from 'src/app/services/shared.service';
import { isNativePhonePlatform } from 'src/app/utils/platform';

const THRESHOLD = 5;
const EDGE = 56;
const IGNORED = '.note-container, app-input, .modal-container, input, textarea, select, button, a, label, [contenteditable="true"], [data-tooltip], app-keep-sheet, app-keep-reminder';

/**
 * Fork tech-kev (SOF-124): Notizen im Browser wie in Google Keep mit einem
 * Auswahlrechteck markieren. Ziehen auf freier Fläche zieht ein Rechteck auf,
 * jede berührte Karte wird ausgewählt (die bekannte Mehrfachauswahl mit Häkchen).
 * Mit Umschalt, Strg oder ⌘ kommt die Auswahl zur bestehenden dazu. Am oberen
 * und unteren Rand scrollt die Seite mit.
 */
@Directive({
  selector: '[appKeepMarqueeSelect]',
  standalone: false
})
export class KeepMarqueeSelectDirective implements OnInit, OnDestroy {
  private start: { x: number; y: number } | null = null;
  private pointer = { x: 0, y: 0 };
  private base: number[] = [];
  private active = false;
  private box?: HTMLDivElement;
  private frame = 0;

  constructor(private host: ElementRef<HTMLElement>, private shared: SharedService, private zone: NgZone) {}

  ngOnInit() {
    this.zone.runOutsideAngular(() => this.host.nativeElement.addEventListener('mousedown', this.onMouseDown));
  }

  ngOnDestroy() {
    this.host.nativeElement.removeEventListener('mousedown', this.onMouseDown);
    this.stop();
  }

  private onMouseDown = (event: MouseEvent) => {
    if (event.button !== 0 || isNativePhonePlatform() || window.matchMedia('(pointer: coarse)').matches) return;
    const target = event.target as HTMLElement | null;
    if (!target || target.closest(IGNORED)) return;
    if (document.querySelector('[data-is-tooltip-open="true"]')) return;
    this.start = { x: event.pageX, y: event.pageY };
    this.pointer = { x: event.clientX, y: event.clientY };
    this.base = event.shiftKey || event.ctrlKey || event.metaKey ? [...this.shared.selectedNoteIds.value] : [];
    document.addEventListener('mousemove', this.onMouseMove);
    document.addEventListener('mouseup', this.onMouseUp);
  };

  private onMouseMove = (event: MouseEvent) => {
    if (!this.start) return;
    this.pointer = { x: event.clientX, y: event.clientY };
    if (!this.active) {
      if (Math.abs(event.pageX - this.start.x) < THRESHOLD && Math.abs(event.pageY - this.start.y) < THRESHOLD) return;
      this.begin();
    }
    event.preventDefault();
    if (!this.frame) this.frame = requestAnimationFrame(this.tick);
  };

  private onMouseUp = () => {
    const wasActive = this.active;
    this.stop();
    // Der Klick am Ende des Ziehens soll nichts öffnen oder abwählen.
    if (!wasActive) return;
    document.addEventListener('click', this.swallowClick, { capture: true, once: true });
    // Released outside the window or over the scrollbar there is no click; the
    // listener must not swallow the next real click (e.g. opening a note).
    setTimeout(() => document.removeEventListener('click', this.swallowClick, { capture: true }), 0);
  };

  private swallowClick = (event: Event) => {
    event.preventDefault();
    event.stopPropagation();
  };

  private begin() {
    this.active = true;
    window.getSelection()?.removeAllRanges();
    document.body.classList.add('kk-marquee-active');
    this.box = document.createElement('div');
    this.box.className = 'kk-marquee';
    document.body.appendChild(this.box);
  }

  private tick = () => {
    this.frame = 0;
    if (!this.active || !this.start) return;
    // Am Rand mitscrollen, solange gezogen wird.
    const speed = this.pointer.y < EDGE ? -Math.ceil((EDGE - this.pointer.y) / 4)
      : this.pointer.y > window.innerHeight - EDGE ? Math.ceil((this.pointer.y - (window.innerHeight - EDGE)) / 4) : 0;
    if (speed) window.scrollBy(0, speed);
    const current = { x: this.pointer.x + window.scrollX, y: this.pointer.y + window.scrollY };
    const rect = {
      left: Math.min(this.start.x, current.x), right: Math.max(this.start.x, current.x),
      top: Math.min(this.start.y, current.y), bottom: Math.max(this.start.y, current.y)
    };
    Object.assign(this.box!.style, {
      left: `${rect.left}px`, top: `${rect.top}px`,
      width: `${rect.right - rect.left}px`, height: `${rect.bottom - rect.top}px`
    });
    const hits: number[] = [];
    document.querySelectorAll<HTMLElement>('app-notes .notes-layout .note-container[data-note-id]').forEach(card => {
      const r = card.getBoundingClientRect();
      if (!r.width || !r.height) return;
      const left = r.left + window.scrollX, top = r.top + window.scrollY;
      if (left < rect.right && left + r.width > rect.left && top < rect.bottom && top + r.height > rect.top) {
        const id = Number(card.dataset['noteId']);
        if (id) hits.push(id);
      }
    });
    const next = [...new Set([...this.base, ...hits])];
    const selected = this.shared.selectedNoteIds.value;
    if (next.length !== selected.length || next.some(id => !selected.includes(id))) {
      this.zone.run(() => this.shared.selectedNoteIds.next(next));
    }
    if (speed) this.frame = requestAnimationFrame(this.tick);
  };

  private stop() {
    document.removeEventListener('mousemove', this.onMouseMove);
    document.removeEventListener('mouseup', this.onMouseUp);
    if (this.frame) cancelAnimationFrame(this.frame);
    this.frame = 0;
    this.box?.remove();
    this.box = undefined;
    this.active = false;
    this.start = null;
    document.body.classList.remove('kk-marquee-active');
  }
}
