#!/usr/bin/env python3
"""Fail-closed, read-only Neon bootstrap preflight and schema-resume guard.

The PostgreSQL client verifies the server certificate chain and hostname using
libpq verify-full. Credentials and raw provider errors are never logged.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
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
PROTOCOL = "SWING_ENGINE_BOOTSTRAP_V1"
SCHEMA_VERSION = "OPERATIONAL_SCHEMA_V1"
MARKER_TABLE = "swing_engine_bootstrap_state"
MARKER_PREFIX = f"{PROTOCOL}|{SCHEMA_VERSION}|"
MARKER_RE = re.compile(r"^SWING_ENGINE_BOOTSTRAP_V1\|OPERATIONAL_SCHEMA_V1\|[0-9a-f]{40}\|[0-9a-f]{64}$")


class PreflightFailure(Exception):
    def __init__(self, stage: str, category: str):
        super().__init__(f"{stage}:{category}")
        self.stage = stage
        self.category = category


def validate_environment(env: dict[str, str], *, require_market_secrets: bool = True):
    database_secrets = REQUIRED_SECRETS[:3]
    required = REQUIRED_SECRETS if require_market_secrets else database_secrets
    missing = [name for name in required if not env.get(name)]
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
    if query.get("sslmode", []) != ["verify-full"]:
        raise PreflightFailure("endpoint_validation", "sslmode_verify_full_required")
    try:
        port = parsed.port or 5432
    except ValueError:
        raise PreflightFailure("endpoint_validation", "invalid_port") from None
    return host, port


METADATA_SQL = r"""
WITH app_schemas AS (
  SELECT n.oid, n.nspname
  FROM pg_catalog.pg_namespace n
  WHERE n.nspname NOT IN ('pg_catalog', 'information_schema')
    AND n.nspname !~ '^pg_toast'
), app_relations AS (
  SELECT c.oid, n.nspname, c.relname, c.relkind
  FROM pg_catalog.pg_class c
  JOIN app_schemas n ON n.oid = c.relnamespace
  WHERE c.relkind IN ('r', 'p', 'v', 'm', 'f', 'S')
    AND NOT (n.nspname = 'public' AND c.relname = 'swing_engine_bootstrap_state')
    AND NOT EXISTS (
      SELECT 1 FROM pg_catalog.pg_depend d
      WHERE d.classid = 'pg_catalog.pg_class'::pg_catalog.regclass
        AND d.objid = c.oid AND d.deptype = 'e'
    )
), relation_json AS (
  SELECT COALESCE(jsonb_agg(
    jsonb_build_object(
      'schema', r.nspname,
      'name', r.relname,
      'kind', r.relkind,
      'columns', COALESCE((
        SELECT jsonb_agg(jsonb_build_object(
          'position', a.attnum,
          'name', a.attname,
          'type', pg_catalog.format_type(a.atttypid, a.atttypmod),
          'not_null', a.attnotnull,
          'default', pg_catalog.pg_get_expr(ad.adbin, ad.adrelid)
        ) ORDER BY a.attnum)
        FROM pg_catalog.pg_attribute a
        LEFT JOIN pg_catalog.pg_attrdef ad
          ON ad.adrelid = a.attrelid AND ad.adnum = a.attnum
        WHERE a.attrelid = r.oid AND a.attnum > 0 AND NOT a.attisdropped
      ), '[]'::jsonb),
      'constraints', COALESCE((
        SELECT jsonb_agg(jsonb_build_object(
          'type', c.contype,
          'definition', pg_catalog.pg_get_constraintdef(c.oid, true)
        ) ORDER BY c.contype, pg_catalog.pg_get_constraintdef(c.oid, true))
        FROM pg_catalog.pg_constraint c WHERE c.conrelid = r.oid
      ), '[]'::jsonb),
      'indexes', COALESCE((
        SELECT jsonb_agg(pg_catalog.pg_get_indexdef(i.indexrelid) ORDER BY pg_catalog.pg_get_indexdef(i.indexrelid))
        FROM pg_catalog.pg_index i WHERE i.indrelid = r.oid
      ), '[]'::jsonb),
      'view_definition', CASE WHEN r.relkind IN ('v', 'm')
        THEN pg_catalog.pg_get_viewdef(r.oid, true) ELSE NULL END,
      'sequence_definition', CASE WHEN r.relkind = 'S' THEN (
        SELECT jsonb_build_object('start', s.seqstart, 'increment', s.seqincrement,
          'minimum', s.seqmin, 'maximum', s.seqmax, 'cache', s.seqcache, 'cycle', s.seqcycle)
        FROM pg_catalog.pg_sequence s WHERE s.seqrelid = r.oid
      ) ELSE NULL END,
      'row_security', (SELECT c2.relrowsecurity FROM pg_catalog.pg_class c2 WHERE c2.oid = r.oid),
      'force_row_security', (SELECT c2.relforcerowsecurity FROM pg_catalog.pg_class c2 WHERE c2.oid = r.oid),
      'triggers', COALESCE((
        SELECT jsonb_agg(pg_catalog.pg_get_triggerdef(t.oid, true) ORDER BY pg_catalog.pg_get_triggerdef(t.oid, true))
        FROM pg_catalog.pg_trigger t WHERE t.tgrelid = r.oid AND NOT t.tgisinternal
      ), '[]'::jsonb)
    ) ORDER BY r.nspname, r.relname
  ), '[]'::jsonb) AS doc
  FROM app_relations r
), other_objects AS (
  SELECT COALESCE(jsonb_agg(obj ORDER BY obj->>'schema', obj->>'kind', obj->>'name'), '[]'::jsonb) AS doc
  FROM (
    SELECT jsonb_build_object(
      'schema', n.nspname, 'kind', 'routine', 'name', p.proname,
      'identity_arguments', pg_catalog.pg_get_function_identity_arguments(p.oid),
      'language', l.lanname, 'source', p.prosrc, 'binary', p.probin,
      'kind_code', p.prokind, 'security_definer', p.prosecdef,
      'config', p.proconfig
    ) AS obj
    FROM pg_catalog.pg_proc p
    JOIN app_schemas n ON n.oid = p.pronamespace
    JOIN pg_catalog.pg_language l ON l.oid = p.prolang
    WHERE NOT EXISTS (
      SELECT 1 FROM pg_catalog.pg_depend d
      WHERE d.classid = 'pg_catalog.pg_proc'::pg_catalog.regclass
        AND d.objid = p.oid AND d.deptype = 'e'
    )
    UNION ALL
    SELECT jsonb_build_object(
      'schema', n.nspname, 'kind', 'type', 'name', t.typname,
      'type_code', t.typtype, 'category', t.typcategory,
      'not_null', t.typnotnull, 'default', t.typdefault,
      'enum_values', COALESCE((
        SELECT jsonb_agg(e.enumlabel ORDER BY e.enumsortorder)
        FROM pg_catalog.pg_enum e WHERE e.enumtypid = t.oid
      ), '[]'::jsonb)
    ) AS obj
    FROM pg_catalog.pg_type t
    JOIN app_schemas n ON n.oid = t.typnamespace
    WHERE t.typtype <> 'c' AND t.typelem = 0
      AND NOT EXISTS (
        SELECT 1 FROM pg_catalog.pg_depend d
        WHERE d.classid = 'pg_catalog.pg_type'::pg_catalog.regclass
          AND d.objid = t.oid AND d.deptype = 'e'
      )
  ) custom_objects
)
SELECT jsonb_build_object(
  'database', current_database(),
  'server_tls', COALESCE((SELECT ssl FROM pg_catalog.pg_stat_ssl WHERE pid = pg_backend_pid()), false),
  'database_size', pg_catalog.pg_database_size(current_database()),
  'schemas', COALESCE((SELECT jsonb_agg(nspname ORDER BY nspname) FROM app_schemas), '[]'::jsonb),
  'relation_count', (SELECT count(*) FROM app_relations),
  'object_count', (SELECT count(*) FROM app_relations) + jsonb_array_length((SELECT doc FROM other_objects)),
  'schema_document', (SELECT doc FROM relation_json) || (SELECT doc FROM other_objects),
  'marker_exists', pg_catalog.to_regclass('public.swing_engine_bootstrap_state') IS NOT NULL,
  'marker_relation', (
    SELECT jsonb_build_object(
      'kind', c.relkind,
      'columns', COALESCE((
        SELECT jsonb_agg(jsonb_build_object(
          'position', a.attnum, 'name', a.attname,
          'type', pg_catalog.format_type(a.atttypid, a.atttypmod),
          'not_null', a.attnotnull,
          'default', pg_catalog.pg_get_expr(ad.adbin, ad.adrelid)
        ) ORDER BY a.attnum)
        FROM pg_catalog.pg_attribute a
        LEFT JOIN pg_catalog.pg_attrdef ad ON ad.adrelid = a.attrelid AND ad.adnum = a.attnum
        WHERE a.attrelid = c.oid AND a.attnum > 0 AND NOT a.attisdropped
      ), '[]'::jsonb),
      'constraints', COALESCE((
        SELECT jsonb_agg(jsonb_build_object(
          'type', con.contype, 'definition', pg_catalog.pg_get_constraintdef(con.oid, true)
        ) ORDER BY con.contype)
        FROM pg_catalog.pg_constraint con WHERE con.conrelid = c.oid
      ), '[]'::jsonb),
      'indexes', COALESCE((
        SELECT jsonb_agg(pg_catalog.pg_get_indexdef(i.indexrelid) ORDER BY pg_catalog.pg_get_indexdef(i.indexrelid))
        FROM pg_catalog.pg_index i WHERE i.indrelid = c.oid
      ), '[]'::jsonb),
      'triggers', COALESCE((
        SELECT jsonb_agg(pg_catalog.pg_get_triggerdef(t.oid, true) ORDER BY pg_catalog.pg_get_triggerdef(t.oid, true))
        FROM pg_catalog.pg_trigger t WHERE t.tgrelid = c.oid AND NOT t.tgisinternal
      ), '[]'::jsonb),
      'row_security', c.relrowsecurity,
      'force_row_security', c.relforcerowsecurity
    )
    FROM pg_catalog.pg_class c
    WHERE c.oid = pg_catalog.to_regclass('public.swing_engine_bootstrap_state')
  )
)::text;
"""


def _psql(env: dict[str, str], sql: str, *, run=subprocess.run, read_only=True, variables: dict[str, str] | None = None) -> str:
    host, port = validate_environment(env, require_market_secrets=False)
    psql_env = {
        **os.environ,
        "PGHOST": host,
        "PGPORT": str(port),
        "PGDATABASE": "neondb",
        "PGUSER": env["PAPER_BOOTSTRAP_DB_USERNAME"],
        "PGPASSWORD": env["PAPER_BOOTSTRAP_DB_PASSWORD"],
        "PGSSLMODE": "verify-full",
        "PGSSLROOTCERT": "/etc/ssl/certs/ca-certificates.crt",
        "PGCONNECT_TIMEOUT": "10",
        "PGAPPNAME": "swing-engine-bootstrap-preflight",
    }
    # Callers may supply SQL with or without a final terminator. COMMIT must
    # always be a separate statement, including for the checkpoint INSERT.
    statement = ("BEGIN READ ONLY; " if read_only else "BEGIN; ") + sql.rstrip().rstrip(";") + "; COMMIT;"
    try:
        command = ["psql", "-X", "-qAt", "-v", "ON_ERROR_STOP=1"]
        for name, value in (variables or {}).items():
            command.extend(["-v", f"{name}={value}"])
        command.extend(["-c", statement])
        result = run(
            command,
            env=psql_env, capture_output=True, text=True, timeout=30, check=False,
        )
    except FileNotFoundError:
        raise PreflightFailure("database_connection", "psql_unavailable") from None
    except subprocess.TimeoutExpired:
        raise PreflightFailure("database_connection", "connection_timeout") from None
    if result.returncode != 0:
        raise PreflightFailure("database_connection", "connection_or_query_failed")
    return (result.stdout or "").strip()


def _metadata(env: dict[str, str], run=subprocess.run) -> dict:
    output = _psql(env, METADATA_SQL, run=run)
    try:
        metadata = json.loads(output)
    except (TypeError, json.JSONDecodeError):
        raise PreflightFailure("database_verification", "invalid_metadata_response") from None
    # The successful libpq connection above used PGSSLMODE=verify-full and a
    # trusted root certificate, so client-to-Neon TLS and hostname validation
    # are mandatory. Neon may terminate TLS at its proxy; in that topology
    # pg_stat_ssl describes the proxy-to-Postgres hop and can legitimately be
    # false. Keep server_tls as diagnostic metadata, never as the TLS gate.
    if metadata.get("database") != "neondb":
        raise PreflightFailure("database_verification", "database_mismatch")
    if not isinstance(metadata.get("server_tls"), bool):
        raise PreflightFailure("database_verification", "invalid_server_tls_diagnostic")
    if not isinstance(metadata.get("database_size"), int) or metadata["database_size"] < 0:
        raise PreflightFailure("database_verification", "invalid_database_size")
    if not isinstance(metadata.get("relation_count"), int) or not isinstance(metadata.get("object_count"), int) or not isinstance(metadata.get("schema_document"), list):
        raise PreflightFailure("database_verification", "invalid_schema_metadata")
    return metadata


def _schema_fingerprint(metadata: dict) -> str:
    canonical = json.dumps(metadata["schema_document"], sort_keys=True, separators=(",", ":"))
    return hashlib.sha256(canonical.encode("utf-8")).hexdigest()


def _valid_marker_structure(metadata: dict) -> bool:
    marker = metadata.get("marker_relation") or {}
    expected_columns = [{
        "position": 1, "name": "state", "type": "text",
        "not_null": True, "default": None,
    }]
    constraints = marker.get("constraints") or []
    return (
        marker.get("kind") == "r"
        and marker.get("columns") == expected_columns
        and len(constraints) == 1
        and len(marker.get("indexes") or []) == 1
        and marker.get("triggers") == []
        and marker.get("row_security") is False
        and marker.get("force_row_security") is False
        and constraints[0].get("type") == "p"
        and constraints[0].get("definition") == "PRIMARY KEY (state)"
    )


def _marker_values(env: dict[str, str], run=subprocess.run) -> list[str]:
    output = _psql(
        env,
        "SELECT COALESCE(json_agg(state ORDER BY state)::text, '[]') FROM public.swing_engine_bootstrap_state;",
        run=run,
    )
    try:
        value = json.loads(output)
    except (TypeError, json.JSONDecodeError):
        raise PreflightFailure("resume_validation", "invalid_bootstrap_marker") from None
    if not isinstance(value, list) or any(not isinstance(item, str) for item in value):
        raise PreflightFailure("resume_validation", "invalid_bootstrap_marker")
    return value


def inspect_database(env: dict[str, str], run=subprocess.run) -> tuple[str, dict]:
    metadata = _metadata(env, run=run)
    if metadata.get("schemas") != ["public"]:
        raise PreflightFailure("schema_validation", "unknown_schema")
    if not metadata.get("marker_exists"):
        if metadata["object_count"] == 0:
            return "fresh", metadata
        raise PreflightFailure("schema_validation", "unmarked_existing_database")
    if not _valid_marker_structure(metadata):
        raise PreflightFailure("resume_validation", "incompatible_bootstrap_marker")
    values = _marker_values(env, run=run)
    if len(values) != 1 or not MARKER_RE.fullmatch(values[0]):
        raise PreflightFailure("resume_validation", "invalid_bootstrap_marker")
    marker_parts = values[0].split("|")
    expected = MARKER_PREFIX + marker_parts[2] + "|" + _schema_fingerprint(metadata)
    if values[0] != expected:
        raise PreflightFailure("resume_validation", "schema_fingerprint_mismatch")
    return "resume", metadata


def check_read_only_connection(env: dict[str, str], run=subprocess.run) -> tuple[str, int]:
    validate_environment(env)
    state, metadata = inspect_database(env, run=run)
    return state, metadata["database_size"]


def record_bootstrap_schema(env: dict[str, str], source_commit: str, run=subprocess.run) -> None:
    validate_environment(env, require_market_secrets=False)
    if not re.fullmatch(r"[0-9a-f]{40}", source_commit):
        raise PreflightFailure("schema_checkpoint", "invalid_source_commit")
    metadata = _metadata(env, run=run)
    if metadata.get("schemas") != ["public"] or metadata.get("marker_exists") or metadata["object_count"] == 0:
        raise PreflightFailure("schema_checkpoint", "schema_checkpoint_not_allowed")
    state = MARKER_PREFIX + source_commit + "|" + _schema_fingerprint(metadata)
    # psql does not interpolate variables in SQL supplied with -c. The
    # marker format is validated above and contains only a fixed ASCII
    # alphabet, so pass it as an SQL string literal instead of relying on
    # psql interpolation.
    state_literal = "'" + state.replace("'", "''") + "'"
    _psql(
        env,
        "CREATE TABLE public.swing_engine_bootstrap_state (state text NOT NULL PRIMARY KEY); "
        f"INSERT INTO public.swing_engine_bootstrap_state (state) VALUES ({state_literal})",
        run=run,
        read_only=False,
    )
    state, _ = inspect_database(env, run=run)
    if state != "resume":
        raise PreflightFailure("schema_checkpoint", "schema_checkpoint_verification_failed")


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check-connection", action="store_true")
    parser.add_argument("--github-output")
    parser.add_argument("--record-schema", action="store_true")
    parser.add_argument("--source-commit", default="")
    args = parser.parse_args(argv[1:])
    try:
        env = dict(os.environ)
        if args.record_schema:
            record_bootstrap_schema(env, args.source_commit)
            state = "resume"
            size = None
        elif args.check_connection:
            state, size = check_read_only_connection(env)
        else:
            validate_environment(env)
            state, size = "unverified", None
        if args.github_output and state in {"fresh", "resume"}:
            with open(args.github_output, "a", encoding="utf-8") as output:
                output.write(f"bootstrap_state={state}\n")
        detail = "schema checkpoint recorded" if args.record_schema else f"state={state}; read-only"
        result = f"Neon bootstrap preflight: PASS (database=neondb, TLS=verify-full, {detail})"
        if size is not None:
            result += f" database_size_bytes={size}"
        print(result)
        return 0
    except PreflightFailure as exc:
        print(f"Neon bootstrap preflight: FAIL stage={exc.stage} category={exc.category}")
        return 2


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
