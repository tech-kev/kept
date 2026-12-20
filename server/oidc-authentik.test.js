// Fork tech-kev (SOF-29): OIDC hardening for Authentik (see README "Sign in with Authentik").
// Covers the checks required by Kevin's OIDC baseline: linking by (issuer, sub) only,
// no account creation by default, password sign-in, provider outages, CLI linking,
// group checks and Kept's own 2FA after SSO.
const { test } = require('node:test');
const assert = require('node:assert/strict');
const { execFile } = require('node:child_process');
const path = require('node:path');
const { startFixture } = require('../test-support/session-fixture.cjs');

const credentials = { username: 'owner', displayName: 'Owner', password: 'isolated-oidc-password', email: 'owner@example.test' };

async function setup(extraEnv = {}) {
  const { startProvider, completeProviderRedirect } = await import('../test-support/oidc-provider.mjs');
  const provider = await startProvider({ clientSecret: 'test-secret' });
  const env = { KEPT_OIDC_ISSUER: provider.issuer, KEPT_OIDC_CLIENT_ID: 'kept-test', KEPT_OIDC_CLIENT_SECRET: 'test-secret', KEPT_OIDC_NAME: 'Authentik', ...extraEnv };
  let fixture;
  try {
    fixture = await startFixture({ env });
    async function api(route, { body, method = body ? 'POST' : 'GET', token, status = 200 } = {}) {
      const response = await fetch(fixture.origin + '/api' + route, { method, redirect: 'manual',
        headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}) }, body: body ? JSON.stringify(body) : undefined });
      assert.equal(response.status, status, `${route}: ${await response.clone().text()}`);
      return status === 204 ? null : response.json();
    }
    const { user } = await api('/setup/admin', { body: credentials, status: 201 });
    const passwordLogin = () => api('/auth/login', { body: credentials });
    // Runs the provider round trip and returns where Kept's callback sends the browser.
    async function signIn(identity, { native = false } = {}) {
      provider.setIdentity(identity);
      const query = native ? '?return_url=' + encodeURIComponent('kept://auth/oidc') : '';
      const start = await fetch(`${fixture.origin}/api/auth/oidc/start${query}`, { redirect: 'manual' });
      assert.equal(start.status, 302);
      const location = new URL(start.headers.get('location'), fixture.origin);
      if (!location.href.startsWith(provider.issuer)) return location;
      const callback = await fetch(await completeProviderRedirect(location.href), { redirect: 'manual' });
      assert.equal(callback.status, 302);
      return new URL(callback.headers.get('location'), fixture.origin);
    }
    async function link(sub) {
      const now = new Date().toISOString();
      await fixture.sql('INSERT INTO oidc_identities(issuer,subject,userId,createdAt,updatedAt) VALUES(?,?,?,?,?)', [provider.issuer, sub, user.id, now, now]);
    }
    function cli(...args) {
      return new Promise(resolve => execFile(process.execPath, [path.join(__dirname, 'cli.js'), ...args],
        { env: { ...process.env, SQLITE_PATH: path.join(fixture.directory, 'test.sqlite'), KEPT_OIDC_ISSUER: provider.issuer } },
        (error, stdout, stderr) => resolve({ code: error ? error.code : 0, output: stdout + stderr })));
    }
    return { fixture, provider, env, api, user, passwordLogin, signIn, link, cli,
      close: async () => { await fixture.close(); await provider.close(); } };
  } catch (error) { await fixture?.close(); await provider.close(); throw error; }
}

const subject = 'a'.repeat(64);

test('a linked sub signs in; unknown subs, emails and self-registration never create or match accounts', async () => {
  const h = await setup();
  try {
    await h.link(subject);
    const signedIn = await h.signIn({ sub: subject, email: 'keep@kevin-theil.de', name: 'Somebody Else' });
    assert.equal(signedIn.pathname, '/login');
    const login = await h.api('/auth/oidc/exchange', { body: { code: signedIn.searchParams.get('oidc_code') } });
    assert.equal(login.user.username, 'owner');
    // Local profile data is not taken from the token.
    assert.equal(login.user.displayName, 'Owner');
    const [row] = await h.fixture.sql('SELECT email FROM users WHERE id = ?', [h.user.id]);
    assert.equal(row.email, credentials.email);

    // Same email as the local account, different sub: no match by email.
    const sameEmail = await h.signIn({ sub: 'b'.repeat(64), email: credentials.email, name: 'Owner' });
    assert.equal(sameEmail.searchParams.get('oidc_error'), 'no_account');
    // The app setting for password self-registration does not open OIDC account creation.
    const { token } = await h.passwordLogin();
    await h.api('/settings/registration', { body: { selfRegistrationEnabled: true, requireApproval: false }, method: 'PATCH', token });
    const stillUnknown = await h.signIn({ sub: 'c'.repeat(64), email: 'new@example.test', name: 'New' });
    assert.equal(stillUnknown.searchParams.get('oidc_error'), 'no_account');
    assert.equal((await h.api('/auth/oidc/config')).registrationEnabled, false);
    assert.equal((await h.fixture.sql('SELECT COUNT(*) AS count FROM users'))[0].count, 1);
  } finally { await h.close(); }
});

test('wrong state, nonce, audience and expired tokens are rejected; password sign-in keeps working', async () => {
  const h = await setup();
  try {
    await h.link(subject);
    const identity = { sub: subject, email: 'keep@kevin-theil.de', name: 'Owner' };
    const wrongState = await fetch(`${h.fixture.origin}/api/auth/oidc/callback?state=forged&code=x`, { redirect: 'manual' });
    assert.equal(new URL(wrongState.headers.get('location'), h.fixture.origin).searchParams.get('oidc_error'), 'expired');

    const now = Math.floor(Date.now() / 1000);
    for (const [label, overrides] of [
      ['nonce', { nonce: 'forged-nonce' }],
      ['audience', { aud: 'another-client' }],
      ['expired', { iat: now - 600, exp: now - 120 }],
      ['issuer', { iss: 'https://evil.example/' }]
    ]) {
      h.provider.setTokenOverrides(overrides);
      const result = await h.signIn(identity);
      assert.equal(result.searchParams.get('oidc_error'), 'token_exchange_failed', label);
      assert.equal(result.searchParams.get('oidc_code'), null, label);
    }
    // 60 s clock tolerance: a token that expired 30 s ago is still accepted.
    h.provider.setTokenOverrides({ iat: now - 300, exp: now - 30 });
    assert.ok((await h.signIn(identity)).searchParams.get('oidc_code'));
    h.provider.setTokenOverrides({});

    assert.ok((await h.passwordLogin()).token);
    assert.equal((await h.api('/auth/oidc/config')).passwordLoginEnabled, true);
  } finally { await h.close(); }
});

test('without OIDC configuration, or with KEPT_OIDC_ENABLED=false, there is no button and no route', async () => {
  const fixture = await startFixture({ env: { KEPT_OIDC_ISSUER: '', KEPT_OIDC_CLIENT_ID: '' } });
  try {
    const config = await (await fetch(fixture.origin + '/api/auth/oidc/config')).json();
    assert.equal(config.enabled, false);
    assert.equal((await fetch(fixture.origin + '/api/auth/oidc/start', { redirect: 'manual' })).status, 404);
    const callback = await fetch(fixture.origin + '/api/auth/oidc/callback?state=x&code=y', { redirect: 'manual' });
    assert.equal(new URL(callback.headers.get('location'), fixture.origin).searchParams.get('oidc_error'), 'not_configured');
    await fixture.restart({ KEPT_OIDC_ISSUER: 'https://auth.example/application/o/keep/', KEPT_OIDC_CLIENT_ID: 'kept', KEPT_OIDC_ENABLED: 'false' });
    assert.equal((await (await fetch(fixture.origin + '/api/auth/oidc/config')).json()).enabled, false);
    assert.equal((await fetch(fixture.origin + '/api/auth/oidc/start', { redirect: 'manual' })).status, 404);
  } finally { await fixture.close(); }
});

test('an unreachable provider: Kept starts, password sign-in works, SSO shows an error and recovers', async () => {
  const h = await setup();
  try {
    await h.link(subject);
    h.provider.setDown(true);
    await h.fixture.restart(); // Startup does not contact the provider.
    assert.ok((await h.passwordLogin()).token);
    assert.equal((await h.api('/auth/oidc/config')).enabled, true);

    const browser = await h.signIn({ sub: subject, email: 'x@example.test', name: 'X' });
    assert.equal(browser.pathname, '/login');
    assert.equal(browser.searchParams.get('oidc_error'), 'provider_unavailable');
    const native = await h.signIn({ sub: subject, email: 'x@example.test', name: 'X' }, { native: true });
    assert.equal(`${native.protocol}//${native.host}${native.pathname}`, 'kept://auth/oidc');
    assert.equal(native.searchParams.get('oidc_error'), 'provider_unavailable');
    const { token } = await h.passwordLogin();
    await h.fixture.sql('DELETE FROM oidc_identities');
    const linkStart = await h.api('/auth/oidc/link/start', { body: {}, token, status: 503 });
    assert.equal(linkStart.code, 'OIDC_PROVIDER_UNAVAILABLE');
    assert.match(h.fixture.output, /\[oidc\] Provider unavailable/);

    // A failed discovery is not cached: SSO works as soon as the provider is back.
    h.provider.setDown(false);
    await h.link(subject);
    assert.ok((await h.signIn({ sub: subject, email: 'x@example.test', name: 'X' })).searchParams.get('oidc_code'));
  } finally { await h.close(); }
});

test('link-oidc and unlink-oidc link existing accounts by sub without a sign-in', async () => {
  const h = await setup();
  try {
    const identity = { sub: subject, email: 'amelie@example.test', name: 'Amelie' };
    assert.equal((await h.signIn(identity)).searchParams.get('oidc_error'), 'no_account');

    let result = await h.cli('link-oidc', 'Owner', subject);
    assert.equal(result.code, 0, result.output);
    assert.match(result.output, /Verknüpft: "owner"/);
    const signedIn = await h.signIn(identity);
    assert.equal((await h.api('/auth/oidc/exchange', { body: { code: signedIn.searchParams.get('oidc_code') } })).user.username, 'owner');

    assert.match((await h.cli('list-oidc')).output, new RegExp(`owner \\(admin\\)  sub ${subject}`));
    result = await h.cli('link-oidc', 'owner', 'd'.repeat(64));
    assert.equal(result.code, 1);
    assert.match(result.output, /bereits mit einem anderen sub/);
    result = await h.cli('link-oidc', 'nobody', subject);
    assert.equal(result.code, 1);
    assert.match(result.output, /Kein Kept-Konto/);

    result = await h.cli('unlink-oidc', 'owner');
    assert.equal(result.code, 0, result.output);
    assert.equal((await h.signIn(identity)).searchParams.get('oidc_error'), 'no_account');
    assert.match((await h.cli('unlink-oidc', 'owner')).output, /war nicht verknüpft/);
    assert.equal((await h.cli()).code, 1);
  } finally { await h.close(); }
});

test('KEPT_OIDC_ALLOWED_GROUPS checks the groups claim for sign-in and linking', async () => {
  const h = await setup({ KEPT_OIDC_ALLOWED_GROUPS: 'Familie, Admins' });
  try {
    await h.link(subject);
    const outsider = await h.signIn({ sub: subject, email: 'x@example.test', name: 'X', groups: ['Gäste'] });
    assert.equal(outsider.searchParams.get('oidc_error'), 'group_denied');
    assert.equal((await h.signIn({ sub: subject, email: 'x@example.test', name: 'X' })).searchParams.get('oidc_error'), 'group_denied');
    assert.ok((await h.signIn({ sub: subject, email: 'x@example.test', name: 'X', groups: ['Familie'] })).searchParams.get('oidc_code'));

    // Linking from Settings is checked as well.
    await h.fixture.sql('DELETE FROM oidc_identities');
    const { token } = await h.passwordLogin();
    h.provider.setIdentity({ sub: subject, email: 'x@example.test', name: 'X', groups: [] });
    const { completeProviderRedirect } = await import('../test-support/oidc-provider.mjs');
    const { url } = await h.api('/auth/oidc/link/start', { body: {}, token });
    const callback = await fetch(await completeProviderRedirect(url), { redirect: 'manual' });
    assert.equal(new URL(callback.headers.get('location'), h.fixture.origin).searchParams.get('oidc_link'), 'group_denied');
    assert.equal((await h.fixture.sql('SELECT COUNT(*) AS count FROM oidc_identities'))[0].count, 0);
  } finally { await h.close(); }
});

test('KEPT_OIDC_AUTO_CREATE needs KEPT_OIDC_ALLOWED_GROUPS and only creates regular users', async () => {
  const h = await setup({ KEPT_OIDC_AUTO_CREATE: 'true' });
  try {
    assert.match(h.fixture.output, /KEPT_OIDC_AUTO_CREATE is ignored: it requires KEPT_OIDC_ALLOWED_GROUPS/);
    assert.equal((await h.api('/auth/oidc/config')).registrationEnabled, false);
    const newcomer = { sub: 'e'.repeat(64), email: 'new@example.test', name: 'New', groups: ['Familie'] };
    assert.equal((await h.signIn(newcomer)).searchParams.get('oidc_error'), 'no_account');

    await h.fixture.restart({ KEPT_OIDC_ALLOWED_GROUPS: 'Familie' });
    assert.equal((await h.api('/auth/oidc/config')).registrationEnabled, true);
    assert.equal((await h.signIn({ ...newcomer, groups: ['Gäste'] })).searchParams.get('oidc_error'), 'group_denied');
    const form = await h.signIn(newcomer);
    assert.match(form.pathname, /^\/api\/auth\/oidc\/register\/kept_signup_/);
    const response = await fetch(form, { method: 'POST', redirect: 'manual', headers: { Origin: h.fixture.origin, 'Content-Type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams({ username: 'newcomer', displayName: 'New', email: 'new@example.test', password: 'newcomer-password', confirmPassword: 'newcomer-password', role: 'admin' }) });
    assert.equal(response.status, 302);
    const [created] = await h.fixture.sql("SELECT role FROM users WHERE username = 'newcomer'");
    assert.equal(created.role, 'user');
  } finally { await h.close(); }
});

test("Kept's own 2FA applies after SSO unless the provider reports MFA in amr", async () => {
  const h = await setup();
  try {
    await h.link(subject);
    await h.fixture.sql('UPDATE users SET totpEnabled = 1, totpBackupCodes = ? WHERE id = ?', [JSON.stringify(['ABCDEFGH', 'HGFEDCBA']), h.user.id]);
    const identity = { sub: subject, email: 'x@example.test', name: 'X' };

    // Password only at the provider: the code exchange asks for Kept's 2FA and keeps the code.
    let code = (await h.signIn({ ...identity, amr: ['pwd'] })).searchParams.get('oidc_code');
    assert.equal((await h.api('/auth/oidc/exchange', { body: { code }, status: 401 })).requires2FA, true);
    await h.api('/auth/oidc/exchange', { body: { code, totpToken: 'WRONGONE' }, status: 401 });
    assert.equal((await h.api('/auth/oidc/exchange', { body: { code, totpToken: 'ABCDEFGH' } })).user.username, 'owner');
    await h.api('/auth/oidc/exchange', { body: { code, totpToken: 'HGFEDCBA' }, status: 400 });

    // MFA at the provider: no second prompt.
    code = (await h.signIn({ ...identity, amr: ['pwd', 'mfa', 'otp'] })).searchParams.get('oidc_code');
    assert.ok((await h.api('/auth/oidc/exchange', { body: { code } })).token);

    // KEPT_OIDC_TRUST_MFA=false: Kept's 2FA always applies.
    await h.fixture.restart({ KEPT_OIDC_TRUST_MFA: 'false' });
    code = (await h.signIn({ ...identity, amr: ['pwd', 'mfa', 'otp'] })).searchParams.get('oidc_code');
    assert.equal((await h.api('/auth/oidc/exchange', { body: { code }, status: 401 })).requires2FA, true);
    assert.ok((await h.api('/auth/oidc/exchange', { body: { code, totpToken: 'HGFEDCBA' } })).token);
  } finally { await h.close(); }
});
