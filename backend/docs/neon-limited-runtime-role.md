# Restricted Neon runtime role migration

The paper-trading runtime must use `swing_paper_runtime_limited`. Create this PostgreSQL role in the Neon SQL Editor on the **production** branch and **neondb** database. Do not create it with Neon Console, API, or CLI role-creation controls: Neon grants `neon_superuser` membership to roles created through those controls. SQL-created roles are not given that membership by default. See [Neon role management](https://neon.com/docs/manage/roles).

## Provision the role

Run this in Neon SQL Editor as the database owner:

```sql
CREATE ROLE swing_paper_runtime_limited
  WITH LOGIN NOINHERIT
       NOSUPERUSER NOCREATEDB NOCREATEROLE
       NOREPLICATION NOBYPASSRLS;
```

This creates the login without a password. Then, in the Neon Console Roles page, use **Reset password** on this already-existing role to generate its password. Password reset does not create a role. Keep the generated password out of SQL query text, shell output, workflow logs, chat, and Git. Copy it directly into the GitHub Actions secret described below.

Next, run the contents of `backend/src/main/resources/db/cloud-paper-runtime-grants.sql` in Neon SQL Editor. The script refuses to proceed if the role is missing, has unsafe role attributes, or has direct/transitive role memberships. It replaces that role's public-schema ACLs with the minimum operational-table access and sequence `USAGE`. It does not change application rows or alter the old login.

## Update runtime secrets

In GitHub repository **Settings → Secrets and variables → Actions**, set:

- `PAPER_DB_USERNAME` = `swing_paper_runtime_limited`
- `PAPER_DB_PASSWORD` = the generated password for this role

Keep `PAPER_DB_URL` unchanged, including `sslmode=verify-full`. Do not copy connection strings with embedded passwords into logs or repository files.

## Verify before any paper cycle

Dispatch **BASELINE_V1 paper trading (manual only)** on `build-with-ai` with:

- Operation: `runtime-readiness`
- Confirm schema recovery: unchecked
- Confirm paper cycle: unchecked

The read-only audit verifies the exact runtime role, login and role flags, transitive memberships, TLS/target, operational table privileges, sequence privileges, and absence of access to protected historical tables. Proceed to a paper cycle only after this check and the market-data/freshness checks pass.

Keep the old `swing_paper_runtime` login unchanged until the new identity passes readiness and dependencies are checked. Then disable the old login only if Neon permits it and it owns no objects, memberships, or other dependencies. Do not reuse its password. Automatic scheduling remains disabled until the first prospective paper cycle is validated.
