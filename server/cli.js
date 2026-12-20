#!/usr/bin/env node
// Fork tech-kev (SOF-29): Verwaltungsbefehle für OIDC-Verknüpfungen.
//
// Verknüpft bestehende Kept-Konten vorab mit einer OIDC-Identität (issuer, sub),
// ohne dass sich jemand anmelden muss. Im Container:
//
//   docker exec kept-app node server/cli.js link-oidc <benutzername> <sub>
//   docker exec kept-app node server/cli.js unlink-oidc <benutzername>
//   docker exec kept-app node server/cli.js list-oidc
//
// Der Issuer kommt aus KEPT_OIDC_ISSUER, abweichend per --issuer <url>.
// Die Datenbank wie beim Server: SQLITE_PATH, sonst DATA_DIR/kept.sqlite.
const fs = require('node:fs');
const path = require('node:path');
const sqlite3 = require('sqlite3');

const USAGE = `Aufruf:
  node server/cli.js link-oidc <benutzername> <sub> [--issuer <url>]
  node server/cli.js unlink-oidc <benutzername> [--issuer <url>]
  node server/cli.js list-oidc [--issuer <url>]

<sub> ist der "sub"-Claim des Providers (bei Authentik die gehashte User-ID, 64 Hex-Zeichen).
Ohne --issuer gilt KEPT_OIDC_ISSUER. Der Issuer muss exakt dem Wert aus der Discovery entsprechen.`;

function databasePath(env = process.env) {
  const dataDir = env.DATA_DIR || path.join(__dirname, '..', 'data');
  return env.SQLITE_PATH || path.join(dataDir, 'kept.sqlite');
}

// Läuft der Befehl als root (docker exec ohne -u), auf den Besitzer der Datenbank
// wechseln. Sonst gehörten neu angelegte WAL-Dateien root und der Server
// (PUID/PGID) könnte nicht mehr schreiben.
function dropRootPrivileges(file) {
  if (typeof process.getuid !== 'function' || process.getuid() !== 0) return;
  const { uid, gid } = fs.statSync(file);
  if (uid === 0) return;
  process.setgid(gid);
  process.setuid(uid);
}

function parseArgs(argv) {
  const positional = [];
  let issuer = '';
  for (let index = 0; index < argv.length; index++) {
    if (argv[index] === '--issuer') issuer = String(argv[++index] || '');
    else if (argv[index].startsWith('--issuer=')) issuer = argv[index].slice('--issuer='.length);
    else if (argv[index] === '-h' || argv[index] === '--help') return { help: true };
    else positional.push(argv[index]);
  }
  return { command: positional[0], args: positional.slice(1), issuer: issuer.trim() };
}

function openDatabase(file) {
  const db = new sqlite3.Database(file, sqlite3.OPEN_READWRITE);
  db.configure('busyTimeout', 5000);
  const call = method => (sql, params = []) => new Promise((resolve, reject) =>
    db[method](sql, params, function callback(error, result) {
      if (error) reject(error);
      else resolve(method === 'run' ? { changes: this.changes } : result);
    }));
  return { get: call('get'), all: call('all'), run: call('run'), close: () => new Promise(resolve => db.close(resolve)) };
}

class CliError extends Error {}

async function findUser(db, username) {
  const normalized = String(username || '').trim().toLowerCase();
  if (!normalized) throw new CliError('Benutzername fehlt.');
  const user = await db.get('SELECT id, username, role, enabled FROM users WHERE username = ?', [normalized]);
  if (!user) throw new CliError(`Kein Kept-Konto mit dem Benutzernamen "${normalized}".`);
  return user;
}

async function linkOidc(db, issuer, username, subject) {
  const sub = String(subject || '').trim();
  if (!sub) throw new CliError('sub fehlt.');
  const user = await findUser(db, username);
  const owner = await db.get('SELECT users.username FROM oidc_identities JOIN users ON users.id = oidc_identities.userId WHERE issuer = ? AND subject = ?', [issuer, sub]);
  if (owner && owner.username !== user.username) {
    throw new CliError(`Dieser sub ist bereits mit "${owner.username}" verknüpft. Erst dort lösen: unlink-oidc ${owner.username}`);
  }
  if (owner) return `"${user.username}" ist bereits mit diesem sub verknüpft.`;
  const existing = await db.get('SELECT subject FROM oidc_identities WHERE issuer = ? AND userId = ?', [issuer, user.id]);
  if (existing) {
    throw new CliError(`"${user.username}" ist bereits mit einem anderen sub dieses Issuers verknüpft. Erst lösen: unlink-oidc ${user.username}`);
  }
  const now = new Date().toISOString();
  await db.run('INSERT INTO oidc_identities (issuer, subject, userId, email, createdAt, updatedAt) VALUES (?, ?, ?, NULL, ?, ?)',
    [issuer, sub, user.id, now, now]);
  return `Verknüpft: "${user.username}" ↔ sub ${sub} (${issuer})${user.enabled ? '' : ' – Hinweis: das Konto ist deaktiviert'}`;
}

async function unlinkOidc(db, issuer, username) {
  const user = await findUser(db, username);
  const { changes } = await db.run('DELETE FROM oidc_identities WHERE issuer = ? AND userId = ?', [issuer, user.id]);
  return changes ? `Verknüpfung von "${user.username}" gelöst (${issuer}).` : `"${user.username}" war nicht verknüpft (${issuer}).`;
}

async function listOidc(db, issuer) {
  const rows = await db.all(`SELECT users.username, users.role, oidc_identities.issuer, oidc_identities.subject, oidc_identities.createdAt
    FROM oidc_identities JOIN users ON users.id = oidc_identities.userId
    ${issuer ? 'WHERE oidc_identities.issuer = ?' : ''} ORDER BY users.username`, issuer ? [issuer] : []);
  if (!rows.length) return 'Keine OIDC-Verknüpfungen.';
  return rows.map(row => `${row.username} (${row.role})  sub ${row.subject}  ${row.issuer}  seit ${row.createdAt}`).join('\n');
}

async function main(argv = process.argv.slice(2), env = process.env) {
  const { help, command, args = [], issuer: issuerArg } = parseArgs(argv);
  if (help || !command) return { output: USAGE, code: help ? 0 : 1 };
  if (!['link-oidc', 'unlink-oidc', 'list-oidc'].includes(command)) return { output: `Unbekannter Befehl "${command}".\n\n${USAGE}`, code: 1 };
  const issuer = issuerArg || String(env.KEPT_OIDC_ISSUER || '').trim();
  if (!issuer && command !== 'list-oidc') return { output: 'Kein Issuer: KEPT_OIDC_ISSUER setzen oder --issuer <url> angeben.', code: 1 };

  const file = databasePath(env);
  if (!fs.existsSync(file)) return { output: `Datenbank nicht gefunden: ${file}`, code: 1 };
  dropRootPrivileges(file);
  const db = openDatabase(file);
  try {
    if (!await db.get("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'oidc_identities'")) {
      throw new CliError('Die Datenbank hat noch keine OIDC-Tabellen. Kept einmal starten.');
    }
    if (command === 'link-oidc') {
      if (args.length !== 2) throw new CliError(USAGE);
      return { output: await linkOidc(db, issuer, args[0], args[1]), code: 0 };
    }
    if (command === 'unlink-oidc') {
      if (args.length !== 1) throw new CliError(USAGE);
      return { output: await unlinkOidc(db, issuer, args[0]), code: 0 };
    }
    return { output: await listOidc(db, issuerArg), code: 0 };
  } catch (error) {
    if (error instanceof CliError) return { output: error.message, code: 1 };
    throw error;
  } finally {
    await db.close();
  }
}

if (require.main === module) {
  main().then(({ output, code }) => {
    (code ? console.error : console.log)(output);
    process.exitCode = code;
  }, error => {
    console.error(error);
    process.exitCode = 1;
  });
}

module.exports = { main, databasePath };
