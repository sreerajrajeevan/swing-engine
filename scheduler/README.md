# External paper scheduler

This Worker replaces GitHub's unreliable one-off schedule event. Its three UTC Cron Triggers correspond to 07:40, 08:10, and 08:40 Asia/Kolkata on weekdays. The Worker dispatches only on a NORMAL session in the pinned NSE calendar. GitHub remains the execution environment; the Worker never contacts Angel One or Neon directly.

## Safety and idempotency

- The GitHub workflow is workflow_dispatch only. A dry-run is available without trading credentials.
- A paper cycle requires the configured GitHub App bot actor, PAPER_SCHEDULER_ENABLED=true, a valid NSE session, the exact previous completed normal NSE session, and a strict pre-09:15 IST check.
- Prices and indicators are refreshed and PAPER_READINESS must pass before the Worker grants a unique D1 claim for that evaluation session.
- paper_cycle_claims.session_date is the database-backed at-most-once lock across all three trigger attempts. Claims are never automatically released. A failed claimed run needs manual journal inspection; no automatic retry can create a second cycle.
- The existing restricted Neon role, TLS, paper-only application mode, portfolio limits, and broker-order prohibition remain enforced.
- Every scheduled invocation is written to the append-only `scheduler_invocations` table before authentication. Each row stores only slot, session/time, outcome, and a sanitized stage/category. The existing `scheduler_attempts` and `paper_cycle_claims` remain the dispatch and session idempotency locks.
- The Worker emits sanitized failure categories and checks for a missing prior paper-cycle claim on normal NSE sessions. It never logs tokens, private keys, database credentials, or raw authorization headers.
- `GET /health` performs a read-only GitHub App, pinned-calendar, and D1-schema check. It always reports `trading: false`.
- GitHub Actions provides a manual-only production dry-run verifier. It calls `/health`, the read-only `/claim-check`, then `/test-dispatch`, and waits for the resulting app-authenticated dry-run workflow. It never loads trading secrets.
- POST /test-dispatch dispatches operation=dry-run; it cannot request a paper cycle.
- The pinned NSE calendar ends in 2026. The scheduler intentionally stops once its calendar has no coverage; extend and review the canonical calendar before 2027.
- There is no GitHub cron trigger in the workflow.

## Required one-time setup

Create a GitHub App dedicated to this repository. Give it only repository Contents: read and Actions: write, install it only on sreerajrajeevan/swing-engine, and generate its private key. Configure these as Cloudflare Worker secrets:

- GITHUB_APP_PRIVATE_KEY
- PAPER_SCHEDULER_CALLBACK_TOKEN — a high-entropy random value, also stored as the GitHub repository Actions secret of the same name
- SCHEDULER_DRY_RUN_TOKEN — a separate high-entropy test token, Cloudflare only

Set Cloudflare Worker variables (not secret values):
- GITHUB_APP_ID
- GITHUB_INSTALLATION_ID

Set the GitHub repository variables:

- PAPER_SCHEDULER_ENABLED=true only after a dry-run succeeds
- PAPER_SCHEDULER_ACTOR=<the installed GitHub App's exact bot login>
- PAPER_SCHEDULER_URL=<deployed Worker base URL>

Create a Cloudflare D1 database named swing-engine-paper-scheduler, put its database ID into wrangler.jsonc, apply schema.sql, then deploy the Worker. For an existing production D1 database, apply `migrations/0002_scheduler_invocations.sql` once before deploying the new Worker. Add GitHub Actions secret PAPER_SCHEDULER_CALLBACK_TOKEN with the same generated value as the Worker secret. Do not send any secret value through chat, commits, or workflow inputs.

## End-to-end verification

After deployment, call the Worker's /test-dispatch with its test token from a secure terminal. Confirm that GitHub creates a paper-cycle.yml run with operation=dry-run; confirm its summary states that no secrets were accessed and no data/journal operation occurred. Only then set PAPER_SCHEDULER_ENABLED=true. The three expected UTC triggers are 02:10, 02:40, and 03:10, Monday to Friday; NSE holidays and special sessions are skipped using the canonical calendar.

## Incident handling

Inspect D1 paper_cycle_claims and the persisted Neon paper journal before any recovery. A CLAIMED or FAILED_AFTER_CLAIM session remains locked. Do not delete or reset a claim merely to retry. Real-money broker APIs are not present in the Worker or workflow.
