import { AfterViewInit, Component, ElementRef, EventEmitter, Input, OnDestroy, Output, ViewChild } from '@angular/core';
import { listenForEscape } from 'src/app/utils/keep-escape';

/**
 * Fork tech-kev (SOF-106): „In der Notiz suchen“ wie in Google Keep.
 *
 * Markiert Treffer über die CSS Custom Highlight API. Der Notizinhalt wird dabei
 * nicht verändert, die Markierung verschwindet beim Schließen wieder.
 */
@Component({
  selector: 'app-keep-note-find',
  template: `
    <div class="kf-bar" role="search">
      <button type="button" class="kf-icon" (click)="close()" [attr.aria-label]="'common.close' | translate">
        <span class="material-symbols-outlined">arrow_back</span>
      </button>
      <input #input type="search" [value]="query" (input)="search($any($event.target).value)" (keydown.enter)="step($any($event).shiftKey ? -1 : 1)"
        [placeholder]="'keep_note.find_in_note' | translate" autocomplete="off" enterkeyhint="search">
      <span class="kf-count" aria-live="polite">{{ query ? (matches.length ? (current + 1) + '/' + matches.length : '0/0') : '' }}</span>
      <button type="button" class="kf-icon" [disabled]="!matches.length" (click)="step(-1)" [attr.aria-label]="'keep_note.previous_match' | translate">
        <span class="material-symbols-outlined">keyboard_arrow_up</span>
      </button>
      <button type="button" class="kf-icon" [disabled]="!matches.length" (click)="step(1)" [attr.aria-label]="'keep_note.next_match' | translate">
        <span class="material-symbols-outlined">keyboard_arrow_down</span>
      </button>
    </div>
  `,
  styleUrls: ['./keep-note-find.component.scss'],
  standalone: false
})
export class KeepNoteFindComponent implements AfterViewInit, OnDestroy {
  @Input() root?: HTMLElement | null;
  @Output() closed = new EventEmitter<void>();
  @ViewChild('input') input?: ElementRef<HTMLInputElement>;

  query = '';
  matches: Range[] = [];
  current = 0;

  constructor(private host: ElementRef<HTMLElement>) {}

  private stopEscape?: () => void;

  ngAfterViewInit() {
    document.body.appendChild(this.host.nativeElement);
    // Escape und Android-Zurück schließen nur die Suche, nicht die Notiz (utils/keep-escape.ts).
    this.stopEscape = listenForEscape(() => this.close());
    setTimeout(() => this.input?.nativeElement.focus(), 0);
  }

  ngOnDestroy() {
    this.stopEscape?.();
    this.clearHighlights();
    this.host.nativeElement.remove();
  }

  close() {
    this.clearHighlights();
    this.closed.emit();
  }

  search(value: string) {
    this.query = value;
    this.matches = this.findRanges(value);
    this.current = 0;
    this.render();
  }

  step(delta: number) {
    if (!this.matches.length) return;
    this.current = (this.current + delta + this.matches.length) % this.matches.length;
    this.render();
  }

  private findRanges(query: string): Range[] {
    const needle = query.trim().toLocaleLowerCase();
    if (!needle || !this.root) return [];
    const ranges: Range[] = [];
    const editors = this.root.querySelectorAll<HTMLElement>('.note-title:not(.ph), .note-body:not(.ph), .cbox-text, [contenteditable="true"]');
    const seen = new Set<Node>();
    editors.forEach(editor => {
      const walker = document.createTreeWalker(editor, NodeFilter.SHOW_TEXT);
      for (let node = walker.nextNode(); node; node = walker.nextNode()) {
        if (seen.has(node)) continue;
        seen.add(node);
        const text = (node.textContent || '').toLocaleLowerCase();
        for (let index = text.indexOf(needle); index !== -1; index = text.indexOf(needle, index + needle.length)) {
          const range = document.createRange();
          range.setStart(node, index);
          range.setEnd(node, index + needle.length);
          ranges.push(range);
        }
      }
    });
    return ranges;
  }

  private render() {
    const registry = (CSS as any).highlights as Map<string, unknown> | undefined;
    const HighlightCtor = (window as any).Highlight;
    if (!registry || !HighlightCtor) return;
    registry.set('kk-find', new HighlightCtor(...this.matches));
    const current = this.matches[this.current];
    if (current) {
      registry.set('kk-find-current', new HighlightCtor(current));
      const rect = current.getBoundingClientRect();
      const target = current.startContainer.parentElement;
      if (target && (rect.top < 80 || rect.bottom > window.innerHeight - 120)) target.scrollIntoView({ block: 'center', behavior: 'smooth' });
    } else registry.delete('kk-find-current');
  }

  private clearHighlights() {
    const registry = (CSS as any).highlights as Map<string, unknown> | undefined;
    registry?.delete('kk-find');
    registry?.delete('kk-find-current');
  }
}
