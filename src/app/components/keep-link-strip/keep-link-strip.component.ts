import { Component } from '@angular/core';
import { LinkPreviewComponent } from '../link-preview/link-preview.component';

/* Fork tech-kev (SOF-90): Link-Vorschau einer Notizkarte als randloser Streifen
   am Kartenende wie in Google Keep: links ein quadratisches Bild bzw. Globus,
   daneben Titel und Domain, rechts oben ein Öffnen-Symbol. Laden, Verschlüsselung
   und Bild-Proxy übernimmt unverändert LinkPreviewComponent aus Upstream. */
@Component({
  selector: 'app-keep-link-strip',
  templateUrl: './keep-link-strip.component.html',
  styleUrls: ['./keep-link-strip.component.scss'],
  standalone: false
})
export class KeepLinkStripComponent extends LinkPreviewComponent {}
