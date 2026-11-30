-- FF7Recomp / FF8Recomp / FF9Recomp community setups (Cloudflare D1), one database for all three.
-- Players share a mod list (catalog mods only); others use and vote on it. Nothing here names a person: installs are a random app ID, hashed.

CREATE TABLE IF NOT EXISTS setups (
  id          TEXT PRIMARY KEY,            -- short random id
  game        TEXT NOT NULL DEFAULT 'ff7', -- ff7 | ff8 | ff9
  name        TEXT NOT NULL,
  description TEXT NOT NULL DEFAULT '',
  mods        TEXT NOT NULL,               -- JSON: [{"id": catalog id, "name", "options": {id: value}}], load order
                                           -- (ff7/ff8: the catalog's GUID; ff9: Memoria's InstallationPath)
  status      TEXT NOT NULL DEFAULT 'pending',   -- pending | approved | rejected
  author      TEXT NOT NULL,               -- hashed install id of the sharer (to limit and to let them withdraw)
  app_version TEXT NOT NULL DEFAULT '',
  created_at  INTEGER NOT NULL,            -- unix seconds
  reviewed_at INTEGER,
  uses        INTEGER NOT NULL DEFAULT 0,
  votes       INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS setups_status ON setups(game, status, votes, uses);

-- one use and one vote per install per setup
CREATE TABLE IF NOT EXISTS uses  (setup TEXT NOT NULL, install TEXT NOT NULL, PRIMARY KEY (setup, install));
CREATE TABLE IF NOT EXISTS votes (setup TEXT NOT NULL, install TEXT NOT NULL, PRIMARY KEY (setup, install));

-- rate limits: hashed (install or address + day), deleted after two days
CREATE TABLE IF NOT EXISTS limits (key TEXT PRIMARY KEY, day INTEGER NOT NULL, n INTEGER NOT NULL);

-- each game's catalog mod ids, refreshed daily (a shared setup may name only these)
CREATE TABLE IF NOT EXISTS catalog (game TEXT NOT NULL, id TEXT NOT NULL, name TEXT NOT NULL, PRIMARY KEY (game, id));
CREATE TABLE IF NOT EXISTS meta (key TEXT PRIMARY KEY, value TEXT NOT NULL);
