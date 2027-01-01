import { AfterViewInit, Component, ElementRef, EventEmitter, Input, NgZone, OnDestroy, Output, ViewChild } from '@angular/core';
import { listenForEscape } from 'src/app/utils/keep-escape';

/**
 * Fork tech-kev: Bild einer Notiz bildschirmfüllend ansehen und zoomen.
 *
 * Zwei Finger, Doppeltipp oder Mausrad zoomen, ein Finger oder die Maus
 * verschiebt das vergrößerte Bild. Die Seite selbst sperrt das Zoomen im
 * Viewport, deshalb rechnet die Ansicht selbst. Schließen über das Kreuz, einen
 * Tipp neben das Bild, Escape oder die Android-Zurück-Taste.
 */
@Component({
  selector: 'app-keep-image-viewer',
  template: `
    <div #stage class="kv-stage" role="dialog" aria-modal="true" [attr.aria-label]="name || ('notes.open_image' | translate)">
      <img #image class="kv-image" [src]="src" [alt]="name" draggable="false">
    </div>
    <button #closeButton type="button" class="kv-close" [attr.aria-label]="'common.close' | translate" (click)="closed.emit()">
      <span class="material-symbols-outlined">close</span>
    </button>
  `,
  styleUrls: ['./keep-image-viewer.component.scss'],
  standalone: false
})
export class KeepImageViewerComponent implements AfterViewInit, OnDestroy {
  @Input() src = '';
  @Input() name = '';
  @Output() closed = new EventEmitter<void>();
  /** Langer Druck oder Rechtsklick, wie am Bild im Editor (Herunterladen in der App). */
  @Output() imageMenu = new EventEmitter<Event>();

  @ViewChild('stage') stage!: ElementRef<HTMLElement>;
  @ViewChild('image') image!: ElementRef<HTMLImageElement>;
  @ViewChild('closeButton') closeButton!: ElementRef<HTMLButtonElement>;

  private static readonly DOUBLE_TAP_MS = 300;
  private static readonly DOUBLE_TAP_SCALE = 2.5;
  private static readonly MOVE_TOLERANCE = 8;

  private scale = 1;
  private x = 0;
  private y = 0;
  private pointers = new Map<number, { x: number; y: number }>();
  private pressed = { x: 0, y: 0 };
  // Ein Ziehen oder Zoomen endet ohne Tipp.
  private moved = false;
  private lastTap?: { at: number; x: number; y: number };
  private stopEscape?: () => void;
  private listeners = new AbortController();

  constructor(private host: ElementRef<HTMLElement>, private zone: NgZone) {}

  ngAfterViewInit() {
    const host = this.host.nativeElement;
    // Am <body> hängen, damit position: fixed nicht an einem transformierten Vorfahren hängt.
    document.body.appendChild(host);
    this.stopEscape = listenForEscape(() => this.closed.emit());
    // Fokus aus dem Text nehmen, damit die Bildschirmtastatur zugeht.
    this.closeButton.nativeElement.focus({ preventScroll: true });
    this.zone.runOutsideAngular(() => this.listen(host));
  }

  ngOnDestroy() {
    this.listeners.abort();
    this.stopEscape?.();
    this.host.nativeElement.remove();
  }

  private listen(host: HTMLElement) {
    const stage = this.stage.nativeElement;
    const signal = this.listeners.signal;
    // Übersicht und Editor hören am document auf Klicks und Wischgesten.
    for (const type of ['click', 'mousedown', 'mouseup', 'touchstart', 'touchmove', 'touchend', 'pointerdown', 'pointerup', 'contextmenu', 'wheel']) {
      host.addEventListener(type, event => event.stopPropagation(), { signal, passive: true });
    }
    stage.addEventListener('pointerdown', event => this.pointerDown(event), { signal });
    stage.addEventListener('pointermove', event => this.pointerMove(event), { signal });
    // Schnelle Doppeltipps liefern nur einen Klick, deshalb zählt pointerup.
    stage.addEventListener('pointerup', event => {
      if (this.pointers.delete(event.pointerId) && !this.pointers.size && !this.moved) this.tap(event);
    }, { signal });
    stage.addEventListener('pointercancel', event => { this.pointers.delete(event.pointerId); }, { signal });
    // Erst der Klick schließt. Bei pointerup träfe er sonst noch den Editor darunter.
    stage.addEventListener('click', event => {
      if (!this.moved && !this.onImage(event)) this.zone.run(() => this.closed.emit());
    }, { signal });
    stage.addEventListener('wheel', event => {
      event.preventDefault();
      // Trackpad-Zoom meldet sich als Strg+Mausrad mit kleinen Schritten.
      const speed = event.ctrlKey ? 0.01 : 0.002;
      this.zoomTo(this.scale * Math.exp(-event.deltaY * speed), event.clientX, event.clientY);
    }, { signal, passive: false });
    stage.addEventListener('contextmenu', event => this.zone.run(() => this.imageMenu.emit(event)), { signal });
    window.addEventListener('resize', () => this.render(), { signal });
  }

  private pointerDown(event: PointerEvent) {
    if (event.pointerType === 'mouse' && event.button !== 0) return;
    if (!this.pointers.size) {
      this.moved = false;
      this.pressed = { x: event.clientX, y: event.clientY };
    } else this.moved = true;
    this.pointers.set(event.pointerId, { x: event.clientX, y: event.clientY });
    try { this.stage.nativeElement.setPointerCapture(event.pointerId); } catch {}
  }

  private pointerMove(event: PointerEvent) {
    const previous = this.pointers.get(event.pointerId);
    if (!previous) return;
    const next = { x: event.clientX, y: event.clientY };
    const other = [...this.pointers].find(([id]) => id !== event.pointerId)?.[1];
    this.pointers.set(event.pointerId, next);
    if (other) {
      const before = Math.hypot(previous.x - other.x, previous.y - other.y);
      const after = Math.hypot(next.x - other.x, next.y - other.y);
      this.x += (next.x - previous.x) / 2;
      this.y += (next.y - previous.y) / 2;
      this.zoomTo(this.scale * (before ? after / before : 1), (next.x + other.x) / 2, (next.y + other.y) / 2);
      return;
    }
    if (!this.moved && Math.hypot(next.x - this.pressed.x, next.y - this.pressed.y) < KeepImageViewerComponent.MOVE_TOLERANCE) return;
    this.moved = true;
    this.x += next.x - previous.x;
    this.y += next.y - previous.y;
    this.render();
  }

  private onImage({ clientX: x, clientY: y }: MouseEvent) {
    const box = this.image.nativeElement.getBoundingClientRect();
    return x >= box.left && x <= box.right && y >= box.top && y <= box.bottom;
  }

  private tap(event: PointerEvent) {
    if (!this.onImage(event)) return;
    const { clientX: x, clientY: y } = event;
    const last = this.lastTap;
    this.lastTap = { at: event.timeStamp, x, y };
    if (!last || event.timeStamp - last.at > KeepImageViewerComponent.DOUBLE_TAP_MS || Math.hypot(x - last.x, y - last.y) > 40) return;
    this.lastTap = undefined;
    this.zoomTo(this.scale > 1 ? 1 : KeepImageViewerComponent.DOUBLE_TAP_SCALE, x, y, true);
  }

  /** Zoomt so, dass der Bildpunkt unter (clientX, clientY) an seiner Stelle bleibt. */
  private zoomTo(scale: number, clientX: number, clientY: number, animate = false) {
    const image = this.image.nativeElement;
    // Mindestens vierfach, bei großen Fotos bis zur vollen Auflösung.
    const max = Math.min(10, Math.max(4, image.naturalWidth / (image.offsetWidth || 1)));
    const next = Math.min(max, Math.max(1, scale));
    const box = this.stage.nativeElement.getBoundingClientRect();
    const pointX = clientX - box.left - box.width / 2;
    const pointY = clientY - box.top - box.height / 2;
    this.x = pointX - (pointX - this.x) * next / this.scale;
    this.y = pointY - (pointY - this.y) * next / this.scale;
    this.scale = next;
    this.render(animate);
  }

  private render(animate = false) {
    const image = this.image.nativeElement;
    const stage = this.stage.nativeElement;
    // Das Bild bleibt am Rand stehen und passt es ganz hinein, in der Mitte.
    const limitX = Math.max(0, (image.offsetWidth * this.scale - stage.clientWidth) / 2);
    const limitY = Math.max(0, (image.offsetHeight * this.scale - stage.clientHeight) / 2);
    this.x = Math.min(limitX, Math.max(-limitX, this.x));
    this.y = Math.min(limitY, Math.max(-limitY, this.y));
    image.style.transition = animate ? 'transform .2s ease' : 'none';
    image.style.transform = `translate(${this.x}px, ${this.y}px) scale(${this.scale})`;
    stage.classList.toggle('kv-zoomed', this.scale > 1);
  }
}
