import { Component, EventEmitter, HostListener, Output } from '@angular/core';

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
export class KeepSheetComponent {
  @Output() closed = new EventEmitter<void>();

  @HostListener('document:keydown.escape', ['$event'])
  onEscape(event: Event) {
    event.stopPropagation();
    this.closed.emit();
  }
}
