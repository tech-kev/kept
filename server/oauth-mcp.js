const { stripTrailingSlashes } = require('./text-utils');
const { secretValue } = require('./secret-files');
const crypto = require('crypto');
const express = require('express');
const { createClientMetadataResolver, validRedirectUri, redirectUriMatches } = require('./oauth-client-metadata');

const ACCESS_TOKEN_TTL_SECONDS = 60 * 60;
const REFRESH_TOKEN_TTL_SECONDS = 30 * 24 * 60 * 60;
const AUTHORIZATION_CODE_TTL_SECONDS = 5 * 60;
const PENDING_TTL_SECONDS = 10 * 60;
const SUPPORTED_SCOPES = ['kept.read', 'kept.write'];
const MCP_INTERNAL_HEADER = 'x-kept-mcp-internal';
const MCP_INTERNAL_SECRET = crypto.randomBytes(32).toString('base64url');

function sha256(value) {
  return crypto.createHash('sha256').update(String(value || '')).digest('hex');
}

function randomToken(prefix) {
  return `${prefix}${crypto.randomBytes(32).toString('base64url')}`;
}

function addSeconds(seconds) {
  return new Date(Date.now() + seconds * 1000).toISOString();
}

function baseUrlFor(req) {
  return stripTrailingSlashes(process.env.BASE_URL || `${req.protocol}://${req.get('host')}`);
}

function safeJson(value, fallback) {
  try { return JSON.parse(value); } catch { return fallback; }
}

function escapeHtml(value) {
  return String(value ?? '').replace(/[&<>"']/g, character => ({
    '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'
  })[character]);
}

function oauthError(res, status, error, description) {
  return res.status(status).json({ error, error_description: description });
}

function parseScopes(value) {
  return [...new Set(String(value || '').split(/\s+/).filter(Boolean))];
}

function validScopes(value) {
  const scopes = parseScopes(value);
  return scopes.length > 0 && scopes.every(scope => SUPPORTED_SCOPES.includes(scope));
}

function appendRedirect(urlValue, values) {
  const url = new URL(urlValue);
  Object.entries(values).forEach(([key, value]) => {
    if (value !== undefined && value !== null && value !== '') url.searchParams.set(key, String(value));
  });
  return url.toString();
}

function htmlPage(title, body, script = '') {
  return `<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>${escapeHtml(title)} - Kept</title><style>
  :root{color-scheme:light dark;font-family:system-ui,-apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif;background:#f6f7f8;color:#202124}*{box-sizing:border-box}body{margin:0;min-height:100vh;display:grid;place-items:center;padding:24px}.panel{width:min(520px,100%);background:#fff;border:1px solid #dadce0;border-radius:8px;padding:28px;box-shadow:0 8px 28px #0002}.brand{font-size:18px;font-weight:700;color:#f9ab00;margin-bottom:24px}h1{font-size:25px;margin:0 0 12px}p{line-height:1.5;color:#5f6368}.scopes{padding:0;list-style:none;margin:20px 0}.scopes li{padding:10px 0;border-top:1px solid #eee}.actions{display:flex;gap:10px;justify-content:flex-end;margin-top:24px}button,a.button{appearance:none;border:1px solid #dadce0;border-radius:5px;padding:10px 16px;background:#fff;color:#202124;font:inherit;text-decoration:none;cursor:pointer}.primary{background:#1a73e8!important;border-color:#1a73e8!important;color:#fff!important}.error{color:#b3261e}@media(prefers-color-scheme:dark){:root{background:#202124;color:#e8eaed}.panel{background:#292a2d;border-color:#5f6368}p{color:#bdc1c6}.scopes li{border-color:#3c4043}button,a.button{background:#292a2d;color:#e8eaed;border-color:#5f6368}}
  .registration-form{display:grid;gap:16px}.registration-form label{display:grid;gap:6px;font-size:14px}.registration-form input{box-sizing:border-box;width:100%;min-width:0;border:1px solid #9aa0a6;border-radius:5px;background:transparent;color:inherit;padding:10px;font:inherit;font-size:16px}.registration-form .actions{margin-top:4px}
  </style></head><body><main class="panel"><div class="brand">Kept</div>${body}</main>${script ? `<script>${script}</script>` : ''}</body></html>`;
}

async function initOAuthTables({ run, all }) {
  await run(`CREATE TABLE IF NOT EXISTS oauth_clients (
    clientId TEXT PRIMARY KEY, clientName TEXT NOT NULL, redirectUris TEXT NOT NULL,
    createdAt TEXT NOT NULL
  )`);
  await run(`CREATE TABLE IF NOT EXISTS oauth_pending_authorizations (
    requestHash TEXT PRIMARY KEY, clientId TEXT NOT NULL, redirectUri TEXT NOT NULL,
    state TEXT, codeChallenge TEXT NOT NULL, resource TEXT NOT NULL, scope TEXT NOT NULL,
    createdAt TEXT NOT NULL, expiresAt TEXT NOT NULL
  )`);
  await run(`CREATE TABLE IF NOT EXISTS oauth_grants (
    id INTEGER PRIMARY KEY AUTOINCREMENT, userId INTEGER NOT NULL,
    clientId TEXT NOT NULL, clientName TEXT NOT NULL, resource TEXT NOT NULL,
    scope TEXT NOT NULL, authorizedAt TEXT NOT NULL, lastUsedAt TEXT,
    FOREIGN KEY(userId) REFERENCES users(id) ON DELETE CASCADE,
    UNIQUE(userId, clientId, resource)
  )`);
  const authorizationCodeColumns = await all('PRAGMA table_info(oauth_authorization_codes)');
  if (authorizationCodeColumns.some(column => column.name === 'mcpTokenId')) {
    // OAuth grants were briefly tied to the local MCP token. Access tokens are
    // deliberately invalidated while moving to independent per-app grants.
    await run('DROP TABLE IF EXISTS oauth_authorization_codes');
    await run('DROP TABLE IF EXISTS oauth_access_tokens');
    await run('DROP TABLE IF EXISTS oauth_refresh_tokens');
  }
  await run(`CREATE TABLE IF NOT EXISTS oauth_authorization_codes (
    codeHash TEXT PRIMARY KEY, clientId TEXT NOT NULL, userId INTEGER NOT NULL,
    grantId INTEGER NOT NULL, redirectUri TEXT NOT NULL, codeChallenge TEXT NOT NULL,
    resource TEXT NOT NULL, scope TEXT NOT NULL, createdAt TEXT NOT NULL,
    expiresAt TEXT NOT NULL, usedAt TEXT,
    FOREIGN KEY(userId) REFERENCES users(id) ON DELETE CASCADE,
    FOREIGN KEY(grantId) REFERENCES oauth_grants(id) ON DELETE CASCADE
  )`);
  await run(`CREATE TABLE IF NOT EXISTS oauth_access_tokens (
    tokenHash TEXT PRIMARY KEY, userId INTEGER NOT NULL, grantId INTEGER NOT NULL,
    clientId TEXT NOT NULL, resource TEXT NOT NULL, scope TEXT NOT NULL,
    createdAt TEXT NOT NULL, expiresAt TEXT NOT NULL, revokedAt TEXT,
    FOREIGN KEY(userId) REFERENCES users(id) ON DELETE CASCADE,
    FOREIGN KEY(grantId) REFERENCES oauth_grants(id) ON DELETE CASCADE
  )`);
  await run(`CREATE TABLE IF NOT EXISTS oauth_refresh_tokens (
    tokenHash TEXT PRIMARY KEY, userId INTEGER NOT NULL, grantId INTEGER NOT NULL,
    clientId TEXT NOT NULL, resource TEXT NOT NULL, scope TEXT NOT NULL,
    createdAt TEXT NOT NULL, expiresAt TEXT NOT NULL, revokedAt TEXT,
    FOREIGN KEY(userId) REFERENCES users(id) ON DELETE CASCADE,
    FOREIGN KEY(grantId) REFERENCES oauth_grants(id) ON DELETE CASCADE
  )`);
  await run(`CREATE TABLE IF NOT EXISTS oauth_audit_events (
    id INTEGER PRIMARY KEY AUTOINCREMENT, userId INTEGER NOT NULL,
    grantId INTEGER NOT NULL, method TEXT NOT NULL, path TEXT NOT NULL,
    status INTEGER NOT NULL, createdAt TEXT NOT NULL,
    FOREIGN KEY(userId) REFERENCES users(id) ON DELETE CASCADE,
    FOREIGN KEY(grantId) REFERENCES oauth_grants(id) ON DELETE CASCADE
  )`);
  await run(`CREATE TABLE IF NOT EXISTS oidc_flows (
    stateHash TEXT PRIMARY KEY, codeVerifier TEXT NOT NULL, nonce TEXT NOT NULL,
    oauthRequest TEXT, linkUserId INTEGER, returnUrl TEXT, createdAt TEXT NOT NULL, expiresAt TEXT NOT NULL
  )`);
  const oidcFlowColumns = await all('PRAGMA table_info(oidc_flows)');
  if (!oidcFlowColumns.some(column => column.name === 'linkUserId')) {
    await run('ALTER TABLE oidc_flows ADD COLUMN linkUserId INTEGER');
  }
  if (!oidcFlowColumns.some(column => column.name === 'returnUrl')) {
    await run('ALTER TABLE oidc_flows ADD COLUMN returnUrl TEXT');
  }
  await run(`CREATE TABLE IF NOT EXISTS oidc_identities (
    issuer TEXT NOT NULL, subject TEXT NOT NULL, userId INTEGER NOT NULL,
    email TEXT, createdAt TEXT NOT NULL, updatedAt TEXT NOT NULL,
    PRIMARY KEY(issuer, subject), FOREIGN KEY(userId) REFERENCES users(id) ON DELETE CASCADE
  )`);
  await run('CREATE INDEX IF NOT EXISTS idx_oidc_identities_user_issuer ON oidc_identities(userId, issuer)');
  await run(`CREATE TABLE IF NOT EXISTS oidc_login_codes (
    codeHash TEXT PRIMARY KEY, userId INTEGER NOT NULL, createdAt TEXT NOT NULL,
    expiresAt TEXT NOT NULL, usedAt TEXT, mfa INTEGER NOT NULL DEFAULT 0,
    FOREIGN KEY(userId) REFERENCES users(id) ON DELETE CASCADE
  )`);
  // Fork tech-kev (SOF-29): remembers whether the provider reported MFA (amr).
  if (!(await all('PRAGMA table_info(oidc_login_codes)')).some(column => column.name === 'mfa')) {
    await run('ALTER TABLE oidc_login_codes ADD COLUMN mfa INTEGER NOT NULL DEFAULT 0');
  }
  await run(`CREATE TABLE IF NOT EXISTS oidc_registrations (
    tokenHash TEXT PRIMARY KEY, issuer TEXT NOT NULL, clientId TEXT NOT NULL, subject TEXT NOT NULL,
    email TEXT, displayName TEXT, username TEXT, returnUrl TEXT, oauthRequest TEXT,
    createdAt TEXT NOT NULL, expiresAt TEXT NOT NULL, usedAt TEXT
  )`);
  const now = new Date().toISOString();
  await run('DELETE FROM oauth_pending_authorizations WHERE expiresAt <= ?', [now]);
  await run('DELETE FROM oauth_authorization_codes WHERE expiresAt <= ?', [now]);
  await run('DELETE FROM oauth_access_tokens WHERE expiresAt <= ? OR revokedAt IS NOT NULL', [now]);
  await run('DELETE FROM oauth_refresh_tokens WHERE expiresAt <= ? OR revokedAt IS NOT NULL', [now]);
  await run('DELETE FROM oidc_flows WHERE expiresAt <= ?', [now]);
  await run('DELETE FROM oidc_login_codes WHERE expiresAt <= ?', [now]);
  await run('DELETE FROM oidc_registrations WHERE expiresAt <= ? OR usedAt IS NOT NULL', [now]);
}

async function resolveOAuthAccessToken(token, { get }) {
  if (!String(token || '').startsWith('kept_oauth_')) return null;
  return get(
    `SELECT users.*, oauth_grants.id AS oauthGrantId,
            oauth_access_tokens.scope AS oauthScope, oauth_access_tokens.clientId AS oauthClientId,
            oauth_access_tokens.resource AS oauthResource
     FROM oauth_access_tokens
     JOIN users ON users.id = oauth_access_tokens.userId
     JOIN oauth_grants ON oauth_grants.id = oauth_access_tokens.grantId
     WHERE oauth_access_tokens.tokenHash = ? AND oauth_access_tokens.revokedAt IS NULL
       AND oauth_access_tokens.expiresAt > ? AND users.enabled = 1 AND users.oauthEnabled = 1`,
    [sha256(token), new Date().toISOString()]
  );
}

function oauthTokenCanCallApi(access, req) {
  if (!access?.oauthClientId) return true;
  if (String(access.oauthResource || '').endsWith('/api')) return true;
  return String(access.oauthResource || '').endsWith('/mcp')
    && req.header(MCP_INTERNAL_HEADER) === MCP_INTERNAL_SECRET;
}

function envFlag(name, fallback) {
  const value = String(process.env[name] ?? '').trim().toLowerCase();
  if (['1', 'true', 'yes', 'on'].includes(value)) return true;
  if (['0', 'false', 'no', 'off'].includes(value)) return false;
  return fallback;
}

function oidcSettings() {
  const issuer = String(process.env.KEPT_OIDC_ISSUER || '').trim();
  const clientId = String(process.env.KEPT_OIDC_CLIENT_ID || '').trim();
  // Fork tech-kev (SOF-29): hardening for Authentik, see README "Sign in with Authentik".
  const allowedGroups = String(process.env.KEPT_OIDC_ALLOWED_GROUPS || '').split(',').map(group => group.trim()).filter(Boolean);
  return {
    // KEPT_OIDC_ENABLED=false switches a configured provider off; unset keeps "on when configured".
    enabled: envFlag('KEPT_OIDC_ENABLED', true) && !!(issuer && clientId), issuer, clientId,
    clientSecret: secretValue('KEPT_OIDC_CLIENT_SECRET'),
    name: String(process.env.KEPT_OIDC_NAME || 'Single sign-on').trim() || 'Single sign-on',
    buttonLabel: String(process.env.KEPT_OIDC_BUTTON_LABEL || '').trim(),
    scopes: String(process.env.KEPT_OIDC_SCOPES || 'openid profile email').trim(),
    allowedGroups,
    // Creating accounts through OIDC is off by default and needs a group check.
    autoCreate: envFlag('KEPT_OIDC_AUTO_CREATE', false) && allowedGroups.length > 0,
    // Skip Kept's own 2FA only when the provider reports MFA in the amr claim.
    trustMfa: envFlag('KEPT_OIDC_TRUST_MFA', true)
  };
}

function oidcGroupAllowed(settings, claims) {
  if (!settings.allowedGroups.length) return true;
  const groups = Array.isArray(claims?.groups) ? claims.groups.map(String) : [];
  return settings.allowedGroups.some(group => groups.includes(group));
}

function warnOidcConfiguration() {
  if (envFlag('KEPT_OIDC_AUTO_CREATE', false) && !oidcSettings().allowedGroups.length) {
    console.warn('[oidc] KEPT_OIDC_AUTO_CREATE is ignored: it requires KEPT_OIDC_ALLOWED_GROUPS.');
  }
}

function passwordLoginDisabled() {
  return ['1', 'true'].includes(String(process.env.KEPT_DISABLE_PASSWORD_LOGIN || '').trim().toLowerCase());
}

function requirePasswordLoginEnabled(_req, res, next) {
  if (passwordLoginDisabled()) {
    return res.status(403).json({ code: 'PASSWORD_LOGIN_DISABLED', error: 'Password sign-in is disabled on this server. Please use single sign-on.' });
  }
  next();
}

async function validateOidcOnlyConfiguration({ get }) {
  warnOidcConfiguration();
  if (!passwordLoginDisabled()) return;
  const settings = oidcSettings();
  const help = 'Remove KEPT_DISABLE_PASSWORD_LOGIN, finish OIDC setup and link an enabled administrator, then enable it and restart.';
  if (!settings.enabled || !String(process.env.BASE_URL || '').trim()) {
    throw new Error(`KEPT_DISABLE_PASSWORD_LOGIN requires BASE_URL, KEPT_OIDC_ISSUER and KEPT_OIDC_CLIENT_ID (and KEPT_OIDC_ENABLED not set to false). ${help}`);
  }
  try {
    const issuer = new URL(settings.issuer), base = new URL(process.env.BASE_URL);
    const localIssuer = ['localhost', '127.0.0.1', '[::1]'].includes(issuer.hostname);
    if (!(issuer.protocol === 'https:' || (issuer.protocol === 'http:' && localIssuer)) || issuer.username || issuer.password || issuer.search || issuer.hash ||
        !['http:', 'https:'].includes(base.protocol) || base.username || base.password || base.search || base.hash) throw new Error();
  } catch {
    throw new Error(`KEPT_DISABLE_PASSWORD_LOGIN requires valid OIDC issuer and BASE_URL addresses. ${help}`);
  }
  const administrator = await get(`SELECT users.id FROM users JOIN oidc_identities ON oidc_identities.userId = users.id
    WHERE users.role = 'admin' AND users.enabled = 1 AND oidc_identities.issuer = ? LIMIT 1`, [settings.issuer]);
  if (!administrator) throw new Error(`KEPT_DISABLE_PASSWORD_LOGIN requires an enabled administrator linked to the configured OIDC provider. ${help}`);
}

function validOidcReturnUrl(value) {
  if (!value) return '';
  let parsed;
  try { parsed = new URL(String(value)); } catch { return ''; }
  if (parsed.protocol !== 'kept:' || parsed.hostname !== 'auth' || parsed.pathname !== '/oidc') return '';
  if (parsed.username || parsed.password || parsed.search || parsed.hash) return '';
  return 'kept://auth/oidc';
}

const NATIVE_OIDC_STATE_PREFIX = 'native.';

function oidcReturnTarget(flow, params) {
  const returnUrl = validOidcReturnUrl(flow?.returnUrl);
  if (!returnUrl) return '';
  const target = new URL(returnUrl);
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== null && String(value) !== '') target.searchParams.set(key, String(value));
  }
  return target.toString();
}

const OIDC_TIMEOUT_SECONDS = Number(process.env.KEPT_OIDC_TIMEOUT_SECONDS) > 0 ? Number(process.env.KEPT_OIDC_TIMEOUT_SECONDS) : 10;
let oidcModulePromise;
let oidcConfigPromise;
async function oidcClient(settings) {
  oidcModulePromise ||= import('openid-client');
  const client = await oidcModulePromise;
  const issuerUrl = new URL(settings.issuer);
  const isLoopback = issuerUrl.hostname === 'localhost' || issuerUrl.hostname === '127.0.0.1' || issuerUrl.hostname === '::1';
  // Fork tech-kev (SOF-29): give up on an unreachable provider after 10 s (default 30 s)
  // and accept 60 s of clock skew on exp/iat (default 30 s).
  oidcConfigPromise ||= client.discovery(
    issuerUrl, settings.clientId,
    { ...(settings.clientSecret ? { client_secret: settings.clientSecret } : {}), [client.clockTolerance]: 60 },
    undefined,
    { timeout: OIDC_TIMEOUT_SECONDS, ...(isLoopback ? { execute: [client.allowInsecureRequests] } : {}) }
  ).catch(error => {
    // Fork tech-kev (SOF-139): don't cache a failed discovery (e.g. the provider
    // was unreachable while Kept started); retry it on the next sign-in.
    oidcConfigPromise = undefined;
    throw error;
  });
  return { client, config: await oidcConfigPromise };
}

// Fork tech-kev (SOF-139): one readable line for the server log. openid-client
// errors carry the provider's error code and description in separate fields.
function describeOidcError(error) {
  const parts = [error?.name, error?.code, error?.error, error?.error_description, error?.message, error?.cause?.message]
    .filter(part => typeof part === 'string' && part.trim());
  return [...new Set(parts)].join(' / ').slice(0, 500) || String(error).slice(0, 500);
}

function mountOAuthAndMcpRoutes(app, dependencies) {
  const { get, all, run, asyncRoute, requireAuth, createSession, browserSessions, oauthRegistrationLimiter, oauthTokenLimiter, internalBaseUrl,
    createUser, getAppSetting, withDatabaseTransaction, registerLimiter, verifySecondFactor, oauthAuthorizationLimiter = (_req, _res, next) => next(),
    resolveClient = createClientMetadataResolver() } = dependencies;
  const urlencoded = express.urlencoded({ extended: false, limit: '32kb' });

  app.use('/oauth/authorize', oauthAuthorizationLimiter, (_req, res, next) => {
    res.set({
      'Cache-Control': 'no-store',
      'Content-Security-Policy': "default-src 'none'; connect-src 'self'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'",
      Pragma: 'no-cache'
    });
    next();
  });

  app.get('/.well-known/oauth-protected-resource', (req, res) => {
    const issuer = baseUrlFor(req);
    res.json({ resource: `${issuer}/api`, authorization_servers: [issuer], scopes_supported: SUPPORTED_SCOPES, bearer_methods_supported: ['header'] });
  });
  app.get('/.well-known/oauth-protected-resource/api', (req, res) => {
    const issuer = baseUrlFor(req);
    res.json({ resource: `${issuer}/api`, authorization_servers: [issuer], scopes_supported: SUPPORTED_SCOPES, bearer_methods_supported: ['header'] });
  });
  app.get('/.well-known/oauth-protected-resource/mcp', (req, res) => {
    const issuer = baseUrlFor(req);
    res.json({ resource: `${issuer}/mcp`, authorization_servers: [issuer], scopes_supported: SUPPORTED_SCOPES, bearer_methods_supported: ['header'] });
  });
  app.get('/.well-known/oauth-authorization-server', (req, res) => {
    const issuer = baseUrlFor(req);
    res.json({
      issuer, authorization_endpoint: `${issuer}/oauth/authorize`, token_endpoint: `${issuer}/oauth/token`,
      registration_endpoint: `${issuer}/oauth/register`, revocation_endpoint: `${issuer}/oauth/revoke`,
      response_types_supported: ['code'], grant_types_supported: ['authorization_code', 'refresh_token'],
      token_endpoint_auth_methods_supported: ['none'], code_challenge_methods_supported: ['S256'],
      scopes_supported: SUPPORTED_SCOPES, authorization_response_iss_parameter_supported: true,
      client_id_metadata_document_supported: true
    });
  });

  app.post('/oauth/register', oauthRegistrationLimiter, asyncRoute(async (req, res) => {
    const redirectUris = Array.isArray(req.body?.redirect_uris) ? [...new Set(req.body.redirect_uris.map(String))] : [];
    if (!redirectUris.length || redirectUris.length > 10 || redirectUris.some(uri => !validRedirectUri(uri))) {
      return oauthError(res, 400, 'invalid_client_metadata', 'One or more redirect_uris are missing or invalid.');
    }
    if (req.body?.token_endpoint_auth_method && req.body.token_endpoint_auth_method !== 'none') {
      return oauthError(res, 400, 'invalid_client_metadata', 'Only public clients using token_endpoint_auth_method none are supported.');
    }
    const clientId = randomToken('kept_client_');
    const clientName = String(req.body?.client_name || 'OAuth client').trim().slice(0, 120) || 'OAuth client';
    await run('INSERT INTO oauth_clients (clientId, clientName, redirectUris, createdAt) VALUES (?, ?, ?, ?)', [clientId, clientName, JSON.stringify(redirectUris), new Date().toISOString()]);
    res.status(201).json({ client_id: clientId, client_id_issued_at: Math.floor(Date.now() / 1000), client_name: clientName, redirect_uris: redirectUris, token_endpoint_auth_method: 'none', grant_types: ['authorization_code', 'refresh_token'], response_types: ['code'] });
  }));

  async function loadPending(rawRequest) {
    return get('SELECT * FROM oauth_pending_authorizations WHERE requestHash = ? AND expiresAt > ?', [sha256(rawRequest), new Date().toISOString()]);
  }

  function consentPage(requestId, pending, client) {
    const safeRequest = JSON.stringify(requestId).replace(/</g, '\\u003c');
    const scopes = new Set(parseScopes(pending?.scope));
    const scopeItems = [
      scopes.has('kept.read') ? '<li><strong>Read</strong> your notes, labels, reminders, images, and attachments</li>' : '',
      scopes.has('kept.write') ? '<li><strong>Change</strong> notes, checklists, reminders, collaborators, and attachments</li>' : ''
    ].join('');
    const domain = client.clientDomain ? `<p>Client domain: <strong>${escapeHtml(client.clientDomain)}</strong></p>` : '';
    return htmlPage('Connect', `<h1>Connect ${escapeHtml(client.clientName)}?</h1>${domain}<p>This client is requesting access to your Kept account.</p><ul class="scopes">${scopeItems}</ul><p>Locked notes and permanent deletion still follow your External Access settings.</p><p id="message"></p><div class="actions"><button id="cancel">Cancel</button><button class="primary" id="approve">Connect</button></div>`, `
const requestId=${safeRequest};const message=document.getElementById('message');
const browserSession=fetch('/api/auth/browser/session').then(r=>r.json()).then(data=>{if(!data.authenticated)location.href='/login?oauth_request='+encodeURIComponent(requestId);return data});
document.getElementById('cancel').onclick=()=>location.href='/oauth/authorize/cancel?request='+encodeURIComponent(requestId);
document.getElementById('approve').onclick=async()=>{const button=document.getElementById('approve');button.disabled=true;message.textContent='Connecting...';try{const current=await browserSession;const response=await fetch('/oauth/authorize/approve',{method:'POST',headers:{'x-csrf-token':current.csrfToken,'content-type':'application/json'},body:JSON.stringify({request:requestId})});const data=await response.json();if(!response.ok)throw new Error(data.error||'Could not connect.');location.href=data.redirect}catch(error){message.className='error';message.textContent=error.message;button.disabled=false}};`);
  }

  app.get('/oauth/authorize', asyncRoute(async (req, res) => {
    const issuer = baseUrlFor(req);
    const clientId = String(req.query.client_id || '');
    const client = await resolveClient(clientId, { get });
    const redirectUri = String(req.query.redirect_uri || '');
    if (!client || !redirectUriMatches(redirectUri, client.redirectUris)) return res.status(400).send(htmlPage('Invalid request', '<h1>Invalid OAuth request</h1><p>The client metadata could not be verified, or its redirect address is not allowed.</p>'));
    if (req.query.response_type !== 'code') return res.redirect(appendRedirect(redirectUri, { error: 'unsupported_response_type', state: req.query.state }));
    if (req.query.code_challenge_method !== 'S256' || !/^[A-Za-z0-9_-]{43,128}$/.test(String(req.query.code_challenge || ''))) return res.redirect(appendRedirect(redirectUri, { error: 'invalid_request', error_description: 'PKCE S256 is required.', state: req.query.state }));
    const resource = stripTrailingSlashes(req.query.resource || `${issuer}/api`);
    if (![`${issuer}/api`, `${issuer}/mcp`].includes(resource)) return res.redirect(appendRedirect(redirectUri, { error: 'invalid_target', state: req.query.state }));
    const scope = parseScopes(String(req.query.scope || 'kept.read')).join(' ');
    if (!validScopes(scope)) return res.redirect(appendRedirect(redirectUri, { error: 'invalid_scope', error_description: `Supported scopes: ${SUPPORTED_SCOPES.join(' ')}`, state: req.query.state }));
    const requestId = randomToken('kept_oauth_request_');
    const pending = { scope };
    await run(`INSERT INTO oauth_pending_authorizations (requestHash, clientId, redirectUri, state, codeChallenge, resource, scope, createdAt, expiresAt) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`, [sha256(requestId), clientId, redirectUri, String(req.query.state || ''), String(req.query.code_challenge), resource, scope, new Date().toISOString(), addSeconds(PENDING_TTL_SECONDS)]);
    res.type('html').send(consentPage(requestId, pending, client));
  }));

  app.get('/oauth/authorize/resume', asyncRoute(async (req, res) => {
    const requestId = String(req.query.request || '');
    const pending = await loadPending(requestId);
    if (!pending) return res.status(400).send(htmlPage('Expired request', '<h1>This connection request expired</h1><p>Return to the client and try connecting again.</p>'));
    const client = await resolveClient(pending.clientId, { get });
    if (!client || !redirectUriMatches(pending.redirectUri, client.redirectUris)) return res.status(400).send(htmlPage('Invalid request', '<h1>This OAuth client is no longer available</h1><p>Return to the client and try connecting again.</p>'));
    res.type('html').send(consentPage(requestId, pending, client));
  }));

  app.get('/oauth/authorize/cancel', asyncRoute(async (req, res) => {
    const requestId = String(req.query.request || '');
    const pending = await loadPending(requestId);
    if (!pending) return res.status(400).send(htmlPage('Expired request', '<h1>This connection request expired</h1>'));
    await run('DELETE FROM oauth_pending_authorizations WHERE requestHash = ?', [sha256(requestId)]);
    res.redirect(appendRedirect(pending.redirectUri, { error: 'access_denied', state: pending.state }));
  }));

  app.post('/oauth/authorize/approve', requireAuth, asyncRoute(async (req, res) => {
    const user = req.mcpToken ? null : req.user;
    if (!user) return res.status(401).json({ error: 'Please sign in to Kept first.' });
    const requestId = String(req.body?.request || '');
    const pending = await loadPending(requestId);
    if (!pending) return res.status(400).json({ error: 'This connection request expired.' });
    if (!user.oauthEnabled) return res.status(403).json({ error: 'Enable OAuth app access in Kept settings before connecting this client.' });
    const client = await resolveClient(pending.clientId, { get });
    if (!client || !redirectUriMatches(pending.redirectUri, client.redirectUris)) return res.status(400).json({ error: 'This OAuth client or redirect address is no longer available.' });
    const code = randomToken('kept_code_');
    const now = new Date().toISOString();
    await withDatabaseTransaction(async () => {
      await run(
        `INSERT INTO oauth_grants (userId, clientId, clientName, resource, scope, authorizedAt)
         VALUES (?, ?, ?, ?, ?, ?)
         ON CONFLICT(userId, clientId, resource) DO UPDATE SET
           clientName = excluded.clientName, scope = excluded.scope, authorizedAt = excluded.authorizedAt`,
        [user.id, pending.clientId, client.clientName, pending.resource, pending.scope, now]
      );
      const grant = await get(
        'SELECT id FROM oauth_grants WHERE userId = ? AND clientId = ? AND resource = ?',
        [user.id, pending.clientId, pending.resource]
      );
      await run('DELETE FROM external_unlock_challenges WHERE principalType = ? AND principalId = ?', ['oauth', grant.id]);
      await run('DELETE FROM oauth_authorization_codes WHERE grantId = ?', [grant.id]);
      await run('DELETE FROM oauth_access_tokens WHERE grantId = ?', [grant.id]);
      await run('DELETE FROM oauth_refresh_tokens WHERE grantId = ?', [grant.id]);
      await run(
        `INSERT INTO oauth_authorization_codes
         (codeHash, clientId, userId, grantId, redirectUri, codeChallenge, resource, scope, createdAt, expiresAt)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
        [sha256(code), pending.clientId, user.id, grant.id, pending.redirectUri, pending.codeChallenge, pending.resource, pending.scope, now, addSeconds(AUTHORIZATION_CODE_TTL_SECONDS)]
      );
      await run('DELETE FROM oauth_pending_authorizations WHERE requestHash = ?', [sha256(requestId)]);
    });
    res.json({ redirect: appendRedirect(pending.redirectUri, { code, state: pending.state, iss: baseUrlFor(req) }) });
  }));

  function tokenPayload(accessToken, refreshToken, scope) {
    return { access_token: accessToken, token_type: 'Bearer', expires_in: ACCESS_TOKEN_TTL_SECONDS, refresh_token: refreshToken, scope };
  }

  async function issueTokens(record) {
    const accessToken = randomToken('kept_oauth_');
    const refreshToken = randomToken('kept_refresh_');
    const now = new Date().toISOString();
    await run(`INSERT INTO oauth_access_tokens (tokenHash, userId, grantId, clientId, resource, scope, createdAt, expiresAt) VALUES (?, ?, ?, ?, ?, ?, ?, ?)`, [sha256(accessToken), record.userId, record.grantId, record.clientId, record.resource, record.scope, now, addSeconds(ACCESS_TOKEN_TTL_SECONDS)]);
    await run(`INSERT INTO oauth_refresh_tokens (tokenHash, userId, grantId, clientId, resource, scope, createdAt, expiresAt) VALUES (?, ?, ?, ?, ?, ?, ?, ?)`, [sha256(refreshToken), record.userId, record.grantId, record.clientId, record.resource, record.scope, now, addSeconds(REFRESH_TOKEN_TTL_SECONDS)]);
    return tokenPayload(accessToken, refreshToken, record.scope);
  }

  app.post('/oauth/token', oauthTokenLimiter, urlencoded, asyncRoute(async (req, res) => {
    res.set('Cache-Control', 'no-store');
    const grantType = String(req.body?.grant_type || '');
    const clientId = String(req.body?.client_id || '');
    if (!clientId || !(await resolveClient(clientId, { get }))) return oauthError(res, 401, 'invalid_client', 'Unknown OAuth client.');
    if (grantType === 'authorization_code') {
      const code = await get('SELECT * FROM oauth_authorization_codes WHERE codeHash = ? AND usedAt IS NULL AND expiresAt > ?', [sha256(req.body?.code), new Date().toISOString()]);
      if (!code || code.clientId !== clientId || code.redirectUri !== String(req.body?.redirect_uri || '')) return oauthError(res, 400, 'invalid_grant', 'Authorization code is invalid or expired.');
      const verifier = String(req.body?.code_verifier || '');
      const challenge = crypto.createHash('sha256').update(verifier).digest('base64url');
      if (!verifier || challenge !== code.codeChallenge) return oauthError(res, 400, 'invalid_grant', 'PKCE verification failed.');
      if (req.body?.resource && stripTrailingSlashes(req.body.resource) !== code.resource) return oauthError(res, 400, 'invalid_target', 'The requested resource does not match the authorization grant.');
      try {
        const result = await withDatabaseTransaction(async () => {
          const used = await run('UPDATE oauth_authorization_codes SET usedAt = ? WHERE codeHash = ? AND usedAt IS NULL', [new Date().toISOString(), code.codeHash]);
          if (!used.changes) throw Object.assign(new Error('Authorization code was already used.'), { status: 400 });
          return issueTokens(code);
        });
        return res.json(result);
      } catch (error) { if (error.status === 400) return oauthError(res, 400, 'invalid_grant', error.message); throw error; }
    }
    if (grantType === 'refresh_token') {
      const refresh = await get('SELECT * FROM oauth_refresh_tokens WHERE tokenHash = ? AND revokedAt IS NULL AND expiresAt > ?', [sha256(req.body?.refresh_token), new Date().toISOString()]);
      if (!refresh || refresh.clientId !== clientId) return oauthError(res, 400, 'invalid_grant', 'Refresh token is invalid or expired.');
      try {
        const result = await withDatabaseTransaction(async () => {
          const revoked = await run('UPDATE oauth_refresh_tokens SET revokedAt = ? WHERE tokenHash = ? AND revokedAt IS NULL', [new Date().toISOString(), refresh.tokenHash]);
          if (!revoked.changes) throw Object.assign(new Error('Refresh token was already used.'), { status: 400 });
          return issueTokens(refresh);
        });
        return res.json(result);
      } catch (error) { if (error.status === 400) return oauthError(res, 400, 'invalid_grant', error.message); throw error; }
    }
    return oauthError(res, 400, 'unsupported_grant_type', 'Supported grants are authorization_code and refresh_token.');
  }));

  app.post('/oauth/revoke', urlencoded, asyncRoute(async (req, res) => {
    const hash = sha256(req.body?.token);
    const now = new Date().toISOString();
    await Promise.all([
      run('UPDATE oauth_access_tokens SET revokedAt = ? WHERE tokenHash = ?', [now, hash]),
      run('UPDATE oauth_refresh_tokens SET revokedAt = ? WHERE tokenHash = ?', [now, hash])
    ]);
    res.status(200).end();
  }));

  app.get('/api/auth/oidc/config', (_req, res) => {
    const settings = oidcSettings();
    res.set('Cache-Control', 'no-store');
    res.json({ enabled: settings.enabled, name: settings.name, passwordLoginEnabled: !passwordLoginDisabled(),
      buttonLabel: settings.enabled ? settings.buttonLabel : '', registrationEnabled: settings.enabled && settings.autoCreate });
  });

  function oidcErrorTarget(flow, error) {
    const params = { oidc_error: error, oauth_request: flow.oauthRequest || '' };
    return oidcReturnTarget(flow, params) || `/login?${new URLSearchParams(params)}`;
  }

  function redirectOidcError(res, flow, error) {
    return res.redirect(oidcErrorTarget(flow, error));
  }

  async function oidcLoginTarget(user, flow, { mfa = false } = {}) {
    const loginCode = randomToken('kept_login_');
    await run('INSERT INTO oidc_login_codes (codeHash, userId, createdAt, expiresAt, mfa) VALUES (?, ?, ?, ?, ?)', [sha256(loginCode), user.id, new Date().toISOString(), addSeconds(60), mfa ? 1 : 0]);
    const params = { oidc_code: loginCode };
    if (flow.oauthRequest) params.oauth_request = flow.oauthRequest;
    return oidcReturnTarget(flow, params) || `/login?${new URLSearchParams(params)}`;
  }

  async function finishOidcLogin(res, user, flow) {
    res.redirect(await oidcLoginTarget(user, flow));
  }

  async function pendingRegistration(token) {
    const settings = oidcSettings();
    // Fork tech-kev (SOF-29): KEPT_OIDC_AUTO_CREATE (with a group check) replaces the
    // self-registration setting for OIDC; password self-registration is unaffected.
    if (!settings.enabled || !settings.autoCreate) return null;
    return get(`SELECT * FROM oidc_registrations WHERE tokenHash = ? AND issuer = ? AND clientId = ? AND usedAt IS NULL AND expiresAt > ?`,
      [sha256(token), settings.issuer, settings.clientId, new Date().toISOString()]);
  }

  function renderOidcRegistration(res, token, registration, values = registration, error = '', status = 200) {
    const field = (name, label, type, value = '', autocomplete = '') => `<label>${label}<input name="${name}" type="${type}" value="${escapeHtml(value)}" autocomplete="${autocomplete}" required ${type === 'password' ? 'minlength="8"' : `maxlength="${name === 'username' ? 80 : 160}"`}></label>`;
    return res.status(status).type('html').send(htmlPage('Create your account', `<h1>Create your Kept account</h1>
      <p>You verified your identity with ${escapeHtml(oidcSettings().name)}. Choose your Kept account details to finish.</p>
      <p>Your Kept password is used to confirm sensitive account actions.${passwordLoginDisabled() ? ' This server requires single sign-on for signing in.' : ''}</p>
      ${error ? `<p class="error" role="alert">${escapeHtml(error)}</p>` : ''}
      <form class="registration-form" method="post" action="/api/auth/oidc/register/${encodeURIComponent(token)}">
      ${field('username', 'Username', 'text', values.username || '', 'username')}
      ${field('displayName', 'Display name', 'text', values.displayName || '', 'name')}
      ${field('email', 'Email', 'email', values.email || '', 'email')}
      ${field('password', 'Kept password', 'password', '', 'new-password')}
      ${field('confirmPassword', 'Confirm Kept password', 'password', '', 'new-password')}
      <div class="actions"><button class="primary" type="submit">Create account</button></div></form>
      <p>Already have a Kept account? Connect this provider from that account’s Settings instead. Existing accounts are not matched by email.</p>`));
  }

  app.use('/api/auth/oidc/register', (_req, res, next) => {
    // Keep the same-origin form's Origin header while withholding the proof
    // URL from cross-origin destinations.
    res.set({ 'Cache-Control': 'no-store', 'Referrer-Policy': 'same-origin',
      'Content-Security-Policy': "default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; frame-ancestors 'none'; form-action 'self' kept:" });
    next();
  });
  app.get('/api/auth/oidc/register/:token', asyncRoute(async (req, res) => {
    const registration = await pendingRegistration(req.params.token);
    if (!registration) return res.status(410).type('html').send(htmlPage('Registration unavailable', '<h1>Registration unavailable</h1><p>This setup link expired, was already used, or registration is disabled. Return to Kept and try single sign-on again.</p>'));
    renderOidcRegistration(res, req.params.token, registration);
  }));
  app.post('/api/auth/oidc/register/:token', registerLimiter, urlencoded, asyncRoute(async (req, res) => {
    if (req.get('origin') && req.get('origin') !== new URL(baseUrlFor(req)).origin) return res.status(403).end();
    const body = req.body || {};
    let registration;
    let user;
    const values = { username: String(body.username || '').trim().slice(0, 80), displayName: String(body.displayName || '').trim().slice(0, 160), email: String(body.email || '').trim().slice(0, 160) };
    try {
      await withDatabaseTransaction(async () => {
        registration = await pendingRegistration(req.params.token);
        if (!registration) throw Object.assign(new Error('This setup link is no longer available. Return to Kept and try single sign-on again.'), { status: 410 });
        if (await get('SELECT userId FROM oidc_identities WHERE issuer = ? AND subject = ?', [registration.issuer, registration.subject])) {
          throw Object.assign(new Error('This provider identity already has a Kept account. Return to single sign-on to sign in.'), { status: 409 });
        }
        if (!values.email) throw Object.assign(new Error('Please enter a valid email address.'), { status: 400 });
        if (String(body.password || '') !== String(body.confirmPassword || '')) throw Object.assign(new Error('Passwords do not match.'), { status: 400 });
        const needsApproval = await getAppSetting('requireApproval', 'true') === 'true';
        user = await createUser({ ...values, password: String(body.password || ''), role: 'user', enabled: !needsApproval });
        const now = new Date().toISOString();
        await run('INSERT INTO oidc_identities(issuer,subject,userId,email,createdAt,updatedAt) VALUES(?,?,?,?,?,?)',
          [registration.issuer, registration.subject, user.id, registration.email || null, now, now]);
        await run('UPDATE oidc_registrations SET usedAt = ? WHERE tokenHash = ?', [now, sha256(req.params.token)]);
      });
    } catch (error) {
      if (error.code === 'SQLITE_CONSTRAINT') return renderOidcRegistration(res, req.params.token, registration, values, 'That username is already in use. Choose another, or connect SSO from your existing account’s Settings.', 409);
      if (error.status === 400 || error.status === 409) return renderOidcRegistration(res, req.params.token, registration, values, error.message, error.status);
      if (error.status === 410) return res.status(410).type('html').send(htmlPage('Registration unavailable', `<h1>Registration unavailable</h1><p>${escapeHtml(error.message)}</p>`));
      throw error;
    }
    if (!user.enabled) return redirectOidcError(res, registration, 'pending_approval');
    await finishOidcLogin(res, user, registration);
  }));

  async function createOidcAuthorizationUrl(req, { oauthRequest = '', linkUserId = null, returnUrl = '' } = {}) {
    const settings = oidcSettings();
    if (!settings.enabled) return null;
    const nativeReturnUrl = validOidcReturnUrl(returnUrl);
    const { client, config } = await oidcClient(settings);
    // Fork tech-kev (SOF-139): the prefix lets the callback send even an unknown
    // or expired sign-in back to the app instead of the server's web login page.
    const state = (nativeReturnUrl ? NATIVE_OIDC_STATE_PREFIX : '') + client.randomState();
    const nonce = client.randomNonce();
    const verifier = client.randomPKCECodeVerifier();
    const challenge = await client.calculatePKCECodeChallenge(verifier);
    await run(
      `INSERT INTO oidc_flows
       (stateHash, codeVerifier, nonce, oauthRequest, linkUserId, returnUrl, createdAt, expiresAt)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
      [sha256(state), verifier, nonce, oauthRequest, linkUserId, nativeReturnUrl || null, new Date().toISOString(), addSeconds(PENDING_TTL_SECONDS)]
    );
    const redirectUri = `${baseUrlFor(req)}/api/auth/oidc/callback`;
    return client.buildAuthorizationUrl(config, {
      redirect_uri: redirectUri,
      scope: settings.scopes,
      code_challenge: challenge,
      code_challenge_method: 'S256',
      state,
      nonce
    }).toString();
  }

  // Fork tech-kev (SOF-29): an unreachable provider ends on the login page (or in the
  // app) with a readable error instead of a JSON 500; password sign-in keeps working.
  async function authorizationUrlOrUnavailable(req, options) {
    try {
      return { url: await createOidcAuthorizationUrl(req, options) };
    } catch (error) {
      console.warn(`[oidc] Provider unavailable: ${describeOidcError(error)}`);
      return { unavailable: true };
    }
  }

  app.get('/api/auth/oidc/start', asyncRoute(async (req, res) => {
    const options = { oauthRequest: String(req.query.oauth_request || ''), returnUrl: String(req.query.return_url || '') };
    const target = await authorizationUrlOrUnavailable(req, options);
    if (target.unavailable) return res.redirect(oidcErrorTarget({ ...options, returnUrl: validOidcReturnUrl(options.returnUrl) }, 'provider_unavailable'));
    if (!target.url) return res.status(404).json({ error: 'OIDC sign-in is not configured.' });
    res.redirect(target.url);
  }));

  app.get('/api/auth/oidc/link/status', requireAuth, asyncRoute(async (req, res) => {
    const settings = oidcSettings();
    if (!settings.enabled) {
      return res.json({ enabled: false, providerName: settings.name, connected: false, identityEmail: '', connectedAt: null });
    }
    const identity = await get(
      'SELECT email, createdAt, updatedAt FROM oidc_identities WHERE issuer = ? AND userId = ?',
      [settings.issuer, req.user.id]
    );
    res.json({
      enabled: true,
      passwordLoginEnabled: !passwordLoginDisabled(),
      providerName: settings.name,
      connected: !!identity,
      identityEmail: identity?.email || '',
      connectedAt: identity?.createdAt || null
    });
  }));

  app.post('/api/auth/oidc/link/start', requireAuth, asyncRoute(async (req, res) => {
    const settings = oidcSettings();
    if (!settings.enabled) return res.status(404).json({ error: 'OIDC sign-in is not configured.' });
    const existing = await get('SELECT subject FROM oidc_identities WHERE issuer = ? AND userId = ?', [settings.issuer, req.user.id]);
    if (existing) return res.status(409).json({ error: `${settings.name} is already connected to this account.` });
    const target = await authorizationUrlOrUnavailable(req, { linkUserId: req.user.id, returnUrl: String(req.body?.return_url || '') });
    if (target.unavailable) return res.status(503).json({ code: 'OIDC_PROVIDER_UNAVAILABLE', error: `${settings.name} is not reachable right now. Please try again later.` });
    res.json({ url: target.url });
  }));

  app.delete('/api/auth/oidc/link', requireAuth, asyncRoute(async (req, res) => {
    if (passwordLoginDisabled()) {
      return res.status(409).json({ code: 'OIDC_REQUIRED', error: 'Single sign-on is required on this server. Your account cannot be disconnected.' });
    }
    const settings = oidcSettings();
    if (!settings.enabled) return res.status(404).json({ error: 'OIDC sign-in is not configured.' });
    await run('DELETE FROM oidc_identities WHERE issuer = ? AND userId = ?', [settings.issuer, req.user.id]);
    res.status(204).end();
  }));

  // Fork tech-kev (SOF-139): results of recent callbacks, see the callback route.
  // A repeat needs the exact callback URL (state and the provider's code), and
  // the login code inside the result stays single-use and expires after 60 s.
  const OIDC_CALLBACK_REPLAY_MS = 60 * 1000;
  const recentOidcCallbacks = new Map();

  app.get('/api/auth/oidc/callback', asyncRoute(async (req, res) => {
    // Fork tech-kev (SOF-139): every outcome is a redirect. Failures used to end
    // in a bare JSON 500, or on the server's web login page even when the app
    // started the sign-in, without saying why. Now the reason is logged and
    // passed on as oidc_error/oidc_link, back to the app for app sign-ins.
    const settings = oidcSettings();
    const state = String(req.query.state || '');
    const stateHash = sha256(state);
    const stateFlow = state.startsWith(NATIVE_OIDC_STATE_PREFIX) ? { returnUrl: 'kept://auth/oidc' } : {};
    if (!settings.enabled) return res.redirect(oidcFailureTarget(req, stateFlow, 'not_configured'));
    // The same callback URL can arrive twice (browser retry, the browser handing
    // the page to an installed app or PWA, a second tap). The flow is single-use,
    // so answer a repeat with the first result instead of "expired".
    const replay = () => {
      const previous = recentOidcCallbacks.get(stateHash);
      if (!previous) return null;
      if (previous.codeHash !== sha256(req.query.code)) {
        return Promise.resolve(oidcFailureTarget(req, previous.flow, 'already_used', 'state was reused with a different authorization code'));
      }
      console.warn('[oidc] Callback opened again for the same sign-in; repeating the first result.');
      return previous.target;
    };
    const repeated = replay();
    if (repeated) return res.redirect(await repeated);
    const flow = await get('SELECT * FROM oidc_flows WHERE stateHash = ? AND expiresAt > ?', [stateHash, new Date().toISOString()]);
    const claimed = flow && (await run('DELETE FROM oidc_flows WHERE stateHash = ?', [stateHash])).changes;
    if (!claimed) {
      const concurrent = replay();
      if (concurrent) return res.redirect(await concurrent);
      return res.redirect(oidcFailureTarget(req, stateFlow, 'expired', state
        ? 'unknown or expired state (sign-in took longer than 10 minutes, or the database changed since it started)'
        : 'the provider sent no state parameter'));
    }
    // A database error must not leave a rejected promise in the replay cache (JSON 500 for 60 s).
    const target = completeOidcCallback(req, flow, settings, state)
      .catch(error => oidcFailureTarget(req, flow, 'server_error', error?.message || String(error)));
    const entry = { codeHash: sha256(req.query.code), flow, target };
    recentOidcCallbacks.set(stateHash, entry);
    setTimeout(() => recentOidcCallbacks.delete(stateHash), OIDC_CALLBACK_REPLAY_MS).unref?.();
    res.redirect(await entry.target);
  }));

  function oidcFailureTarget(req, flow, reason, detail = '') {
    const fromApp = !!validOidcReturnUrl(flow?.returnUrl);
    console.warn(`[oidc] ${flow?.linkUserId ? 'Account linking' : 'Sign-in'} failed: ${reason}${detail ? ` (${detail})` : ''}`
      + ` [${fromApp ? 'app' : 'browser'}, redirect_uri ${baseUrlFor(req)}/api/auth/oidc/callback]`);
    if (flow?.linkUserId) return oidcReturnTarget(flow, { oidc_link: reason }) || `/settings?oidc_link=${encodeURIComponent(reason)}`;
    return oidcErrorTarget(flow || {}, reason);
  }

  async function completeOidcCallback(req, flow, settings, state) {
    if (req.query.error) {
      const description = req.query.error_description ? `: ${String(req.query.error_description).slice(0, 300)}` : '';
      return oidcFailureTarget(req, flow, 'provider_error', `provider answered ${String(req.query.error).slice(0, 100)}${description}`);
    }
    let claims;
    try {
      const { client, config } = await oidcClient(settings);
      const currentUrl = new URL(`${baseUrlFor(req)}${req.originalUrl}`);
      const tokens = await client.authorizationCodeGrant(config, currentUrl, { pkceCodeVerifier: flow.codeVerifier, expectedState: state, expectedNonce: flow.nonce });
      claims = tokens.claims();
    } catch (error) {
      return oidcFailureTarget(req, flow, 'token_exchange_failed', describeOidcError(error));
    }
    if (!claims?.sub) return oidcFailureTarget(req, flow, 'missing_identity', 'the ID token has no sub claim');
    if (!oidcGroupAllowed(settings, claims)) {
      return oidcFailureTarget(req, flow, 'group_denied', `none of KEPT_OIDC_ALLOWED_GROUPS is in the groups claim (${Array.isArray(claims.groups) ? claims.groups.length : 'no'} groups)`);
    }
    const mfa = Array.isArray(claims.amr) && claims.amr.includes('mfa');
    const email = String(claims.email || '').trim().toLowerCase();
    if (flow.linkUserId) {
      const targetUser = await get('SELECT * FROM users WHERE id = ? AND enabled = 1', [flow.linkUserId]);
      if (!targetUser) return oidcFailureTarget(req, flow, 'account_unavailable');
      const linkedIdentity = await get('SELECT userId FROM oidc_identities WHERE issuer = ? AND subject = ?', [settings.issuer, claims.sub]);
      if (linkedIdentity && linkedIdentity.userId !== targetUser.id) return oidcFailureTarget(req, flow, 'already_connected');
      const now = new Date().toISOString();
      if (linkedIdentity) {
        await run('UPDATE oidc_identities SET email = ?, updatedAt = ? WHERE issuer = ? AND subject = ?', [email || null, now, settings.issuer, claims.sub]);
      } else {
        await run(
          'INSERT INTO oidc_identities (issuer, subject, userId, email, createdAt, updatedAt) VALUES (?, ?, ?, ?, ?, ?)',
          [settings.issuer, claims.sub, targetUser.id, email || null, now, now]
        );
      }
      return oidcReturnTarget(flow, { oidc_link: 'connected' }) || '/settings?oidc_link=connected';
    }
    const identity = await get('SELECT users.* FROM oidc_identities JOIN users ON users.id = oidc_identities.userId WHERE issuer = ? AND subject = ?', [settings.issuer, claims.sub]);
    if (!identity) {
      if (!settings.autoCreate) return oidcFailureTarget(req, flow, 'no_account', 'no Kept account is linked to this provider identity');
      const token = randomToken('kept_signup_'), now = new Date().toISOString();
      await run('DELETE FROM oidc_registrations WHERE expiresAt <= ? OR usedAt IS NOT NULL', [now]);
      await run(`INSERT INTO oidc_registrations(tokenHash,issuer,clientId,subject,email,displayName,username,returnUrl,oauthRequest,createdAt,expiresAt)
        VALUES(?,?,?,?,?,?,?,?,?,?,?)`, [sha256(token), settings.issuer, settings.clientId, claims.sub, email, String(claims.name || ''),
        String(claims.preferred_username || email.split('@')[0] || '').slice(0, 80), flow.returnUrl || null, flow.oauthRequest || '', now, addSeconds(PENDING_TTL_SECONDS)]);
      return `/api/auth/oidc/register/${token}`;
    }
    if (!identity.enabled) return oidcFailureTarget(req, flow, 'account_unavailable');
    return oidcLoginTarget(identity, flow, { mfa });
  }

  const exchangeOidc = asyncRoute(async (req, res) => {
    const codeHash = sha256(req.body?.code);
    const record = await get('SELECT * FROM oidc_login_codes WHERE codeHash = ? AND usedAt IS NULL AND expiresAt > ?', [codeHash, new Date().toISOString()]);
    // Fork tech-kev (SOF-139): log why the last step of a sign-in failed.
    const client = req.path.includes('/browser/') ? 'browser' : 'app';
    if (!record) {
      const known = await get('SELECT usedAt FROM oidc_login_codes WHERE codeHash = ?', [codeHash]);
      console.warn(`[oidc] Code exchange failed: ${!req.body?.code ? 'no code sent' : known?.usedAt ? 'code already used' : known ? 'code expired (older than 60 s)' : 'unknown code'} [${client}]`);
      return res.status(400).json({ error: 'This SSO sign-in expired. Please try again.' });
    }
    const user = await get('SELECT * FROM users WHERE id = ? AND enabled = 1', [record.userId]);
    if (!user) {
      console.warn(`[oidc] Code exchange failed: account ${record.userId} is disabled [${client}]`);
      return res.status(403).json({ error: 'This Kept account is not enabled.' });
    }
    // Fork tech-kev (SOF-29): Kept's own 2FA still applies unless the provider reported
    // MFA (amr contains "mfa") and KEPT_OIDC_TRUST_MFA is on. The code stays valid
    // until it expires, so the client can repeat the exchange with totpToken.
    if (user.totpEnabled && !(record.mfa && oidcSettings().trustMfa)) {
      const failure = await verifySecondFactor(user, req.body?.totpToken);
      if (failure) return res.status(failure.status).json(failure.body);
    }
    const result = await run('UPDATE oidc_login_codes SET usedAt = ? WHERE codeHash = ? AND usedAt IS NULL', [new Date().toISOString(), codeHash]);
    if (!result.changes) {
      console.warn(`[oidc] Code exchange failed: code already used [${client}]`);
      return res.status(400).json({ error: 'This SSO sign-in was already used.' });
    }
    if (req.path === '/api/auth/browser/oidc/exchange') return browserSessions.finishLogin(req, res, user);
    res.json(await createSession(user));
  });
  app.post('/api/auth/oidc/exchange', exchangeOidc);
  app.post('/api/auth/browser/oidc/exchange', browserSessions.protect, exchangeOidc);

  // Preserve the existing 25 MiB allowance for inline images and attachments.
  // The SDK's default 4 MiB limit would break those existing tools. Tool
  // collection sizes are bounded separately before schema validation.
  const mcpRequestLimit = 25 * 1024 * 1024;
  app.all('/mcp', asyncRoute(async (req, res, next) => {
    // Remote MCP reaches Kept's API over a local port, which a server
    // listening on a named pipe or Unix socket doesn't have (#199).
    if (!internalBaseUrl) {
      return res.status(503).json({ error: 'mcp_unavailable',
        error_description: "Remote MCP isn't available while Kept listens on a named pipe or socket. Set PORT to a port number to use it." });
    }
    const issuer = baseUrlFor(req);
    const header = req.header('authorization') || '';
    const token = header.startsWith('Bearer ') ? header.slice(7) : '';
    const access = await resolveOAuthAccessToken(token, { get });
    if (!access || access.oauthResource !== `${issuer}/mcp`) {
      res.set('WWW-Authenticate', `Bearer resource_metadata="${issuer}/.well-known/oauth-protected-resource/mcp"`);
      return res.status(401).json({ error: 'invalid_token', error_description: 'A valid Kept OAuth access token is required.' });
    }
    if (req.method !== 'POST') return res.status(405).set('Allow', 'POST').end();
    req.keptMcpToken = token;
    req.keptMcpScopes = parseScopes(access.oauthScope);
    next();
  }), express.json({ limit: mcpRequestLimit }), asyncRoute(async (req, res) => {
    const [{ StreamableHTTPServerTransport }, { KeptClient }, { createKeptMcpServer }] = await Promise.all([
      import('@modelcontextprotocol/sdk/server/streamableHttp.js'), import('../mcp/kept-client.mjs'), import('../mcp/server.mjs')
    ]);
    const client = new KeptClient({
      baseUrl: internalBaseUrl,
      token: req.keptMcpToken,
      timeoutMs: 120000,
      customHeaders: { [MCP_INTERNAL_HEADER]: MCP_INTERNAL_SECRET }
    });
    const mcpServer = createKeptMcpServer(client, { oauth: true, scopes: req.keptMcpScopes });
    const transport = new StreamableHTTPServerTransport({ sessionIdGenerator: undefined, enableJsonResponse: true,
      maxRequestBodySize: mcpRequestLimit });
    res.on('close', () => { transport.close().catch(() => undefined); mcpServer.close().catch(() => undefined); });
    await mcpServer.connect(transport);
    await transport.handleRequest(req, res, req.body);
  }));
}

module.exports = { initOAuthTables, mountOAuthAndMcpRoutes, oauthTokenCanCallApi, resolveOAuthAccessToken, SUPPORTED_SCOPES,
  oidcSettings, passwordLoginDisabled, requirePasswordLoginEnabled, validateOidcOnlyConfiguration };
