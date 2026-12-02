CREATE TABLE IF NOT EXISTS scheduler_attempts (
  session_date TEXT NOT NULL,
  slot TEXT NOT NULL CHECK (slot IN ('0740', '0810', '0840')),
  attempted_at TEXT NOT NULL,
  outcome TEXT NOT NULL CHECK (outcome IN ('DISPATCHING', 'DISPATCHED', 'DISPATCH_FAILED')),
  PRIMARY KEY (session_date, slot)
);

CREATE TABLE IF NOT EXISTS paper_cycle_claims (
  session_date TEXT PRIMARY KEY,
  run_id TEXT NOT NULL UNIQUE,
  status TEXT NOT NULL CHECK (status IN ('CLAIMED', 'COMPLETED', 'FAILED_AFTER_CLAIM')),
  claimed_at TEXT NOT NULL,
  updated_at TEXT
);

-- Claims are deliberately not auto-released. A failed run must be inspected
-- against the Neon journal before any operator authorizes a recovery action.

CREATE TABLE IF NOT EXISTS scheduler_invocations (
  invocation_id TEXT PRIMARY KEY,
  scheduled_at TEXT NOT NULL,
  session_date TEXT NOT NULL,
  slot TEXT NOT NULL,
  outcome TEXT NOT NULL CHECK (outcome IN ('STARTED', 'DISPATCHED', 'SKIPPED', 'FAILED', 'DUPLICATE')),
  stage TEXT NOT NULL,
  category TEXT NOT NULL,
  updated_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS scheduler_invocations_session_idx
  ON scheduler_invocations(session_date, scheduled_at);
