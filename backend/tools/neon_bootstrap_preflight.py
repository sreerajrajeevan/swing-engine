#!/usr/bin/env python3
"""Fail-closed, read-only preflight for the Neon operational bootstrap.

Never logs connection URLs, usernames, passwords, provider responses, or hostnames.
"""
from __future__ import annotations

import argparse
import os
import subprocess
import sys
from urllib.parse import parse_qs, unquote, urlsplit


REQUIRED_SECRETS = (
    "PAPER_BOOTSTRAP_DB_URL",
    "PAPER_BOOTSTRAP_DB_USERNAME",
    "PAPER_BOOTSTRAP_DB_PASSWORD",
    "ANGEL_API_KEY",
    "ANGEL_CLIENT_CODE",
    "ANGEL_PIN",
    "ANGEL_TOTP_SECRET",
)
EXPECTED_HOST_VARIABLE = "PAPER_BOOTSTRAP_EXPECTED_DB_HOST"


class PreflightFailure(Exception):
    def __init__(self, stage: str, category: str):
        super().__init__(f"{stage}:{category}")
        self.stage = stage
        self.category = category


def validate_environment(env: dict[str, str]):
    missing = [name for name in REQUIRED_SECRETS if not env.get(name)]
    if missing:
        raise PreflightFailure("configuration", "missing_values:" + ",".join(missing))
    expected_host = env.get(EXPECTED_HOST_VARIABLE, "").strip().lower()
    if not expected_host:
        raise PreflightFailure("configuration", "missing_variable:" + EXPECTED_HOST_VARIABLE)

    jdbc_url = env["PAPER_BOOTSTRAP_DB_URL"]
    if not jdbc_url.startswith("jdbc:postgresql://"):
        raise PreflightFailure("endpoint_validation", "unsupported_jdbc_url")
    parsed = urlsplit(jdbc_url[len("jdbc:"):])
    if not parsed.hostname or parsed.username or parsed.password:
        raise PreflightFailure("endpoint_validation", "invalid_or_embedded_credentials")
    host = parsed.hostname.lower()
    if not host.endswith(".neon.tech") or host != expected_host:
        raise PreflightFailure("endpoint_validation", "host_does_not_match_expected_neon_production")
    if unquote(parsed.path.lstrip("/")) != "neondb":
        raise PreflightFailure("endpoint_validation", "database_must_be_neondb")
    query = parse_qs(parsed.query, keep_blank_values=True)
    if any(key.lower() in {"user", "username", "password", "pwd"} for key in query):
        raise PreflightFailure("endpoint_validation", "credentials_must_be_separate_secrets")
    if query.get("sslmode", [""])[-1].lower() != "require":
        raise PreflightFailure("endpoint_validation", "sslmode_require_required")
    try:
        port = parsed.port or 5432
    except ValueError:
        raise PreflightFailure("endpoint_validation", "invalid_port") from None
    return host, port


def check_read_only_connection(env: dict[str, str], run=subprocess.run) -> int:
    host, port = validate_environment(env)
    psql_env = {
        **os.environ,
        "PGHOST": host,
        "PGPORT": str(port),
        "PGDATABASE": "neondb",
        "PGUSER": env["PAPER_BOOTSTRAP_DB_USERNAME"],
        "PGPASSWORD": env["PAPER_BOOTSTRAP_DB_PASSWORD"],
        "PGSSLMODE": "require",
        "PGCONNECT_TIMEOUT": "10",
        "PGAPPNAME": "swing-engine-bootstrap-preflight",
    }
    sql = (
        "BEGIN READ ONLY; "
        "SELECT current_database() || '|' || "
        "COALESCE((SELECT ssl::text FROM pg_stat_ssl WHERE pid = pg_backend_pid()), 'f') || '|' || "
        "pg_database_size(current_database())::text || '|' || "
        "COALESCE((SELECT count(*) FROM pg_catalog.pg_class c "
        "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
        "WHERE n.nspname NOT IN ('pg_catalog', 'information_schema') "
        "AND n.nspname !~ '^pg_toast' AND c.relkind IN ('r', 'p', 'v', 'm', 'f', 'S') "
        "AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_depend d "
        "WHERE d.classid = 'pg_catalog.pg_class'::pg_catalog.regclass "
        "AND d.objid = c.oid AND d.deptype = 'e')), 0)::text; "
        "COMMIT;"
    )
    try:
        result = run(
            ["psql", "-X", "-qAt", "-v", "ON_ERROR_STOP=1", "-c", sql],
            env=psql_env, capture_output=True, text=True, timeout=20, check=False,
        )
    except FileNotFoundError:
        raise PreflightFailure("database_connection", "psql_unavailable") from None
    except subprocess.TimeoutExpired:
        raise PreflightFailure("database_connection", "connection_timeout") from None
    if result.returncode != 0:
        # Deliberately discard stderr; client errors may contain connection details.
        raise PreflightFailure("database_connection", "connection_or_authentication_failed")
    rows = [line.strip() for line in (result.stdout or "").splitlines() if line.strip()]
    if len(rows) != 1:
        raise PreflightFailure("database_verification", "database_or_tls_mismatch")
    parts = rows[0].split("|")
    if len(parts) != 4 or parts[0] != "neondb" or parts[1] != "true" or not parts[2].isdigit() or not parts[3].isdigit():
        raise PreflightFailure("database_verification", "database_or_tls_mismatch")
    if int(parts[3]) != 0:
        raise PreflightFailure("database_verification", "database_not_empty")
    return int(parts[2])


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check-connection", action="store_true")
    args = parser.parse_args(argv[1:])
    try:
        database_size = None
        if args.check_connection:
            database_size = check_read_only_connection(dict(os.environ))
        else:
            validate_environment(dict(os.environ))
        result = "Neon bootstrap preflight: PASS (endpoint, database=neondb, TLS=require; read-only)"
        if database_size is not None:
            result += f" database_size_bytes={database_size}"
        print(result)
        return 0
    except PreflightFailure as exc:
        print(f"Neon bootstrap preflight: FAIL stage={exc.stage} category={exc.category}")
        return 2


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
