# Kept (Fork tech-kev/kept)

Selbst betriebener Fork von [ericerkz/kept](https://github.com/ericerkz/kept) plus eigene Android-App.
Details zu Branches, Upstream-Sync, Image und Deployment stehen in `FORK.md`.

## Jira

Epic: **SOF-29** („Kept – Features und Bugs“). Nur Tickets unter diesem Epic anfassen.
Ablauf und Status wie in der globalen CLAUDE.md.

## Branches und Upstream

- Gearbeitet wird auf `tech-kev` (Default-Branch). `main` ist ein unveränderter Spiegel von Upstream, dort nie committen.
- Größere Änderungen auf einem Feature-Branch, dann mit Merge-Commit nach `tech-kev`.
- Der Fork ist eine eigenständige Weiterentwicklung (Kevin, 2026-12-08): so bauen, wie es technisch am besten ist,
  auch direkt in Upstream-Dateien, ohne Rücksicht auf konfliktfreie Merges. Upstream-Syncs weiter übernehmen,
  Konflikte selbst lösen (im Zweifel gewinnt der Fork-Stand). Größere Abweichungen kurz in `FORK.md` festhalten.
- Upstream ist englisch: Bestehende Dateien englisch weiterführen, Fork-Kommentare im Code mit `Fork tech-kev (SOF-xx):` kennzeichnen.
- Dateien mit CRLF (z. B. `translations/pl.json`) zeilenendenerhaltend bearbeiten.

## Deploy

1. Nach `tech-kev` pushen. Das baut über `build-image` das Image `ghcr.io/tech-kev/kept`.
2. Warten, bis `build-image` fertig ist (`gh run watch … -R tech-kev/kept`), sonst zieht Portainer das alte `latest`.
3. `~/scripts/deploy.sh kept https://github.com/tech-kev/kept 20012`

Erreichbar unter `http://192.168.0.204:20012`.

## Android-App

Liegt in `apps/android`. Ein Push auf `tech-kev` mit Änderungen an App oder Frontend baut über
`android-app.yml` eine signierte APK als eigenes Release `android-v<version>` (Obtainium-tauglich, die letzten fünf bleiben).
Frontend-Änderungen landen so automatisch in der App.

Ortserinnerungen, Smart Capture und der lokale Notizbestand („Auf diesem Gerät verwenden“) sind seit SOF-106
nur ausgeblendet. Den Code dafür nicht entfernen, Kevin will ihn vielleicht später wieder nutzen
(Details in `apps/android/README.md`).

## Lokal testen

- Frontend: `npx ng build --configuration development --watch` (Ausgabe `dist/keep`), vorher einmal `npm run translations:prepare`.
- Server: `PORT=<4xxx> DATA_DIR=/tmp/<ordner> node server/server.js` liefert API und `dist/keep` zusammen aus.
- Playwright-UI-Tests in `scripts/*-test.mjs` erwarten eine andere Browser-Revision als das Playwright-MCP.
  Keine weiteren Browser installieren (siehe `~/.local/share/TOOLS.md`), sondern eine temporäre Kopie
  mit `executablePath` auf `~/.cache/ms-playwright/chromium_headless_shell-*/…` und ohne Firefox starten.
  `scripts/label-highlight-test.mjs` schlägt auch auf dem unveränderten Stand fehl.
