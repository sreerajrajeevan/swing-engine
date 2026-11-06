# BASELINE_V1 paper trading on GitHub Actions

This prepares a manual-only path. The workflow has no `schedule` trigger, does not place real orders, and does not run unless selected through `workflow_dispatch`. Its default operation is `validate-only`; a paper cycle additionally requires the explicit `confirm_paper_cycle=true` input.

## Database footprint and scope

The local PostgreSQL server could not be measured during preparation: the configured local connection requires `DB_PASSWORD`, which is not available in the current environment. No local database was modified. The cloud estimate below is therefore a planning estimate, not a measured local size.

The existing application asks Angel One for five years of data when a stock has no price history. The cloud bootstrap profile bounds a new operational database to 460 calendar days (about 300–330 NSE sessions), enough warmup for the existing EMA200 and other indicators with a margin. For roughly 500 stocks this is about 150,000–165,000 daily-price rows plus the same number of daily-indicator rows. Using a conservative 1 KB combined storage budget per stock/session for row data, indexes, and overhead gives approximately 150–165 MB. Allowing additional room for PostgreSQL metadata, growth, and journal/portfolio rows, plan on **under 250 MB**; virtual capital is a setting and does not add meaningful storage. Do not copy historical research datasets or protected data.

Neon announced 1 GB of Postgres storage per Free project on 2 October 2026, so the bounded operational dataset is expected to fit with substantial headroom. The local database’s actual current bytes remain unverified; measure the new Neon database with `pg_database_size` and `pg_total_relation_size` after bootstrap. [Neon Free-plan announcement](https://neon.com/blog/neon-free-plan-1-gb-per-project)

## One-time cloud bootstrap

Create a **new, empty** Neon project/database. Do not restore or dump the local database. Use a project-owner connection only for the one-time bootstrap. The bootstrap requires an empty database for its first schema creation. It records a fingerprinted SWING_ENGINE_BOOTSTRAP_V1 / OPERATIONAL_SCHEMA_V1 checkpoint with source commit provenance after schema creation. A rerun may resume only when that marker is valid and the current schema fingerprint matches exactly; unknown tables, schema drift, or an unmarked existing database are rejected. Resume skips schema DDL. If execution stops between the fresh schema creation and checkpoint write, the unmarked database is rejected for manual review; it is never auto-adopted. Nifty metadata is insert-only for existing stocks in the bootstrap profile, and symbol tokens fill only missing values. The workflow then fetches up to 460 calendar days of price history (about 300–330 sessions) and calculates indicators. The completed-session selector excludes an unconfirmed current-day daily bar. Existing prices and indicators are append-only and duplicate dates are skipped. Each stock is persisted independently; if the workflow stops after the checkpoint, rerun the same operation after fixing the reported cause; it continues from stored per-stock watermarks. In the bootstrap profile, missing candles or any price/indicator error fail the workflow immediately, so a partial import cannot be mistaken for success. No price is synthesized. It does not create a paper journal, signal, trade, or portfolio, and it does not read research tables.

Configure these GitHub Actions secrets in the private repository. For the database URL, use a JDBC URL with `?sslmode=verify-full`; keep username and password in separate secrets. The preflight client validates the server certificate chain and hostname. The bootstrap JDBC connection uses the same strict TLS mode.

Secrets:
- `PAPER_BOOTSTRAP_DB_URL`
- `PAPER_BOOTSTRAP_DB_USERNAME`
- `PAPER_BOOTSTRAP_DB_PASSWORD`
- `ANGEL_API_KEY`
- `ANGEL_CLIENT_CODE`
- `ANGEL_PIN`
- `ANGEL_TOTP_SECRET`

Add the GitHub Actions **variable** `PAPER_BOOTSTRAP_EXPECTED_DB_HOST` (not a secret) with the hostname shown for the Neon `production` branch. The preflight compares this exact host with the hostname in the secret URL, requires the Neon host suffix, database `neondb`, and TLS with certificate-chain and hostname verification (`verify-full`). It then runs a read-only PostgreSQL query in a read-only transaction to verify the connected database and TLS. It never prints the URL, host, username or password. The expected-host variable is an operator-pinned check; it does not call the Neon management API.

Choose **Actions → BASELINE_V1 paper trading (manual only) → Run workflow**, select `build-with-ai`, and first choose `bootstrap-preflight`. This operation checks required-secret presence, read-only Neon connectivity and TLS, derives the actual GitHub runner egress IP using the already-tested Angel probe logic, and performs only the known read-only RELIANCE historical-candle probe. It does not create schema or import data.

Only after that operation passes should you select `bootstrap-operational-data`. The import workflow again runs these read-only checks before schema creation. It derives `ANGEL_CLIENT_PUBLIC_IP` at runtime from the runner's actual egress address; no static-IP secret is needed for bootstrap. Both operations remain manual-only; automatic scheduling and paper trading stay disabled.

After bootstrap, create a separate login role named `swing_paper_runtime` in Neon and set its password there. As the project owner, run [`cloud-paper-runtime-grants.sql`](../backend/src/main/resources/db/cloud-paper-runtime-grants.sql). It grants access only to the stock, daily-price, daily-indicator, and BASELINE_V1 paper tables; it grants no access to `historical_*` tables. Put its connection details in these runtime secrets:

- `PAPER_DB_URL`
- `PAPER_DB_USERNAME`
- `PAPER_DB_PASSWORD`

Keep the bootstrap-owner secrets out of routine paper cycles. The cloud runtime profile uses TLS and disables Hibernate DDL, so routine execution cannot alter the schema. Do not migrate credentials, old paper journals, old paper trades, or portfolio records. The first fresh paper journal and virtual portfolio are created prospectively by a later, explicitly confirmed paper cycle; the approved settings remain ₹100,000 capital, 0.5% risk/trade, 10% position cap, 10 positions, 100% gross exposure, no leverage.

## Angel One bootstrap request pacing

SmartAPI currently documents historical candle limits of 3 requests/second, 120/minute, and 5,000/hour; limits are enforced per client code. Login is limited to one request/second. The import performs one ONE_DAY candle request per stock, paced at one request per second, and the 460-day range is below the documented 2,000-day per-request maximum. The flow deliberately does not automatically retry failed/rate-limited requests: it stops on the first symbol failure, keeps already committed per-stock rows, and can be safely dispatched again after the issue is resolved. This avoids retry storms and duplicate writes. Ensure no other process is using the same Angel client code during the import.

## Manual paper-cycle safeguards

To prepare for a later test, add the runtime database secrets and Angel One secrets above. Select `manual-paper-cycle` and set `confirm_paper_cycle=true` only when ready to conduct that test. The workflow then:

1. Runs `./gradlew test check` on Java 21.
2. Requires a canonical NSE trading session and a start strictly before 09:15 Asia/Kolkata; holidays, weekends, unknown calendar dates, or a late runner fail closed.
3. Refreshes only through the safe completed-session selector and recalculates indicators. The application then requires price/indicator/session watermarks to match with zero stale symbols, integrity warnings, duplicates, or future rows before any journal mutation.
4. Rechecks the cutoff and passes the completed evaluation session as the prospective start. The existing signal timestamp guard rejects any next-open fill whose signal was not created before that session’s official open; journal-gap fills remain rejected.
5. Uses workflow-level concurrency serialization, plus the existing unique/idempotent paper journal and trade keys. Scheduling remains disabled.

If any active stock remains stale (including a suspended or failed-refresh symbol), the cycle stops before journal mutation. Reviewed operational exclusions are documented in [operational-marketdata-eligibility.md](../backend/docs/operational-marketdata-eligibility.md); they remain inactive until their classification or provider mapping is reverified. Never create a synthetic bar.

The workflow writes a concise paper-cycle result to the GitHub Actions run summary. On failure, the summary reports the failed run status and the step logs contain the operational error; secret values are not echoed.

## Manual test on `build-with-ai` and later scheduling

The repository’s default branch is `main`. GitHub requires a `workflow_dispatch` workflow to exist on the default branch before it can be manually triggered, though the Run workflow dialog can then select `build-with-ai` as the execution ref. Therefore this change can be pushed and reviewed on `build-with-ai` now, but a GitHub-hosted manual run becomes available only after the workflow is merged or copied to `main`. [GitHub manual workflow documentation](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/manually-run-a-workflow)

Do not add a schedule yet. After the manual workflow succeeds on `build-with-ai`, review its summary, verify the runtime role cannot access research tables, and merge the approved workflow to `main`. Only then should a separate reviewed change add the schedule and enable scheduling. 7:40 AM IST is 02:10 UTC, so the UTC cron would be `10 2 * * 1-5`; GitHub schedules use the default branch and can be delayed, so the same pre-open cutoff intentionally skips a late run. [GitHub schedule-event documentation](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows)

## Known operational prerequisites

- The canonical calendar resource currently covers 2022–2026. Extend and verify it before running cycles in 2027; the guard rejects out-of-coverage dates.
- The first bootstrap remains blocked until `bootstrap-preflight` passes using the current secrets and the production-branch hostname copied into `PAPER_BOOTSTRAP_EXPECTED_DB_HOST`.
- Bootstrap derives the actual runner egress IP at runtime with the same helper used by the successful Angel One read-only test. This header is not pinned across separate GitHub-hosted runs; if Angel later rejects the hosted-runner network path, stop and use an allowed stable-egress runner/provider rather than spoofing an address.
- The current local PostgreSQL size could not be measured because the local password was unavailable. The Neon estimate is based on the bounded row window and should be checked on the new cloud database before enabling any future schedule.
