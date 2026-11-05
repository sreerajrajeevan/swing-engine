# Neon bootstrap marker recovery

This procedure is for an operational Neon database whose schema exists but
whose `swing_engine_bootstrap_state` checkpoint is missing. It is not a
database bootstrap or data import.

The recovery workflow is manual-only and restricted to `build-with-ai`.
It never drops or alters existing application objects. The default
`confirm_schema_recovery=false` performs only a read-only Neon audit.

## Audit and recovery

1. Dispatch **BASELINE_V1 paper trading (manual only)** on `build-with-ai`
   with operation `bootstrap-recovery` and leave **Confirm schema recovery**
   unchecked.
2. The workflow checks out one commit, creates the Hibernate `create-only`
   schema in a disposable local PostgreSQL 17 service, and fingerprints that
   reference together with the source commit. Local SSL is disabled only for
   the loopback-only disposable service; Neon connections continue to require
   `sslmode=verify-full` and the trusted runner CA bundle.
3. The Neon audit compares the reference and production PostgreSQL major
   version, application schemas, relations, columns/types/defaults, constraints,
   indexes, sequences and ownership, views/partitions, triggers, policies,
   routines/types/operators/collations/conversions/statistics, extensions and
   other captured database-level objects. It also checks every table and
   materialized view for rows, every sequence for a pristine initial state,
   large objects for absence, and confirms the marker is absent.
4. Recovery is eligible only when every comparison is exact and all data/state
   checks are empty. Any unknown schema/object, version mismatch, nonzero row,
   advanced sequence, foreign table, existing marker, or inconclusive query
   fails closed.
5. Only after reviewing a successful audit, dispatch the same operation again
   and explicitly check **Confirm schema recovery**. The recovery command repeats
   the audit, then in one transaction disables row-security filtering, locks
   the verified data relations against writes, rechecks the live schema,
   objects, rows and sequence state, and creates/inserts the existing verified
   marker. Any recheck failure rolls back the transaction. The normal resume
   validator verifies the checkpoint afterward.

The authorized recovery creates only the checkpoint row. It does not import
market data, create paper records, run trading, or enable scheduling.

## Required repository settings

The workflow uses the existing `PAPER_BOOTSTRAP_DB_URL`,
`PAPER_BOOTSTRAP_DB_USERNAME`, and `PAPER_BOOTSTRAP_DB_PASSWORD` Actions
secrets plus the non-secret `PAPER_BOOTSTRAP_EXPECTED_DB_HOST` variable. It
does not use Angel One secrets. No credential values should be placed in source
or included in workflow output.

If the Neon PostgreSQL major version is not 17, the reference service version
must be aligned before an audit can pass. The version check intentionally
rejects cross-major schema comparisons.
