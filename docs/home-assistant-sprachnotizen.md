# Notizen per Sprache über Home Assistant (SOF-30)

Fork-eigene Anleitung. Ein gesprochener Satz wie „Notiz Milch und Brot kaufen“
landet als neue Notiz in Kept. Kept selbst braucht dafür keine Änderung: Home
Assistant legt die Notiz über die normale API an (`POST /api/notes`) und meldet
sich mit dem Token für den lokalen MCP-Zugang an.

## Warum nicht direkt über Google Home?

Die Google-Assistant-Integration von Home Assistant gibt nur Geräte, Szenen und
Skripte an Google weiter. Frei diktierten Text reicht Google nicht an Home
Assistant durch, und eigene Sprachbefehle mit Text („Conversational Actions“)
hat Google 2023 abgeschaltet. „Hey Google, Notiz …“ landet deshalb immer in
Google Keep.

Gesprochen wird stattdessen mit **Home Assistant Assist**:

- Android-Handy: Home-Assistant-App als Standard-Assistenten einstellen
  (Einstellungen → Apps → Standard-Apps → Digitaler Assistent), dann per
  Power-Taste oder Wischgeste.
- Pixel Watch: Assist-Kachel bzw. -Komplikation der Home-Assistant-App.
- Assist-Satelliten (z. B. Home Assistant Voice), falls vorhanden.

Alle Pipelines in dieser Installation sind auf Deutsch eingestellt, die Sätze
unten sind deshalb deutsch.

## 1. Token in Kept erzeugen

1. In Kept anmelden → **Einstellungen** → **Externer Zugriff** →
   **Lokaler MCP-Zugang** aktivieren.
2. Den angezeigten Token (`kept_mcp_…`) sofort kopieren, Kept zeigt ihn nur
   einmal an.

Der Token darf nur Notizen, Labels, Erinnerungen und Anhänge bearbeiten, keine
Kontoeinstellungen. Gesperrte Notizen und endgültiges Löschen bleiben aus.
„Neuen Token erzeugen“ oder Abschalten des Zugangs macht ihn sofort ungültig.

## 2. Home Assistant: Token und REST-Befehl

`secrets.yaml` (File-Editor-App), mit dem Token aus Schritt 1:

```yaml
kept_auth_header: "Bearer kept_mcp_HIER_DER_TOKEN"
```

`configuration.yaml`:

```yaml
rest_command:
  kept_notiz_anlegen:
    url: "http://192.168.0.204:20012/api/notes"
    method: post
    headers:
      Authorization: !secret kept_auth_header
    content_type: "application/json"
    payload: '{{ {"noteTitle": titel | default(""), "noteBody": text} | to_json }}'
```

Danach unter **Entwicklerwerkzeuge → YAML** die Konfiguration prüfen und
**REST-Befehle** neu laden. Ein Neustart ist nicht nötig.

Test unter **Entwicklerwerkzeuge → Aktionen**:

```yaml
action: rest_command.kept_notiz_anlegen
data:
  text: Testnotiz aus Home Assistant
```

Die Antwort muss `status: 201` enthalten, die Notiz erscheint sofort in Kept.

## 3. Automation mit Satz-Trigger

Neue Automation, im Editor **In YAML bearbeiten**:

```yaml
alias: Kept – Notiz per Sprache
description: >-
  Legt aus einem gesprochenen Satz eine Kept-Notiz an (SOF-30). Der Text nach
  dem Stichwort wird zum Notizinhalt.
mode: queued
max: 10
triggers:
  - trigger: conversation
    command:
      - "Notiz {text}"
      - "Neue Notiz {text}"
      - "Notiere {text}"
      - "Merk dir {text}"
      - "Schreib auf {text}"
actions:
  - action: rest_command.kept_notiz_anlegen
    data:
      text: "{{ trigger.slots.text }}"
    response_variable: kept
    continue_on_error: true
  - if:
      - condition: template
        value_template: "{{ kept is defined and kept.status == 201 }}"
    then:
      - set_conversation_response: "Notiz gespeichert."
    else:
      - set_conversation_response: "Das hat nicht geklappt, Kept ist nicht erreichbar."
```

`mode: queued`, damit zwei schnell hintereinander gesprochene Notizen nicht
verloren gehen. Die Template-Bedingung ist nötig, weil der HTTP-Status nur in
der Antwortvariable steht.

Testen ohne Mikrofon: Assist-Dialog öffnen (Sprechblase oben rechts) und
„Notiz Milch und Brot kaufen“ tippen.

## Grenzen

- Satz-Trigger wirken nur mit dem eingebauten Agenten
  (`conversation.home_assistant`). Alle vier Pipelines nutzen ihn.
- Der Satz muss mit einem der Stichwörter beginnen. Weitere lassen sich unter
  `command` ergänzen.
- Ändert sich Adresse oder Port von Kept, muss `url` im REST-Befehl mitziehen.
