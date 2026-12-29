# Kept für Android (tech-kev)

Eigene Android-App für den Fork `tech-kev/kept`. Die Oberfläche ist das
Angular-Frontend aus diesem Repo, eingebettet in eine Capacitor-Hülle. Alles,
was der Browser nicht kann, steckt in nativem Kotlin-Code unter
`android/app/src/main/java/de/techkev/kept/`.

Die native Schicht ist eine eigene Neuimplementierung. Sie erfüllt dieselben
Plugin-Schnittstellen, die das Frontend von der offiziellen Kept-App erwartet
(`registerPlugin('Kept…')` in `src/app`). Das Frontend läuft deshalb ohne
Änderungen in vollem Umfang.

## Screenshots

<p>
  <img src="../../screenshots/app-light.png" alt="Notizübersicht, hell" width="24%">
  <img src="../../screenshots/app-dark.png" alt="Notizübersicht, dunkel" width="24%">
  <img src="../../screenshots/app-editor-light.png" alt="Checkliste im Editor" width="24%">
  <img src="../../screenshots/app-drawer.png" alt="Seitenleiste mit Labels" width="24%">
</p>

Erzeugt mit `scripts/readme-screenshots.mjs` (Frontend mit der Android-Schicht aus
`www/` im Telefon-Viewport, siehe Kopf des Skripts).

## Funktionen

| Bereich | Was die App kann |
|---|---|
| Server | Server-Adresse einrichten, HTTP im Heimnetz nach Rückfrage, eigene CAs (Nutzerzertifikate) |
| Nur auf dem Gerät¹ | Notizen ohne Server, vollständige Sicherung und Wiederherstellung, späterer Umzug auf einen Server (Anmeldung per Passwort, 2FA oder SSO) |
| Erinnerungen | minutengenaue Wecker (auch wiederkehrend, gleiche Regeln wie der Server), Nachholen verpasster Termine, Benachrichtigungen bleiben nach Neustart erhalten. Im Web gesetzte Erinnerungen holt die App auch geschlossen ab: beim Verlassen der App und danach alle 15 Minuten, sobald Netz da ist (`reminders/ServerReminderSync.kt`) |
| Abgleich | Änderungen von anderen Geräten kommen bei offener App sofort über den WebSocket (mit Heartbeat, nach längerem Hintergrund neu aufgebaut). Geschlossen holt die App sie beim Verlassen und danach alle 15 Minuten vorab (`sync/NoteSyncPrefetch.kt`), beim Öffnen sind sie ohne Warten auf den Server da (SOF-168) |
| Ortserinnerungen¹ | Ankommen/Verlassen über Geofences plus Überwachungsdienst, Ortssuche (gespeicherte Orte, Adressen, OpenStreetMap), Kartenvorschau |
| Teilen | Text, Links, Bilder und Dateien aus anderen Apps werden zur Notiz, auch offline |
| Widgets | Listen-Widget (zuletzt, angepinnt, Label, Binder) mit Abhaken (pro Widget abschaltbar) und Schnellerfassung inkl. Foto als Seitenleiste oder „+“ in der Kopfzeile; Einzelnotiz-Widget |
| Uhr (Wear OS) | eigene App für die Uhr: Notiz diktieren oder tippen, alle Notizen lesen, Checklisten abhaken, Kachel neben dem Zifferblatt. Verbindet sich von selbst mit der Handy-App, siehe [Uhr-App](#uhr-app-wear-os) |
| Gateways | eigene HTTP-Header (z. B. Cloudflare Access) und Client-Zertifikate (mTLS) |
| Smart Capture¹ | Diktat (Spracherkennung auf dem Gerät), Planung per Gemini Nano, lokalem Gemma-Modell oder Regeln (Deutsch und Englisch) |
| Sonstiges | Downloads in „Downloads“, Teilen von Dateien und Notizen („Senden“), Sprache der nativen Teile folgt dem Frontend, Navigationsleiste in Notizfarbe, Schriftgröße folgt der Android-Einstellung |

Kept Cloud (gehostete Instanz per Play-Abo) ist bewusst nicht enthalten.

¹ **Ausgeblendet, Code bleibt (SOF-106):** Seit die App wie Google Keep aussieht,
bietet sie Ortserinnerungen (Geofences, Ortssuche, Kartenvorschau), Smart Capture
und bei der Einrichtung „Auf diesem Gerät verwenden“ nicht mehr an. Der Code dafür
bleibt vollständig in der App und im Frontend und wird **nicht entfernt**, er wird
vielleicht später wieder gebraucht. Wieder einblenden: Ortserinnerungen über
`useKeepReminder` in `input.component.ts`, Smart Capture über den Schalter in
`web/kept-android-bootstrap.js`, die Einrichtungsoption über `web/kept-android-keep.css`.

Die Optik wie die Keep-App steht in `web/kept-android-keep.css`, die gemeinsamen
Teile mit dem Web in `src/assets/scss/fork-keep-look.scss`.

### Smart Capture

Das Frontend zeigt Smart Capture, sobald das lokale Modell installiert ist
(Gemma 3 1B, ca. 555 MB, Download aus der App). Ein Satz wird so zum Plan:

1. **Gemini Nano** (ML Kit GenAI), wenn das Gerät es hat (z. B. Pixel 9+),
2. sonst das **lokale Gemma-Modell** (MediaPipe LLM Inference),
3. sonst der **Regel-Planer**.

Die Modelle erkennen nur die Absicht. Zeitangaben („morgen um 9“, „nächsten
Freitag abends“, „jeden Montag“), Orte („wenn ich beim Bäcker bin“) und
Zielnotizen („zur Einkaufsliste“) löst danach immer derselbe Code auf
(`ai/DateParser.kt`, `ai/PlanBuilder.kt`). Das Frontend prüft und führt den Plan
aus.

## Aufbau

```
apps/android/
├── web/                     Android-Schicht für das Frontend
│   ├── kept-android-bootstrap.js   Server-URL, Sprache, Standort, Notification-API
│   ├── kept-http-bridge.js         API-Anfragen nativ, wenn Gateway-Header aktiv sind
│   ├── kept-android-shell.js       Tastatur, Editor-Modus, Navigationsleiste
│   └── kept-android.css            Layout für randlose Darstellung
├── scripts/prepare-web.mjs  baut das Frontend (dist/keep) und bindet web/ ein → www/
├── capacitor.config.json
└── android/                 Gradle-Projekt (Kotlin, Compose für native Bildschirme)
    ├── app/                    Handy-App
    ├── wear/                   Uhr-App (Wear OS, Compose for Wear)
    └── wear-shared/            Protokoll zwischen beiden, in beide Module eingebunden
```

Kotlin-Pakete unter `de.techkev.kept`:

| Paket | Inhalt |
|---|---|
| `plugins` | Capacitor-Plugins mit den Namen, die das Frontend erwartet |
| `server` | Server-Einrichtung, Anmeldung, Document-Start-Skript für `KEPT_API_URL` |
| `workspace` | Aktionswarteschlange, Notiz-Momentaufnahmen, Datei-Transfers |
| `reminders` | Planung, Wiederholungen, Wecker, Systemereignisse |
| `location` | Geofences, Überwachungsdienst, Ortssuche, Kartenvorschau |
| `notifications` | Kanäle, Anzeigen, Wiederherstellung nach Neustart |
| `share` | Annahme aus dem Teilen-Menü |
| `widget` | beide Widgets, Einrichtung, Kamera-Schnellerfassung |
| `network` | Gateway-Header, Client-Zertifikate, HTTP-Bridge, WebViewClient |
| `wear` | Gegenstelle der Uhr-App: führt ihre Aktionen aus und schickt ihr die Notizen |
| `ai` | Smart Capture: Diktat, Datums-Parser, Regel- und Modell-Planer, Modellverwaltung |

## Uhr-App (Wear OS)

<p>
  <img src="../../screenshots/wear-list.png" alt="Notizliste auf der Uhr" width="19%">
  <img src="../../screenshots/wear-checklist.png" alt="Checkliste auf der Uhr" width="19%">
  <img src="../../screenshots/wear-saved.png" alt="Notiz gespeichert" width="19%">
  <img src="../../screenshots/wear-tile.png" alt="Kachel zum Erfassen" width="19%">
</p>

Läuft ab Wear OS 3 (API 30), gebaut für die Pixel Watch der ersten Generation.

**Verbindung:** Es gibt nichts einzurichten. Handy- und Uhr-App haben dieselbe
Paket-ID und Signatur, deshalb verbinden die Google Play Services sie auf
gekoppelten Geräten von selbst (Wear Data Layer). Die Uhr kennt weder Server noch
Zugangsdaten. Das Handy holt die Notizen und führt aus, was auf der Uhr passiert,
auch bei geschlossener App und mit Gateway-Headern oder Client-Zertifikat.

**Ohne Verbindung:** Die Uhr zeigt den letzten Stand. Neue Notizen und Häkchen
liegen auf ihrer Platte, bis das Handy sie bestätigt hat. Jede Aktion hat eine feste
id, ein zweiter Zustellversuch legt also keine zweite Notiz an.

**Wann die Uhr neue Notizen bekommt:** beim Öffnen der Uhr-App, nach jeder Aktion
auf der Uhr, bei Änderungen in der offenen Handy-App, beim Verlassen der Handy-App
und mit dem 15-Minuten-Abgleich.

**Grenzen:** Die Uhr bekommt die obersten 200 Notizen ohne Archiv und Papierkorb,
als reinen Text (höchstens 8000 Zeichen, 300 Einträge). Bilder und gesperrte
Notizen gibt es nur auf dem Handy.

### Installieren

Eine Uhr kann keine APKs aus dem Browser installieren, das geht über WLAN-Debugging:

1. Uhr: Einstellungen → System → Info → Versionen → siebenmal auf „Build-Nummer“ tippen.
2. Uhr: Einstellungen → Entwickleroptionen → „ADB-Debugging“ und „Debugging über WLAN“
   einschalten, dort „Neues Gerät koppeln“ öffnen.
3. Am Rechner im selben WLAN:

```bash
adb pair <uhr-ip>:<kopplungsport>      # Code von der Uhr eingeben
adb connect <uhr-ip>:<port>            # Port aus „Debugging über WLAN“, nicht der von eben
gh release download "$(gh release list -R tech-kev/kept --json tagName --jq '[.[].tagName | select(startswith("wear-v"))][0]')" \
  -R tech-kev/kept -p kept-wear.apk --clobber
adb install -r kept-wear.apk
adb shell appops set de.techkev.kept REQUEST_INSTALL_PACKAGES allow   # für spätere Updates
```

Danach WLAN-Debugging wieder ausschalten, es kostet Akku. Auf dem Handy muss
mindestens die Version mit Uhr-Unterstützung laufen, sonst sagt die Uhr Bescheid.

**Updates** kommen danach über das Handy: Jede Release-APK der Handy-App enthält die
Uhr-App desselben Builds. Ist die auf der Uhr älter, steht dort oben in der Liste
„Update installieren“. Das Handy überträgt die APK dann per Data Layer, und die Uhr-App
installiert sie selbst (`WatchAppUpdate.kt`, `WatchUpdate.kt`). Dabei schließt sie sich.

### Testen ohne Uhr

- `./gradlew :wear:testDebugUnitTest :app:testDebugUnitTest --tests '*wear*'` prüft beide Seiten der Logik.
- `src/androidTest` in beiden Modulen prüft die Anbindung an die echte Data Layer.
  Beide laufen auf einem Uhr-Emulator, ein Handy-Emulator ohne Companion-App hat keine.
- Zwei Emulatoren lassen sich nur mit Google-Konto koppeln. Für den ganzen Weg
  verbindet `scripts/wear-relay.mjs` die Debug-Builds stattdessen selbst (Anleitung im Skript).

## Bauen

Voraussetzungen: Node 22+ (`.nvmrc`: 24), JDK 21, Android-SDK (Plattform 36).

```bash
npm ci                      # im Repo-Root
cd apps/android
npm ci
node scripts/prepare-web.mjs --build   # Angular-Build + Android-Schicht → www/
npx cap sync android
cd android
./gradlew testDebugUnitTest assembleDebug
```

Die Debug-APK hat die ID `de.techkev.kept.debug` und lässt sich neben der
Release-Version installieren.

## Release und Installation

`.github/workflows/android-app.yml` baut bei jedem Push auf `tech-kev` (wenn
sich App oder Frontend ändern) eine signierte APK und veröffentlicht sie als
eigenes Release mit dem Tag `android-v<version>` (z. B. `android-v1.9.9.12`).
Das neueste ist als „Latest“ markiert, die letzten fünf bleiben erhalten.
Die Uhr-App liegt daneben als Vorabversion `wear-v<version>`, damit Obtainium sie
nicht auf dem Handy anbietet.
Updates installieren sich über die vorhandene App, die Daten bleiben erhalten.

**Über Obtainium (empfohlen):** In Obtainium „App hinzufügen“, als Quelle
`https://github.com/tech-kev/kept` eintragen und die Standardeinstellungen
lassen. Obtainium nimmt das neueste Release, liest die Version aus dem Tag und
meldet jeden neuen Build als Update.

**Direkt:** Die neueste APK liegt immer unter
`https://github.com/tech-kev/kept/releases/latest/download/kept-android.apk`.

Signiert wird mit einem eigenen Schlüssel. Er liegt in den Repo-Secrets
`KEPT_ANDROID_KEYSTORE_BASE64`, `ANDROID_KEPT_KEYSTORE_PASSWORD`,
`ANDROID_KEPT_KEY_ALIAS` und `ANDROID_KEPT_KEY_PASSWORD`. Geht der Schlüssel
verloren, lassen sich Updates nicht mehr über die installierte App legen.

Versionsname: Kept-Version aus `package.json` plus Nummer des Workflow-Laufs
(`1.9.9.12`), Versionscode = Nummer des Workflow-Laufs.

## Unterschiede zur offiziellen App

- Paket `de.techkev.kept`, läuft parallel zur offiziellen App.
- Kein Google-Play-Kopierschutz, keine Bewertungsabfrage, kein Kept-Cloud-Abo.
- Genaue Wecker ohne Rückfrage (`USE_EXACT_ALARM`), weil die App nicht über
  Google Play verteilt wird.
- Beim Teilen eines Links landet zusätzlich der Seitentitel in der Notiz.
- Smart Capture versteht Zeit- und Ortsangaben auch auf Deutsch.
- Die APK enthält nur arm64-Bibliotheken (alle aktuellen Android-Handys).
