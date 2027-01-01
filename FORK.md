# Fork tech-kev/kept

Dieser Fork von [ericerkz/kept](https://github.com/ericerkz/kept) dient dazu,
Kept im Homelab selbst zu betreiben: eigenes Docker-Image aus diesem Repo,
automatischer Abgleich mit Upstream und Deployment über Portainer auf OMV
(`192.168.0.204`).

Grundsatz (seit 2026-12-08, Kevins Entscheidung): **Der Fork ist eine eigenständige
Weiterentwicklung.** Änderungen werden so gebaut, wie es technisch am besten ist,
auch direkt in Upstream-Dateien. Rücksicht auf konfliktfreie Upstream-Merges
spielt keine Rolle mehr. Upstream wird weiter übernommen (Sync-Workflow), bei
Konflikten gewinnt im Zweifel der Fork-Stand, Upstream-Verbesserungen werden
von Hand eingearbeitet. Die Tabellen unten bleiben als Übersicht, was der Fork
anders macht; neue Einträge sind nur noch für größere Abweichungen nötig.

Eigene Dateien des Forks:

| Datei | Zweck |
|---|---|
| `.github/workflows/build-image.yml` | baut und veröffentlicht `ghcr.io/tech-kev/kept` |
| `.github/workflows/upstream-sync.yml` | wöchentlicher Abgleich mit Upstream |
| `deploy/portainer/docker-compose.yml` | Stack-Definition für Portainer |
| `apps/android/` | eigene Android-App (Capacitor + Kotlin), siehe `apps/android/README.md` |
| `.github/workflows/android-app.yml` | baut die signierte APK, ein Release pro Build (`android-v<version>`, für Obtainium) |
| `FORK.md` | diese Beschreibung |
| `CLAUDE.md` | Arbeitsregeln für Claude-Sessions (Jira-Epic SOF-29, Deploy-Ablauf, lokale Tests) |
| `src/app/utils/upload-request.ts` | Upload mit Leerlauf-Timeout statt fester Frist (SOF-31) |
| `docs/home-assistant-sprachnotizen.md` | Notizen per Sprache über Home Assistant Assist (SOF-30) |
| `scripts/readme-screenshots.mjs`, `screenshots/` | Screenshots für README.md (Web, englisch) und apps/android/README.md (App, deutsch) mit Demo-Daten |
| `src/app/services/fork-ui-preferences.service.ts` | Zugriff auf die Fork-Einstellungen „Filter in der Suchleiste“ (SOF-83/88), Vorschläge und Tageszeiten für Erinnerungen, „Notiz nach oben schieben“ (SOF-106). Gespeichert am Konto, siehe `shared/ui-preferences.js` |
| `src/assets/scss/fork-keep-look.scss` | Schrift wie Google Keep (SOF-84): Kartentitel, Kartentext, „Notiz erstellen …“, geöffnete Notiz; Links in Karten als normaler Text und Rahmen der Vorschau-Streifen (SOF-90); Pinnnadel nur beim Überfahren der Karte (SOF-100); Farbvariablen `--kk-*`, Bottom Sheets, Vollbild-Editor mit Keep-Leisten, Treffer der Suche in der Notiz und Einstellungen im Keep-Stil mit ausgeblendeten Bereichen „Daten und Migration“ und „Erweitert“ (SOF-106/110). Überschreibt Upstream-Styles gesammelt, statt die Komponenten-SCSS zu ändern |
| `src/app/components/keep-link-strip/` | Link-Vorschau als randloser Streifen am Kartenende wie in Google Keep (SOF-90). Erbt Laden, Verschlüsselung und Bild-Proxy von `LinkPreviewComponent`. Ein Klick auf den Streifen öffnet die Notiz, nur das Symbol oben rechts den Link |
| `src/assets/fonts/google-sans-flex.scss`, `GoogleSansFlex-latin.woff2`, `GoogleSansFlex-latin-ext.woff2`, `OFL-GoogleSansFlex.txt` | Google Sans Flex (OFL-1.1) lokal unter den Namen „Google Sans“ und „Google Sans Text“, die Upstream schon verwendet. Bisher fielen sie auf Roboto zurück (SOF-84). Quelle steht in der SCSS-Datei |
| `src/assets/fonts/local-cdn-fonts.scss`, `MaterialSymbolsOutlined.woff2`, `LobsterTwo-{Regular,Bold}.woff2`, `LICENSE-MaterialSymbols.txt`, `OFL-LobsterTwo.txt` | Symbolschrift und Logo-Schrift lokal statt aus dem Google-Fonts-CDN, eingebunden ganz oben in `src/styles.scss`; die CDN-Links in `src/index.html` sind entfernt. Bei schwachem Netz in der App fehlte die Symbolschrift samt Grundregel für `.material-symbols-outlined`, statt der Icons standen ihre Namen als Text da. Bei Upstream-Merges, die die CDN-Links in `index.html` zurückbringen, diese wieder entfernen |
| `src/app/utils/keep-escape.ts` | Escape und Android-Zurück für Bottom Sheet, Erinnerungsdialog und „In der Notiz suchen“: Capture-Listener mit Stapel, das zuletzt geöffnete Overlay schließt zuerst. Vorher schloss Escape bzw. Zurück die ganze Notiz und ließ Overlays des Composers über der Liste stehen |
| `src/app/utils/keep-link-urls.ts` | sammelt die Links einer Karte für die Vorschau-Streifen (SOF-90) |
| `scripts/offline-start.test.cjs` | Tests zu SOF-86/87/91: Start mit großer lokaler Bibliothek, Speichern nach ID-Wechsel (`node --test scripts/offline-start.test.cjs`) |
| `src/app/components/keep-reminder/` | Erinnerung wie Google Keep (SOF-106/110): „Später erinnern“ mit drei Vorschlägen (Telefon: Bottom Sheet, Browser: Menü), Dialog „Datum und Uhrzeit auswählen“, Kalender, Uhr (24 h oder AM/PM nach Einstellung), benutzerdefinierte Wiederholung. Ortserinnerungen bietet sie nicht an, der Code dafür bleibt im Editor |
| `src/app/components/keep-sheet/` | Bottom Sheet für Menüs im Vollbild-Editor (SOF-106) |
| `server/cli.js`, `server/oidc-authentik.test.js`, `apps/android/…/server/SsoBrowser.kt` | Login über Authentik (SOF-29): `link-oidc`/`unlink-oidc`/`list-oidc`, Tests nach Kevins OIDC-Vorgaben, SSO im Custom Tab. Abweichungen von Upstream: OIDC-Registrierung nur mit `KEPT_OIDC_AUTO_CREATE` + `KEPT_OIDC_ALLOWED_GROUPS` (nicht mehr über „Selbstregistrierung“), Kept-2FA greift nach SSO, außer `amr` enthält `mfa`, Authentik-Ausfall führt zur Fehlermeldung statt JSON-500. Details im README-Abschnitt „Sign in with Authentik“ |
| `apps/android/…/sync/NoteSyncPrefetch.kt`, `apps/android/…/plugins/KeptSyncPrefetchPlugin.kt`, `src/app/utils/native-sync-prefetch.ts`, `server/realtime-heartbeat.test.js` | Notiz-Änderungen im Hintergrund (SOF-168): Ein WorkManager-Job holt beim Verlassen der App und alle 15 Minuten `GET /api/sync/changes` ab dem Cursor, den das Frontend nach jedem Abgleich meldet, und legt die Antworten unverändert ab. `pullChanges` übernimmt sie beim nächsten Abgleich zuerst und zeigt sie, bevor der Server antwortet. Konto-Prüfung über Partition und SHA-256 des Tokens |
| `src/app/components/keep-note-find/` | „In der Notiz suchen“ über die CSS Custom Highlight API, ohne den Notizinhalt zu ändern (SOF-106) |
| `src/app/components/keep-image-viewer/`, `scripts/archive-search-image-ui-test.mjs` | Bild einer Notiz bildschirmfüllend mit Zoom (zwei Finger, Doppeltipp, Mausrad), geöffnet per Tipp auf das Bild im Editor, auch bei Bildern im Text. Der UI-Test prüft dazu die Suche im Archiv |
| `src/app/components/keep-reminder-settings/` | Einstellungen für die Vorschläge und Tageszeiten der Erinnerungen (SOF-106) |
| `src/app/utils/keep-share.ts` | „Senden“: Android-Teilen-Dialog (Plugin `KeptShareText`), sonst Web Share API oder Zwischenablage (SOF-106) |
| `src/app/components/keep-marquee/` | Auswahlrechteck in der Übersicht im Browser wie Google Keep (SOF-124), eingehängt in `main.component.html`. Upstream hat seit 1.9.11 ein eigenes (`src/app/utils/note-marquee.ts`, Aufrufe in `notes.component.ts`), das hier entfernt ist, sonst gäbe es zwei |
| `shared/ui-preferences.js`, `shared/ui-preferences.d.ts`, `server/ui-preferences.test.js` | Oberflächen-Einstellungen am Konto (SOF-106): 24-Stunden-Format, Checklisten nach unten, Link-Vorschauen, Textgröße, Suchfilter, Erinnerungs-Vorschläge und -Tageszeiten, „Notiz nach oben schieben“, „Abhaken in der Übersicht“ und „Ich bin langweilig“ (die letzten beiden speichert Upstream pro Gerät). Upstream hat seit 1.9.12 für das 24-Stunden-Format und erledigte Einträge eigene Kontofelder (`useTwentyFourHourTime`, `moveCompletedChecklistItemsToBottom`). Der Server führt sie mit, das Frontend nutzt nur `uiPreferences`. Den Zusatz „Gilt nur für dieses Gerät“ in den Übersetzungen bei jedem Merge wieder entfernen. Gespeichert in `users.uiPreferences` (JSON), synchronisiert über die Konto-Einstellungen (`/api/users/me/preferences`, Sync-Ressource `preferences`). Alte Gerätewerte werden einmalig ins Konto übernommen (`UserPreferencesService.migrateLegacy`). Das Design (hell/dunkel, Systemeinstellung) folgt ebenfalls dem Konto, die Geräte-Kopie dient nur dem schnellen Start |
| `server/reminder-recurrence-yearly.test.js` | Tests für die Wiederholung „Jährlich“ (SOF-106) |
| `apps/android/web/kept-android-keep.css` | App-Optik wie die Keep-App (SOF-106): Material-You-Farben aus Kevins Screenshots, Karten, Suchleiste mit Hintergrund beim Scrollen, „+“-Knopf, Meldungen im Kartenstil, ausgeblendete Smart-Capture- und „Auf diesem Gerät“-Optionen |

### Geänderte Upstream-Dateien

| Datei | Änderung | Grund | Entfernen, wenn |
|---|---|---|---|
| `shared/upload-limits.json`, `server/server.js` (Multer-Limits, Route `POST /api/notes/:noteId/attachments`), `src/app/utils/note-images.ts`, `src/app/components/input/input.component.ts`, `src/app/services/notes.service.ts`, `src/app/services/offline-sync.service.ts`, `src/app/utils/demo-notes.ts`, Meldung `notes.attachments_must_be_100_mib_or_smaller` in `translations/*.json`, Tests `server/image-uploads.test.js` und `server/upload-request-timeout.test.js` | Neuer Wert `maxAttachmentBytes` (5 GiB) für Anhänge, Fotos bleiben bei `maxFileBytes` (100 MiB). Die Attachment-Route bekommt `allowLargeUpload` (bis 60 min, solange Daten fließen). Anhang-Uploads laufen über `postWithIdleTimeout` statt mit 12-s-Frist; Dateien über 256 MiB werden ohne Speicherkopie hochgeladen (`uploadCopy`). | SOF-31: Anhänge bis 5 GB. Mit 12 s Frist und Kopie im Arbeitsspeicher scheiterten große Dateien still. | Upstream das Limit selbst anhebt oder konfigurierbar macht. Bei Konflikten in `upload-limits.json` beide Schlüssel behalten. Die Gerätesicherung (`workspace-backup.service.ts`), der Umzug Gerät → Server (`workspace-import.js`) und Dateien aus dem Teilen-Menü der Android-App bleiben bei 100 MiB. |
| `src/app/services/auth.service.ts` (`updateTheme`, `setFollowSystemTheme`, `followsSystemTheme`, `effectiveTheme`) | Theme wird pro Gerät in `localStorage` (`kept_device_theme`) gespeichert und sofort angewendet. Die Konto-Einstellung wird danach im Hintergrund geschrieben, Fehler dabei drehen nichts zurück. | SOF-50: Umschalten wartete auf IndexedDB/Server und griff während des Ladens sekundenlang nicht. | Upstream das Theme selbst sofort anwendet. Seit SOF-106 übernimmt das Gerät beim Abgleich den Wert des Kontos, das Design ist also auf allen Geräten gleich. |
| `src/app/components/sidenav/sidenav.component.{ts,html,scss}`, Test `scripts/sidebar-icons-test.mjs` | Eingeklappte Desktop-Leiste: keine Abschnittsköpfe und Kürzel-Chips mehr, Ordner und Labels als Symbole (`railMode`). Gespeicherter Ein-/Ausklapp-Zustand wird bei jedem Wechsel Drawer ↔ Desktop-Leiste neu angewendet. | SOF-41: Leiste wie in Google Keep. SOF-40: Startete die Seite schmal (Tab im Hintergrund, PWA-Fenster), ging der gespeicherte Zustand verloren. | Upstream die Rail umgestaltet. Bei Konflikten im SCSS den Upstream-Block für `.close:not(.native-phone-drawer)` nehmen und die zwei Fork-Regeln (Header ausblenden, Symbole sichtbar) wieder einsetzen. |
| `src/app/components/notes/notes.component.ts` (`buildMasonry`), `src/app/components/navbar/navbar.component.scss` (`.keep-img img`) | Raster in der Rasteransicht immer zentriert, Abschnittstitel an der Rasterkante. Logo 48 px hoch statt 59 px. | SOF-51: Wie bei Google Keep Abstand zwischen Leiste und Notizen; Logo berührte die Header-Linie. | Upstream das Raster selbst zentriert. |
| `src/app/components/navbar/navbar.component.{ts,html,scss}`, `src/app/components/settings/settings.component.{ts,html}`, Keys `settings.dark_theme*` und `settings.show_search_filters*` in `translations/{en,de,context}.json`, `navbar.search_your_notes` in `translations/de.json`, Test `scripts/date-filter-ui-test.mjs` | Suchleiste im dunklen Design `#282a2c` mit normal gewichtetem Platzhalter, deutscher Platzhalter „Suchen“. Filter-Button nur, wenn in den Einstellungen aktiviert (Standard aus, pro Gerät in `localStorage`). Neue Einstellungen „Dunkles Design“ und „Filter in der Suchleiste anzeigen“. Der Test schaltet den Filter-Button per `localStorage` ein. | SOF-83/88: Suchleiste und Einstellungen wie Google Keep. | Upstream die Suchleiste selbst an Keep angleicht. Bei Konflikten im Template den `@if (forkUi.showSearchFilters)`-Block um `.filters-toggle` wieder einsetzen. |
| `src/app/components/sidenav/sidenav.component.scss` (`.item.active`) | Aktiver Eintrag im dunklen Design `#41331c` mit hellen Symbolen statt `#feefc3` mit dunklen. Im hellen Design bleibt `#feefc3`, dort zusätzlich die Symbolfarbe gesetzt. | SOF-83: Wie Google Keep, „nicht so gelb“. | Upstream die Farbe selbst ändert. |
| `src/app/components/input/input.component.scss` (`.icons-container:has(.pop:hover)`) | Die Werkzeugleiste des Editors hebt sich beim Hovern über offene Menüs (z-index 2200). | SOF-85: Bei offenem Farbmenü lagen die Hover-Texte der Leiste hinter dem Menü. | Upstream Tooltips in eine eigene Ebene verlegt. |
| `src/app/components/notes/notes.component.ts` (`noteMeta`), `src/app/components/notes/notes.component.html` (Ende von `.note-main`), `src/app/app.module.ts` | `buildBodySegments` wird ohne Link-Platzhalter aufgerufen, die Links kommen aus `keepLinkUrls`. `linkOnly` ist immer `false`. Am Kartenende stehen bis zu drei `app-keep-link-strip`. Komponente in `app.module.ts` registriert. | SOF-90: Wie bei Google Keep bleibt der Link als Text in der Karte, die Vorschau ist ein randloser Streifen am Kartenende. Vorher ersetzte eine kleine Vorschau-Box den Link, reine Link-Notizen zeigten gar keinen Text, in schmalen Spalten war der Titel auf „I.“ abgeschnitten. Die Zweige `noteIsLinkOnly` und `segment.type === 'url'` im Template sind dadurch ungenutzt, bleiben aber für konfliktfreie Merges stehen. | Upstream Link-Vorschauen selbst wie Keep darstellt. Bei Konflikten in `noteMeta` den Upstream-Stand nehmen und die drei Fork-Zeilen (Aufruf mit `false`, `urls`, `linkOnly`) wieder einsetzen. |
| `src/styles.scss` (letzte Zeile) | `@import` von `assets/scss/fork-keep-look.scss` | SOF-84/SOF-90, siehe oben | nie, solange die Fork-Styles gebraucht werden |
| `server/reminder-recurrence.js`, `server/server.js` (`normalizeRepeatRule`), `src/app/interfaces/reminder.ts`, `src/app/services/reminder.service.ts` (`parseRepeatRule`, `nextRepeatDueAt`) | Neue Wiederholung `yearly` (wie monatlich, nur zwölf Monate weiter; 29.02. → 28.02.). Die App rechnet in `Recurrence.kt` gleich. | SOF-106: „Jährlich“ wie in Google Keep. | Upstream selbst jährliche Erinnerungen einführt. Bei Konflikten die Upstream-Liste der Typen nehmen und `yearly` ergänzen. |
| `src/app/components/input/input.component.{ts,html}` | Glocke und Erinnerungs-Chip öffnen `app-keep-reminder` (`useKeepReminder`, `openKeepReminder`, `setReminder` mit `repeatRuleOverride`); alte Dialoge (Datum, Ort) bleiben im Code. Untere Leiste im Vollbild-Editor neu: „+“, Farbe, Format links, Rückgängig, Wiederholen, „⋮“ rechts; Bottom Sheets für „+“ und „⋮“; Format-Leiste mit Symbolen und Schließen-Knopf; bei Notizen mit „Nur ansehen“ (Upstream 1.9.12) sind „+“, Rückgängig und Wiederholen ausgeblendet (`:host(.view-only)`); Glocke mit Plus-Symbol; „In der Notiz suchen“ und „Senden“ auch im Desktop-Menü „⋮“. | SOF-106/110: Bedienung wie Google Keep. | Upstream den Editor selbst wie Keep gestaltet. Bei Konflikten in der unteren Leiste den Fork-Block (`keep-bottom-bar` bis `app-keep-note-find`) neu einsetzen. |
| `src/app/components/notes/notes.component.ts` (`buildMasonry`) | Abstand im Raster auf dem Telefon 8 statt 10 px. | SOF-106: wie die Keep-App. | Upstream den Abstand anpasst. |
| `src/app/components/reminder/reminder-notification.component.ts` | In der Android-App keine Erinnerungskarte und kein Ton in der App, nur die Systembenachrichtigung. | SOF-106: Kevin wollte die Karten in der App nicht. | nie, solange die eigene App das so haben soll. |
| `src/app/components/settings/settings.component.html` | `<app-keep-reminder-settings>` vor „Erinnerungen und Kalender“. | SOF-106 | Upstream eigene Einstellungen für Erinnerungs-Vorschläge bekommt. |
| `src/app/app.module.ts` | Fork-Komponenten registriert (`KeepLinkStrip`, `KeepReminder`, `KeepSheet`, `KeepNoteFind`, `KeepReminderSettings`). | SOF-90, SOF-106 | nie |
| `translations/{en,de,context}.json` | Schlüssel `keep_reminder.*`, `keep_note.*`, `keep_settings.*`. | SOF-106/110 | nie, solange die Fork-Komponenten sie nutzen. |
| `src/app/components/update-banner/` (gelöscht), `scripts/release-banner-layout-test.mjs` (gelöscht), `src/app/components/main/main.component.html`, `src/app/app.module.ts`, `package.json` (Skript `test:release-banner:ui`), Schlüssel `update_banner.*` in allen `translations/*.json` (auch in neu dazukommenden Sprachen von Upstream, z. B. `ja.json`) | Update-Meldung („Eine neue Version von Kept ist verfügbar“) komplett aus Web und App entfernt. Die Server-Routen `/api/admin/update-status` bleiben ungenutzt stehen. | SOF-118: Kevin will die Meldung nicht, Updates kommen über den Upstream-Sync. | nie. Bei einem Upstream-Merge, der die Komponente wieder mitbringt oder ändert, die Upstream-Änderungen an diesen Dateien verwerfen und die Komponente erneut löschen. |
| `src/app/services/offline-store.service.ts` (`atomic`) | Schreibtransaktionen laufen außerhalb der Angular-Zone (`Zone.root.run`). | SOF-86/87: `reconcile` wartet pro Notiz auf ein IndexedDB-Ergebnis, und jedes Ergebnis löste in der Zone ein Neuzeichnen der ganzen App aus. Der erste Sync von 12.000 Notizen brauchte so 14 min am Desktop (ca. 15 Notizen/s); auf dem Handy wurde er nie fertig, die App lief ohne lokalen Bestand weiter (leer, sobald der Server langsam oder weg ist). Mit Fix: 58 s bei 4-facher CPU-Drosselung. | Upstream die IndexedDB-Arbeit selbst aus der Zone zieht oder auf zoneless umstellt. Bei Konflikten die Upstream-Version von `atomic` nehmen und den Rumpf wieder in `Zone.root.run` einpacken. |
| `src/app/services/notes.service.ts` (`publishCachedNotes`, `hydrateOfflineNoteMedia`, neue Hilfen `fillMissingNoteMedia`, `hydrateDeferredMedia`, `storedNote`; `update`, `get`, `delete`, `uploadAttachment`, `add`) | Übersicht aus dem lokalen Bestand: Lesen und Bildvorbereitung außerhalb der Zone; Bilder, die nicht auf dem Gerät liegen, werden erst nach dem Anzeigen geladen und gespeichert; Bilder ab der 61. Notiz folgen nach dem ersten Anzeigen; ein zweimal überholter erster Lesevorgang wird trotzdem angezeigt. Seit Upstream 1.9.12 lädt auch Upstream fehlende Bilder erst nach dem Anzeigen (`keepNoteMediaOffline`); das nutzt der Fork nur im Browser, in der App bleibt `fillMissingNoteMedia`. Neue Notizen merken sich ihre vorläufige ID, `update` und Co. finden die Notiz auch nach dem ID-Wechsel durch den Server. `add` im alten Online-Modus speichert bei 5xx lokal statt `-1`. | SOF-86/87: Beim Start lud die App erst alle fehlenden Bilder in voller Größe vom Server und zeigte bis dahin nichts (ohne Server: bis alle Anfragen abgelaufen waren). Gemessen bei 4-facher Drosselung, 12.000 Notizen: erste Karte 45,8 s → 6,8 s (Bilder fehlen lokal), 24,9 s → 7,0 s (Server nicht erreichbar), 9,8 s → 7,1 s (alles lokal). SOF-91: Nach dem ersten Sync hat die Notiz die Server-ID, der offene Editor speicherte weiter mit der vorläufigen ID und bekam „Notiz konnte nicht gespeichert werden“. | Upstream das Speichern über die `syncId` löst und die Übersicht nicht mehr auf Bilder warten lässt. Bei Konflikten in `publishCachedNotes` zuerst die Upstream-Version nehmen und die mit `Fork tech-kev (SOF-86)` markierten Teile neu einsetzen. |
| `src/app/services/native-workspace.service.ts` (`flushOnce`) | `publish` (Notiz-Momentaufnahme für die Widgets) läuft außerhalb der Angular-Zone. | SOF-86: Jede Seite der Momentaufnahme und jedes Vorschaubild zeichnete die Übersicht neu. Bei 12.000 Notizen lief das nach jedem Start und jeder Änderung minutenlang (gemessen bei 4-facher Drosselung: nach 60 s erst 2.200 Notizen übertragen, mit Fix alle in 22 s). | Upstream die Momentaufnahme selbst außerhalb der Zone erzeugt oder nur noch Änderungen überträgt. |
| `server/oauth-mcp.js` (`/api/auth/oidc/callback`, `completeOidcCallback`, `oidcFailureTarget`, `exchangeOidc`, `oidcClient`), `src/app/components/auth/login/login.component.ts` (`handleOidcParams`), `src/app/app.component.ts` (`registerOidcDeepLinkHandler`), Test `server/oidc-callback.test.js` | SSO-Callback endet immer mit einer Weiterleitung: Fehler des Anbieters oder beim Token-Abruf, abgelaufene/unbekannte Anmeldungen gehen bei App-Anmeldungen (State mit Präfix `native.`) zurück an `kept://auth/oidc?oidc_error=…` statt als JSON-500 oder Web-Login im Browser zu enden. Ein wiederholter Aufruf derselben Callback-URL bekommt 60 s lang dasselbe Ergebnis. Grund steht im Server-Log (`[oidc] …`) und als Kürzel hinter der Fehlermeldung. Fehlgeschlagene Discovery wird nicht mehr bis zum Neustart gecacht. Das Frontend verarbeitet die Rückleitung auch, wenn sie die App neu startet (`getLaunchUrl`). | SOF-139 (Upstream-Issue #234): SSO in der App scheiterte mit „Single sign-on could not be completed. Please try again.“, ohne erkennbaren Grund. | Upstream den Callback selbst so robust macht. Bei Konflikten die Upstream-Version nehmen und die mit `Fork tech-kev (SOF-139)` markierten Teile neu einsetzen. |
| `server/reminder-recurrence.js` (`nextRepeatDueAt`), `apps/android/.../Recurrence.kt` | Täglich, wöchentlich und „alle n Tage“ nehmen die Uhrzeit vom Anker, wie monatlich. | Eine Erinnerung in der Sommerzeit-Lücke (02:30 → 03:30) blieb an allen Folgetagen eine Stunde zu spät. | Upstream das selbst behebt. Bei Konflikten die drei Felder `hour`, `minute`, `second` im Tageszweig wieder einsetzen. |
| `src/app/services/offline-sync.service.ts` (`cameToForeground`, `wentToBackground`, `withTimeout`, `pullChanges`), `src/app/services/notes.service.ts` (Realtime-Heartbeat, `restartRealtime`, Abgleich nach Wiederverbinden), `server/server.js` (`setupRealtime`: `ping` → `pong`, WebSocket-Ping alle 30 s), Tests in `scripts/offline-sync-status.test.cjs` | Ein Abgleich, der vor dem Wechsel in den Hintergrund begann, wird beim Zurückkommen von einem frischen gefolgt, nach mindestens 10 s Hintergrund abgebrochen. Der WebSocket wird nach 10 s Hintergrund neu aufgebaut, fragt alle 25 s nach einem `pong` und gleicht nach jedem Wiederverbinden ab. Der Server beendet Verbindungen, die auf Pings nicht mehr antworten. | SOF-168: Am PC angelegte Notizen kamen in der App erst nach manuellem Anstoß. Der Abgleich beim Öffnen wurde verworfen, solange ein eingefrorener Lauf noch hing, und ein toter WebSocket fiel nicht auf. | Upstream das selbst löst. Bei Konflikten die mit `Fork tech-kev (SOF-168)` markierten Teile neu einsetzen. |
| `server/server.js` (`reminderNoteMap`, `reminderIsVisibleToUser`, `visibleReminderWhere`, `nativeOccurrencesForUser`, einmalige Nachlieferung `archivedRemindersSent`), `src/app/services/reminder.service.ts` (`updateNoteLifecycle`), `src/app/services/native-workspace.service.ts` (`syncRemindersNow`), `src/app/pipes/notes-tools.pipe.ts`, `src/app/components/notes/notes.component.html` (`note-badge`), Schlüssel `reminder.reminders_are_paused_while_this_note_is_archived` in allen `translations/*.json` entfernt | Erinnerungen archivierter Notizen laufen weiter und stehen unter „Erinnerungen“, nur der Papierkorb pausiert sie. Die Suche findet auch archivierte Notizen, hinter den aktiven und mit der Markierung „Archiviert“. | Kevin hat am 31.12.2026 eine Erinnerung verpasst, weil die Notiz archiviert war. Google Keep erinnert auch dann. | nie. Bei Konflikten darf keine Bedingung auf `archived` in die Erinnerungen zurückkommen. |
| `src/app/components/notes/notes.component.ts` (`htmlPlainText`) | Ergebnis wird pro HTML-Text zwischengespeichert (höchstens 5.000 Einträge). | SOF-86: Checklisten-Karten rechnen bei jedem Neuzeichnen jede Zeile durch DOMPurify, das war beim Start rund ein Drittel der Skriptzeit. | Upstream das Ergebnis selbst zwischenspeichert. |

## Branch-Modell

| Branch | Inhalt |
|---|---|
| `main` | unveränderter Spiegel von `ericerkz/kept@master` (Upstream heißt `master`, hier `main`). Hier wird nie committet. |
| `tech-kev` | Arbeitsbranch und Default-Branch des Forks: `main` plus die Fork-Dateien und eventuelle eigene Änderungen. Aus diesem Branch wird das Image gebaut. |
| `sync/upstream-<datum>` | vom Sync-Workflow erzeugte Merge-Branches, Quelle der Sync-PRs |

Lokales Setup:

```bash
git clone https://github.com/tech-kev/kept.git ~/projekte/kept
cd ~/projekte/kept
git remote add upstream https://github.com/ericerkz/kept.git
git fetch upstream
```

## Upstream-Sync

Workflow `upstream-sync` läuft jeden Montag um 04:23 UTC und lässt sich unter
Actions oder per `gh workflow run upstream-sync.yml -R tech-kev/kept` manuell
starten.

1. **Fremde Workflows deaktivieren:** Jeder aktive Workflow im Fork, der nicht
   `build-image.yml`, `upstream-sync.yml` oder `android-app.yml` ist, wird per
   `gh workflow disable` abgeschaltet. Upstream hat derzeit keine Workflows.
   Falls später welche dazukommen, laufen sie im Fork so nicht mit.
2. **Spiegel aktualisieren:** `main` wird per Fast-Forward auf
   `upstream/master` gesetzt und gepusht. Klappt das nicht, legt der Workflow
   ein Issue mit Label `upstream-sync-failed` an, mit Grund und Befehlen zum
   manuellen Nachziehen. Typischer Fall: Upstream ändert Dateien unter
   `.github/workflows`, und das `GITHUB_TOKEN` darf solche Dateien nicht
   pushen.
3. **Test-Merge von `upstream/master` in `tech-kev`:**
   - **Nichts Neues:** Der Workflow endet still. Das gilt auch, wenn derselbe
     Upstream-Stand schon als offener Sync-PR vorliegt.
   - **Sauber:** Branch `sync/upstream-<datum>` wird gepusht. Danach baut der
     Workflow das Image daraus testweise ohne Push (Aufruf von `build-image`
     per `workflow_call`) und öffnet einen PR nach `tech-kev`. Der PR enthält
     das Build-Ergebnis, die neuen Upstream-Commits und neue Releases. Ältere
     offene Sync-PRs werden mit Verweis auf den neuen geschlossen.
     Der Build-Test läuft im Sync-Workflow selbst, weil PRs, die das
     `GITHUB_TOKEN` öffnet, keine weiteren Workflows auslösen.
   - **Konflikte:** Es wird nichts gepusht. Der Workflow öffnet ein Issue mit
     Label `upstream-conflict`, das die Konfliktdateien, die betroffenen
     Upstream-Commits, die eigenen Commits auf diesen Dateien und die Befehle
     zum Lösen enthält. Ist bereits ein solches Issue offen, wird es
     kommentiert. Ein unveränderter Stand wird nicht doppelt gemeldet.
   - Scheitert der Push des Sync-Branches, entsteht ein Issue mit Label
     `upstream-sync-failed`.

Sync-PRs immer mit **Merge-Commit** zusammenführen. Squash- und Rebase-Merge
sind im Fork deshalb abgeschaltet. Nach dem Merge baut `build-image` automatisch
das neue `latest`-Image.

Zum Testen hat der Workflow zwei Eingaben: `dry_run` prüft alles, pusht nichts,
legt keine PRs oder Issues an und schreibt das Ergebnis in die
Job-Zusammenfassung. `target_branch` ersetzt `tech-kev` als Ziel des
Test-Merges.

### Konflikte lokal lösen

Das Konflikt-Issue enthält die Befehle mit dem passenden Datum. Allgemein:

```bash
cd ~/projekte/kept
git fetch origin && git fetch upstream
git switch tech-kev && git pull --ff-only
git switch -c sync/upstream-JJJJ-MM-TT
git merge upstream/master
# Konflikte lösen, dann:
git add <dateien>
git commit --no-edit
git push -u origin sync/upstream-JJJJ-MM-TT
gh workflow run build-image.yml -R tech-kev/kept --ref sync/upstream-JJJJ-MM-TT   # Test-Build ohne Push
gh pr create -R tech-kev/kept --base tech-kev --head sync/upstream-JJJJ-MM-TT --label upstream-sync \
  --title "Upstream-Sync JJJJ-MM-TT (Konflikte gelöst)" --body "Schließt das Konflikt-Issue."
```

PR mit Merge-Commit zusammenführen und das Issue schließen.

Hängt `main` hinterher (Issue `upstream-sync-failed`):

```bash
git switch main
git merge --ff-only upstream/master
git push origin main
gh workflow run upstream-sync.yml -R tech-kev/kept
```

Der erneute Sync-Lauf deaktiviert dabei neu mitgebrachte Upstream-Workflows.

## Docker-Image

Workflow `build-image` baut das `Dockerfile` aus dem Repo-Root für
`linux/amd64`. Er nutzt nur das `GITHUB_TOKEN` (`packages: write`) und den
Buildx-Cache von GitHub Actions.

| Auslöser | Verhalten |
|---|---|
| Push auf `tech-kev` | bauen und nach ghcr.io pushen |
| `workflow_dispatch` | auf `tech-kev` bauen und pushen, auf anderen Branches nur bauen |
| `workflow_call` (von `upstream-sync`) | nur bauen, kein Push |

Tags in `ghcr.io/tech-kev/kept`:

- `latest`
- `sha-<kurz-sha>`
- `<upstream-version>-tk.<run-nummer>`, z. B. `1.9.9-tk.3`. Die Version stammt
  aus der `package.json` von Upstream.

## Deployment (Portainer auf OMV)

- Stack `kept`, Repo `tech-kev/kept`, Branch `tech-kev`, Compose-Datei
  `deploy/portainer/docker-compose.yml`
- Erreichbar unter `http://192.168.0.204:20012`, nur im LAN. Port 20012 ist im
  Port-Tracker (NocoDB „Portainerports“) auf `kept` reserviert.
- Daten: `/srv/mergerfs/maindrive/AppData/kept` → `/app/data`. Der Entrypoint
  des Images übergibt den Ordner an `PUID=1000`/`PGID=100` (kevin auf OMV).
- Optionale Stack-Variable `KEPT_BASE_URL`, z. B. bei Betrieb hinter einem
  Reverse Proxy. Bleibt sie leer, verhält sich Kept wie ohne `BASE_URL`.
- Kein `KEPT_CORS_ALLOW_ALL`: Die nativen Apps sind laut Upstream-README auch
  ohne diese Option zugelassen.

**Redeploy** (neues Image ziehen, neuester Commit aus `tech-kev`):

```bash
~/scripts/deploy.sh kept https://github.com/tech-kev/kept 20012
# mit Basis-URL:
~/scripts/deploy.sh kept https://github.com/tech-kev/kept 20012 KEPT_BASE_URL=https://kept.example.com
```

**Mit Login über Authentik** (SOF-29): `deploy.sh` ersetzt beim Redeploy die
komplette Stack-Umgebung durch die übergebenen Werte. Die OIDC-Variablen
deshalb bei **jedem** Redeploy mitgeben, sonst ist SSO danach aus (der
Passwort-Login geht dann weiter):

```bash
~/scripts/deploy.sh kept https://github.com/tech-kev/kept 20012 \
  KEPT_BASE_URL=https://keep.techkev.de \
  KEPT_OIDC_ISSUER=https://auth.techkev.de/application/o/keep/ \
  KEPT_OIDC_CLIENT_ID=<client-id> KEPT_OIDC_CLIENT_SECRET=<secret> \
  KEPT_OIDC_NAME=Authentik "KEPT_OIDC_BUTTON_LABEL=Mit Authentik anmelden"
```

Konten vorab verknüpfen: `docker exec kept-app node server/cli.js link-oidc <benutzer> <sub>`.

Das Script übergibt dabei `HOST_PORT` und zieht das Image neu. Den
Compose-Pfad behält Portainer aus der Stack-Konfiguration. Den Branch schickt
das Script nicht mit, deshalb setzt Portainer ihn beim Redeploy auf leer und
nimmt den **Default-Branch** des Repos. Das funktioniert nur, solange
`tech-kev` Default-Branch des Forks bleibt.

**Neuanlage** (nur falls der Stack gelöscht wurde): `deploy.sh` legt neue Stacks
fest mit `refs/heads/main` und `docker-compose.yml` an. Beides passt nicht zu
diesem Fork, weil `main` der unveränderte Upstream-Spiegel ist. Den Stack daher
einmalig mit Branch `refs/heads/tech-kev` und Compose-Pfad
`deploy/portainer/docker-compose.yml` anlegen, per Portainer-UI (Stacks → Add
stack → Repository) oder mit derselben API wie das Script
(`POST /api/stacks/create/standalone/repository?endpointId=2`, Felder
`RepositoryReferenceName` und `ComposeFile` entsprechend). Danach
funktionieren Redeploys wieder über `deploy.sh`.

## Lizenz und Kompatibilität

- Kept steht unter **AGPL-3.0-only** (`LICENSE`, `LICENSING.md`), daran ändert
  der Fork nichts. Nach AGPL §13 muss, wer eine geänderte Version über das
  Netzwerk anbietet, deren Nutzern den Quelltext zugänglich machen. Dieser
  öffentliche Fork erfüllt das. Eigene Änderungen deshalb immer hierher
  pushen, bevor sie deployt werden.
- Die nativen iOS- und Android-Apps aus den Stores sind Closed Source und
  sprechen mit der Server-API. Eigene Änderungen am Server dürfen diese API
  nicht brechen (Endpunkte, Auth, Sync-Format), sonst funktionieren die
  Store-Apps mit diesem Server nicht mehr. Im Zweifel Server-Änderungen auf
  Upstream-Stand lassen und nur in neuen Dateien ergänzen.
