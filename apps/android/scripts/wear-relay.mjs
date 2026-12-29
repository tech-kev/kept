#!/usr/bin/env node
// Ersatz für die Wear Data Layer beim Testen mit zwei Emulatoren.
//
// Echte Emulatoren lassen sich nur mit Google-Konto und Companion-App koppeln.
// Die Debug-Builds beider Apps können stattdessen über diesen Server reden
// (src/debug/…/Relay*.kt). Er bildet nach, was die Data Layer garantiert:
// DataItems bleiben liegen, bis ihr Besitzer sie löscht, Nachrichten kommen nur
// bei bestehender Verbindung an.
//
//   node scripts/wear-relay.mjs 4392
//   adb -s <gerät> shell "run-as de.techkev.kept.debug sh -c 'echo http://10.0.2.2:4392 > files/relay.txt'"
//   curl -X POST localhost:4392/connected -d false     # Verbindung trennen
import { createServer } from 'node:http';

const port = Number(process.argv[2] || 4392);
let connected = true;
// Was jede Seite selbst geschrieben hat und was davon bei der anderen angekommen ist.
const own = { watch: new Map(), phone: new Map() };
const seen = { watch: new Map(), phone: new Map() };
const other = { watch: 'phone', phone: 'watch' };
const waiting = { watch: [], phone: [] };
const events = { watch: [], phone: [] };

function notify(side, event) {
  events[side].push(event);
  const resolve = waiting[side].shift();
  if (resolve) resolve();
}

function synchronize() {
  if (!connected) return;
  for (const from of ['watch', 'phone']) {
    const target = seen[other[from]];
    for (const [path, value] of own[from]) {
      if (target.get(path) === value) continue;
      target.set(path, value);
      notify(other[from], 'data');
    }
    for (const path of [...target.keys()]) if (!own[from].has(path)) target.delete(path);
  }
}

createServer(async (req, res) => {
  const url = new URL(req.url, 'http://relay');
  const [, side, what] = url.pathname.split('/');
  const path = url.searchParams.get('path');
  let body = '';
  for await (const chunk of req) body += chunk;
  const send = (value, status = 200) => {
    res.writeHead(status, { 'content-type': 'application/json' });
    res.end(JSON.stringify(value));
  };
  if (side === 'connected') {
    if (req.method === 'POST') connected = body.trim() === 'true';
    synchronize();
    return send({ connected });
  }
  if (!own[side]) return send({ error: 'unknown side' }, 404);
  if (what === 'item' && req.method === 'PUT') own[side].set(path, body);
  else if (what === 'item' && req.method === 'DELETE') own[side].delete(path);
  else if (what === 'own') return send(Object.fromEntries(own[side]));
  else if (what === 'seen') return send(Object.fromEntries(seen[side]));
  else if (what === 'message') {
    if (connected) notify(other[side], 'message');
    return send({ delivered: connected });
  } else if (what === 'events') {
    if (!events[side].length) {
      await new Promise(resolve => {
        const timer = setTimeout(resolve, 20_000);
        waiting[side].push(() => { clearTimeout(timer); resolve(); });
      });
    }
    return send(events[side].splice(0));
  } else return send({ error: 'unknown call' }, 404);
  synchronize();
  send({ ok: true });
}).listen(port, () => console.log(`wear relay on ${port}`));
