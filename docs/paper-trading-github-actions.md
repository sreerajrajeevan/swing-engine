# BASELINE_V1 paper trading on GitHub Actions

This prepares a manual-only path. The workflow has no `schedule` trigger, does not place real orders, and does not run unless selected through `workflow_dispatch`. Its default operation is `validate-only`; a paper cycle additionally requires the explicit `confirm_paper_cycle=true` input.

## Database footprint and scope

The local PostgreSQL server could not be measured during preparation: the configured local connection requires `DB_PASSWORD`, which is not available in the current environment. No local database was modified. The cloud estimate below is therefore a planning estimate, not a measured local size.

The existing application asks Angel One for five years of data when a stock has no price history. The cloud bootstrap profile bounds a new operational database to 460 calendar days (about 300–330 NSE sessions), enough warmup for the existing EMA200 and other indicators with a margin. For roughly 500 stocks this is about 150,000–165,000 daily-price rows plus the same number of daily-indicator rows. Using a conservative 1 KB combined storage budget per stock/session for row data, indexes, and overhead gives approximately 150–165 MB. Allowing additional room for PostgreSQL metadata, growth, and journal/portfolio rows, plan on **under 250 MB**; virtual capital is a setting and does not add meaningful storage. Do not copy historical research datasets or protected data.

Neon announced 1 GB of Postgres storage per Free project on 2 October 2026, so the bounded operational dataset is expected to fit with substantial headroom. The local database’s actual current bytes remain unverified; measure the new Neon database with `pg_database_size` and `pg_total_relation_size` after bootstrap. [Neon Free-plan announcement](https://neon.com/blog/neon-free-plan-1-gb-per-project)

## One-time cloud bootstrap

Create a **new, empty** Neon project/database. Do not restore or dump the local database. Use a project-owner connection only for the one-time bootstrap. The bootstrap workflow creates the application schema, loads the current Nifty 500 list, attaches Angel One instrument tokens, then fetches the bounded price warmup and calculates indicators. It does not create a paper journal, signal, trade, or portfolio. It does not access research tables’ contents.

Configure these GitHub Actions secrets in the private repository. For each database URL, use a JDBC URL with `?sslmode=require`; keep the username and password in separate secrets.

- `PAPER_BOOTSTRAP_DB_URL`
- `PAPER_BOOTSTRAP_DB_USERNAME`
- `PAPER_BOOTSTRAP_DB_PASSWORD`
- `ANGEL_API_KEY`
- `ANGEL_CLIENT_CODE`
- `ANGEL_PIN`
- `ANGEL_TOTP_SECRET`
- `ANGEL_CLIENT_PUBLIC_IP`

Then choose **Actions → BASELINE_V1 paper trading (manual only) → Run workflow**, select branch `build-with-ai`, and choose `bootstrap-operational-data`. This only bootstraps market data; automatic scheduling and paper trading remain disabled.

After bootstrap, create a separate login role named `swing_paper_runtime` in Neon and set its password there. As the project owner, run [`cloud-paper-runtime-grants.sql`](../backend/src/main/resources/db/cloud-paper-runtime-grants.sql). It grants access only to the stock, daily-price, daily-indicator, and BASELINE_V1 paper tables; it grants no access to `historical_*` tables. Put its connection details in these runtime secrets:

- `PAPER_DB_URL`
- `PAPER_DB_USERNAME`
- `PAPER_DB_PASSWORD`

Keep the bootstrap-owner secrets out of routine paper cycles. The cloud runtime profile uses TLS and disables Hibernate DDL, so routine execution cannot alter the schema. Do not migrate credentials, old paper journals, old paper trades, or portfolio records. The first fresh paper journal and virtual portfolio are created prospectively by a later, explicitly confirmed paper cycle; the approved settings remain ₹100,000 capital, 0.5% risk/trade, 10% position cap, 10 positions, 100% gross exposure, no leverage.

## Manual paper-cycle safeguards

To prepare for a later test, add the runtime database secrets and Angel One secrets above. Select `manual-paper-cycle` and set `confirm_paper_cycle=true` only when ready to conduct that test. The workflow then:

1. Runs `./gradlew test check` on Java 21.
2. Requires a canonical NSE trading session and a start strictly before 09:15 Asia/Kolkata; holidays, weekends, unknown calendar dates, or a late runner fail closed.
3. Refreshes only through the safe completed-session selector and recalculates indicators. The application then requires price/indicator/session watermarks to match with zero stale symbols, integrity warnings, duplicates, or future rows before any journal mutation.
4. Rechecks the cutoff and passes the completed evaluation session as the prospective start. The existing signal timestamp guard rejects any next-open fill whose signal was not created before that session’s official open; journal-gap fills remain rejected.
5. Uses workflow-level concurrency serialization, plus the existing unique/idempotent paper journal and trade keys. Scheduling remains disabled.

If any stock remains stale (including a suspended or failed-refresh symbol), the cycle stops before journal mutation. Resolve or explicitly exclude the data problem through the existing supported operations before trying again; never create a synthetic bar.

The workflow writes a concise paper-cycle result to the GitHub Actions run summary. On failure, the summary reports the failed run status and the step logs contain the operational error; secret values are not echoed.

## Manual test on `build-with-ai` and later scheduling

The repository’s default branch is `main`. GitHub requires a `workflow_dispatch` workflow to exist on the default branch before it can be manually triggered, though the Run workflow dialog can then select `build-with-ai` as the execution ref. Therefore this change can be pushed and reviewed on `build-with-ai` now, but a GitHub-hosted manual run becomes available only after the workflow is merged or copied to `main`. [GitHub manual workflow documentation](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/manually-run-a-workflow)

Do not add a schedule yet. After the manual workflow succeeds on `build-with-ai`, review its summary, verify the runtime role cannot access research tables, and merge the approved workflow to `main`. Only then should a separate reviewed change add the schedule and enable scheduling. 7:40 AM IST is 02:10 UTC, so the UTC cron would be `10 2 * * 1-5`; GitHub schedules use the default branch and can be delayed, so the same pre-open cutoff intentionally skips a late run. [GitHub schedule-event documentation](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows)

## Known operational prerequisites

- The canonical calendar resource currently covers 2022–2026. Extend and verify it before running cycles in 2027; the guard rejects out-of-coverage dates.
- Angel One login sends a configured public-IP header while standard GitHub-hosted runner egress addresses are not pinned to this workflow. Confirm SmartAPI accepts that hosted-runner network path before relying on the bootstrap or refresh; if not, a stable-egress market-data runner/provider is needed.
- The current local PostgreSQL size could not be measured because the local password was unavailable. The Neon estimate is based on the bounded row window and should be checked on the new cloud database before enabling any future schedule.
