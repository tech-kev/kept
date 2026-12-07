#!/usr/bin/env node
// Bereitet das Web-Frontend für die Android-App vor:
//   1. optional: Angular-Build im Repo-Root (npm run build)
//   2. dist/keep nach apps/android/www kopieren
//   3. die Android-Schicht aus web/ einbinden (Bootstrap, Shell-Skript, CSS)
//
// Aufruf: node scripts/prepare-web.mjs [--build]
// Danach übernimmt `cap sync android` den Inhalt von www in das Android-Projekt.

import { execSync } from 'node:child_process';
import { cpSync, existsSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const appDir = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const repoRoot = resolve(appDir, '../..');
const distDir = join(repoRoot, 'dist/keep');
const webDir = join(appDir, 'web');
const outDir = join(appDir, 'www');

if (process.argv.includes('--build') || !existsSync(join(distDir, 'index.html'))) {
  console.log('> Angular-Build im Repo-Root');
  execSync('npm run build', { cwd: repoRoot, stdio: 'inherit' });
}

rmSync(outDir, { recursive: true, force: true });
cpSync(distDir, outDir, { recursive: true });
for (const file of readdirSync(webDir)) cpSync(join(webDir, file), join(outDir, file));

const indexPath = join(outDir, 'index.html');
let html = readFileSync(indexPath, 'utf8');

function inject(pattern, replacement, what) {
  if (!pattern.test(html)) throw new Error(`index.html: Einfügepunkt für ${what} nicht gefunden`);
  html = html.replace(pattern, replacement);
}

// Randlos zeichnen: env(safe-area-inset-*) liefert nur mit viewport-fit=cover Werte.
inject(/<meta name="viewport" content="([^"]*)"/, (match, content) =>
  content.includes('viewport-fit')
    ? match
    : `<meta name="viewport" content="${content}, viewport-fit=cover"`, 'viewport-fit');

// Bootstrap vor allen anderen Skripten, damit KEPT_API_URL beim Laden von Angular steht.
// Die HTTP-Bridge muss fetch/XMLHttpRequest ersetzen, bevor Angular sie benutzt.
inject(
  /<head>/,
  '<head>\n  <script src="kept-android-bootstrap.js"></script>\n  <script src="kept-http-bridge.js"></script>',
  'Bootstrap'
);

// Android-CSS nach den Angular-Styles, damit es bei gleicher Spezifität gewinnt.
const styleLinks = [...html.matchAll(/<link rel="stylesheet" href="styles[^"]*\.css"[^>]*>/g)];
if (!styleLinks.length) throw new Error('index.html: Stylesheet von Angular nicht gefunden');
const lastStyle = styleLinks.at(-1);
const insertAt = lastStyle.index + lastStyle[0].length;
// kept-android-keep.css: Optik wie die Google-Keep-App (SOF-106).
html = `${html.slice(0, insertAt)}\n  <link rel="stylesheet" href="kept-android.css">\n  <link rel="stylesheet" href="kept-android-keep.css">${html.slice(insertAt)}`;

inject(/<\/body>/, '  <script src="kept-android-shell.js" defer></script>\n</body>', 'Shell-Skript');

writeFileSync(indexPath, html);
console.log(`> Web-Frontend vorbereitet: ${outDir}`);
