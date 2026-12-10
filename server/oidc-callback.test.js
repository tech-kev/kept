// Fork tech-kev (SOF-139): the OIDC callback must always answer with a redirect,
// send app sign-ins back to the app (also when they fail) and log why.
const { test } = require('node:test');
const assert = require('node:assert/strict');
const { startFixture } = require('../test-support/session-fixture.cjs');

async function setup() {
  const { startProvider, completeProviderRedirect } = await import('../test-support/oidc-provider.mjs');
  const provider = await startProvider();
  const env = { KEPT_OIDC_ISSUER: provider.issuer, KEPT_OIDC_CLIENT_ID: 'kept-test', KEPT_OIDC_CLIENT_SECRET: 'test-secret' };
  let fixture;
  try {
    fixture = await startFixture({ env });
    async function api(path, body, token, status = 200) {
      const response = await fetch(fixture.origin + '/api' + path, { method: body ? 'POST' : 'GET', redirect: 'manual',
        headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}) }, body: body ? JSON.stringify(body) : undefined });
      assert.equal(response.status, status, await response.clone().text());
      return response.json();
    }
    const credentials = { username: 'owner', displayName: 'Owner', password: 'isolated-oidc-password', email: 'owner@example.test' };
    await api('/setup/admin', credentials, undefined, 201);
    const { token } = await api('/auth/login', credentials);
    provider.setIdentity({ sub: 'owner-subject', email: credentials.email, name: 'Owner' });
    const link = await api('/auth/oidc/link/start', {}, token);
    assert.equal((await fetch(await completeProviderRedirect(link.url), { redirect: 'manual' })).status, 302);

    // Returns the callback URL the provider sends the browser to.
    async function providerCallback(native) {
      const query = native ? '?return_url=' + encodeURIComponent('kept://auth/oidc') : '';
      const start = await fetch(`${fixture.origin}/api/auth/oidc/start${query}`, { redirect: 'manual' });
      assert.equal(start.status, 302);
      return new URL(await completeProviderRedirect(start.headers.get('location')));
    }
    async function follow(url) {
      const response = await fetch(url, { redirect: 'manual' });
      assert.equal(response.status, 302, await response.clone().text());
      return new URL(response.headers.get('location'), fixture.origin);
    }
    return { fixture, api, providerCallback, follow, close: async () => { await fixture.close(); await provider.close(); } };
  } catch (error) { await fixture?.close(); await provider.close(); throw error; }
}

const appTarget = url => `${url.protocol}//${url.host}${url.pathname}`;

test('a repeated OIDC callback answers with the first result instead of "expired"', async () => {
  const h = await setup();
  try {
    const callback = await h.providerCallback(true);
    assert.match(callback.searchParams.get('state'), /^native\./);
    const [first, second] = await Promise.all([h.follow(callback), h.follow(callback)]);
    assert.equal(appTarget(first), 'kept://auth/oidc');
    assert.ok(first.searchParams.get('oidc_code'));
    assert.equal(second.href, first.href, 'concurrent repeat gets the same login code');
    assert.equal((await h.follow(callback)).href, first.href, 'later repeat gets the same login code');
    const login = await h.api('/auth/oidc/exchange', { code: first.searchParams.get('oidc_code') });
    assert.equal(login.user.username, 'owner');
    await h.api('/auth/oidc/exchange', { code: first.searchParams.get('oidc_code') }, undefined, 400);
    assert.match(h.fixture.output, /Code exchange failed: code already used \[app\]/);

    const browser = await h.follow(await h.providerCallback(false));
    assert.equal(browser.pathname, '/login');
    assert.ok(browser.searchParams.get('oidc_code'));
  } finally { await h.close(); }
});

test('failed OIDC callbacks return app sign-ins to the app and log the reason', async () => {
  const h = await setup();
  try {
    // Unknown or expired state: back to the app for app sign-ins, web login otherwise.
    const unknownApp = await h.follow(`${h.fixture.origin}/api/auth/oidc/callback?state=native.unknown&code=x`);
    assert.equal(appTarget(unknownApp), 'kept://auth/oidc');
    assert.equal(unknownApp.searchParams.get('oidc_error'), 'expired');
    const unknownBrowser = await h.follow(`${h.fixture.origin}/api/auth/oidc/callback?state=unknown&code=x`);
    assert.equal(unknownBrowser.pathname, '/login');
    assert.equal(unknownBrowser.searchParams.get('oidc_error'), 'expired');
    assert.match(h.fixture.output, /Sign-in failed: expired \(unknown or expired state.*\[app, redirect_uri http:\/\/127\.0\.0\.1:\d+\/api\/auth\/oidc\/callback\]/);

    // The provider reports an error instead of a code.
    const denied = await h.providerCallback(true);
    denied.searchParams.delete('code');
    denied.searchParams.set('error', 'access_denied');
    denied.searchParams.set('error_description', 'User cancelled');
    const deniedTarget = await h.follow(denied);
    assert.equal(appTarget(deniedTarget), 'kept://auth/oidc');
    assert.equal(deniedTarget.searchParams.get('oidc_error'), 'provider_error');
    assert.match(h.fixture.output, /Sign-in failed: provider_error \(provider answered access_denied: User cancelled\)/);

    // The token request fails (here: a code the provider doesn't know).
    const bogus = await h.providerCallback(true);
    const realCode = bogus.searchParams.get('code');
    bogus.searchParams.set('code', 'not-a-real-code');
    const bogusTarget = await h.follow(bogus);
    assert.equal(appTarget(bogusTarget), 'kept://auth/oidc');
    assert.equal(bogusTarget.searchParams.get('oidc_error'), 'token_exchange_failed');
    assert.match(h.fixture.output, /Sign-in failed: token_exchange_failed \(.*invalid_grant/);

    // The used state can't be replayed with another code.
    bogus.searchParams.set('code', realCode);
    assert.equal((await h.follow(bogus)).searchParams.get('oidc_error'), 'already_used');

    // Browser sign-ins keep the web login page.
    const browserBogus = await h.providerCallback(false);
    browserBogus.searchParams.set('code', 'not-a-real-code');
    const browserTarget = await h.follow(browserBogus);
    assert.equal(browserTarget.pathname, '/login');
    assert.equal(browserTarget.searchParams.get('oidc_error'), 'token_exchange_failed');
  } finally { await h.close(); }
});
