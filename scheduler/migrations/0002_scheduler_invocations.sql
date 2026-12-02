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
