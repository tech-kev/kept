import { Component, ElementRef, EventEmitter, OnDestroy, OnInit, Output } from '@angular/core';
import { listenForEscape } from 'src/app/utils/keep-escape';

/**
 * Fork tech-kev (SOF-106): Bottom Sheet wie in Google Keep (Menüs „+“, „⋮“ und
 * „Später erinnern“ im Editor auf dem Telefon). Ein Tipp neben das Blatt oder
 * die Zurück-Taste (Escape) schließt es.
 */
@Component({
  selector: 'app-keep-sheet',
  template: `
    <div class="ks-scrim" (click)="closed.emit()"></div>
    <div class="ks-sheet" role="dialog" aria-modal="true" (click)="$event.stopPropagation()" (mousedown)="$event.stopPropagation()">
      <ng-content></ng-content>
    </div>
  `,
  styleUrls: ['./keep-sheet.component.scss'],
  standalone: false
})
export class KeepSheetComponent implements OnInit, OnDestroy {
  @Output() closed = new EventEmitter<void>();

  constructor(private host: ElementRef<HTMLElement>) {}

  // Am <body> hängen, damit position: fixed nicht an einem transformierten Vorfahren hängt.
  private stopEscape?: () => void;

  ngOnInit() {
    document.body.appendChild(this.host.nativeElement);
    // Escape und Android-Zurück schließen nur das Blatt, nicht die Notiz (utils/keep-escape.ts).
    this.stopEscape = listenForEscape(() => this.closed.emit());
  }

  ngOnDestroy() {
    this.stopEscape?.();
    this.host.nativeElement.remove();
  }
}
