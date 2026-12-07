// Fork tech-kev (SOF-106): Konto-Einstellungen, die es nur in diesem Fork gibt.
//
// Eigene Tabelle statt neuer Spalten in `users`, damit Upstream-Merges an der
// Benutzertabelle konfliktfrei bleiben. Ein Eintrag pro Benutzer und Schlüssel,
// Werte als JSON. Bisher: reminderMoveToTop (Notiz nach oben schieben, wenn
// eine Erinnerung auslöst).

const PREFERENCES = {
  reminderMoveToTop: { fallback: false, valid: value => typeof value === 'boolean' }
};

async function initForkPreferencesSchema({ run }) {
  await run(`CREATE TABLE IF NOT EXISTS fork_user_preferences (
    userId INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    key TEXT NOT NULL,
    value TEXT NOT NULL,
    updatedAt TEXT NOT NULL,
    PRIMARY KEY (userId, key)
  )`);
}

async function readForkPreferences(all, userId) {
  const result = Object.fromEntries(Object.entries(PREFERENCES).map(([key, spec]) => [key, spec.fallback]));
  const rows = await all('SELECT key, value FROM fork_user_preferences WHERE userId = ?', [userId]);
  for (const row of rows) {
    const spec = PREFERENCES[row.key];
    if (!spec) continue;
    try {
      const value = JSON.parse(row.value);
      if (spec.valid(value)) result[row.key] = value;
    } catch {}
  }
  return result;
}

function mountForkPreferenceRoutes(app, { requireAuth, asyncRoute, run, all }) {
  app.get('/api/fork/preferences', requireAuth, asyncRoute(async (req, res) => {
    res.json(await readForkPreferences(all, req.user.id));
  }));

  app.patch('/api/fork/preferences', requireAuth, asyncRoute(async (req, res) => {
    const body = req.body && typeof req.body === 'object' && !Array.isArray(req.body) ? req.body : null;
    if (!body) return res.status(400).json({ error: 'Expected an object.' });
    const entries = Object.entries(body);
    for (const [key, value] of entries) {
      const spec = PREFERENCES[key];
      if (!spec) return res.status(400).json({ error: `Unknown preference: ${key}` });
      if (!spec.valid(value)) return res.status(400).json({ error: `Invalid value for ${key}.` });
    }
    const now = new Date().toISOString();
    for (const [key, value] of entries) {
      await run(`INSERT INTO fork_user_preferences (userId, key, value, updatedAt) VALUES (?, ?, ?, ?)
        ON CONFLICT (userId, key) DO UPDATE SET value = excluded.value, updatedAt = excluded.updatedAt`,
      [req.user.id, key, JSON.stringify(value), now]);
    }
    res.json(await readForkPreferences(all, req.user.id));
  }));
}

module.exports = { initForkPreferencesSchema, mountForkPreferenceRoutes, readForkPreferences };
