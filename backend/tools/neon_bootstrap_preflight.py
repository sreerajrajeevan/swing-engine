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
    def __init__(self, stage: str, category: str, *, details: dict | None = None):
        super().__init__(f"{stage}:{category}")
        self.stage = stage
        self.category = category
        self.details = details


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
    AND n.nspname !~ '^pg_temp_'
    AND n.nspname !~ '^pg_toast_temp_'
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
          'identity', a.attidentity,
          'generated', a.attgenerated,
          'collation', CASE WHEN a.attcollation = 0 THEN NULL ELSE pg_catalog.format_type(a.atttypid, a.atttypmod) || ' COLLATE ' || a.attcollation::regcollation::text END,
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
          'definition', pg_catalog.pg_get_constraintdef(c.oid, true),
          'deferrable', c.condeferrable,
          'initially_deferred', c.condeferred,
          'validated', c.convalidated,
          'no_inherit', c.connoinherit
        ) ORDER BY c.contype, pg_catalog.pg_get_constraintdef(c.oid, true) COLLATE "C")
        FROM pg_catalog.pg_constraint c WHERE c.conrelid = r.oid
      ), '[]'::jsonb),
      'indexes', COALESCE((
        SELECT jsonb_agg(jsonb_build_object(
          'definition', pg_catalog.pg_get_indexdef(i.indexrelid),
          'unique', i.indisunique, 'primary', i.indisprimary,
          'valid', i.indisvalid, 'ready', i.indisready,
          'replica_identity', i.indisreplident
        ) ORDER BY pg_catalog.pg_get_indexdef(i.indexrelid) COLLATE "C")
        FROM pg_catalog.pg_index i WHERE i.indrelid = r.oid
      ), '[]'::jsonb),
      'view_definition', CASE WHEN r.relkind IN ('v', 'm')
        THEN pg_catalog.pg_get_viewdef(r.oid, true) ELSE NULL END,
      'relation_options', (SELECT c2.reloptions FROM pg_catalog.pg_class c2 WHERE c2.oid = r.oid),
      'is_partition', (SELECT c2.relispartition FROM pg_catalog.pg_class c2 WHERE c2.oid = r.oid),
      'partition_key', CASE WHEN r.relkind = 'p' THEN pg_catalog.pg_get_partkeydef(r.oid) ELSE NULL END,
      'partition_bound', CASE WHEN r.relkind = 'r' AND (SELECT c2.relispartition FROM pg_catalog.pg_class c2 WHERE c2.oid = r.oid) THEN (SELECT pg_catalog.pg_get_expr(c3.relpartbound, c3.oid) FROM pg_catalog.pg_class c3 WHERE c3.oid = r.oid) ELSE NULL END,
      'sequence_owner', CASE WHEN r.relkind = 'S' THEN (
        SELECT jsonb_build_object('relation', d.refobjid::regclass::text, 'column', a.attname, 'dependency', d.deptype)
        FROM pg_catalog.pg_depend d JOIN pg_catalog.pg_attribute a ON a.attrelid = d.refobjid AND a.attnum = d.refobjsubid
        WHERE d.classid = 'pg_catalog.pg_class'::pg_catalog.regclass AND d.objid = r.oid
          AND d.refclassid = 'pg_catalog.pg_class'::pg_catalog.regclass AND d.deptype IN ('a', 'i')
        LIMIT 1
      ) ELSE NULL END,
      'sequence_definition', CASE WHEN r.relkind = 'S' THEN (
        SELECT jsonb_build_object('start', s.seqstart, 'increment', s.seqincrement,
          'minimum', s.seqmin, 'maximum', s.seqmax, 'cache', s.seqcache, 'cycle', s.seqcycle)
        FROM pg_catalog.pg_sequence s WHERE s.seqrelid = r.oid
      ) ELSE NULL END,
      'inheritance', COALESCE((SELECT jsonb_agg(jsonb_build_object('parent', i.inhparent::regclass::text, 'sequence', i.inhseqno) ORDER BY i.inhseqno) FROM pg_catalog.pg_inherits i WHERE i.inhrelid = r.oid), '[]'::jsonb),
      'row_security', (SELECT c2.relrowsecurity FROM pg_catalog.pg_class c2 WHERE c2.oid = r.oid),
      'force_row_security', (SELECT c2.relforcerowsecurity FROM pg_catalog.pg_class c2 WHERE c2.oid = r.oid),
      'triggers', COALESCE((
        SELECT jsonb_agg(jsonb_build_object('definition', pg_catalog.pg_get_triggerdef(t.oid, true), 'enabled', t.tgenabled) ORDER BY pg_catalog.pg_get_triggerdef(t.oid, true) COLLATE "C")
        FROM pg_catalog.pg_trigger t WHERE t.tgrelid = r.oid AND NOT t.tgisinternal
      ), '[]'::jsonb),
      'policies', COALESCE((
        SELECT jsonb_agg(jsonb_build_object(
          'name', p.polname, 'command', p.polcmd, 'permissive', p.polpermissive,
          'roles', (SELECT jsonb_agg(CASE WHEN role_oid = 0 THEN 'PUBLIC' ELSE (SELECT rolname FROM pg_catalog.pg_roles WHERE oid = role_oid) END ORDER BY role_oid) FROM unnest(p.polroles) AS role_table(role_oid)),
          'using', pg_catalog.pg_get_expr(p.polqual, p.polrelid),
          'with_check', pg_catalog.pg_get_expr(p.polwithcheck, p.polrelid)
        ) ORDER BY p.polname COLLATE "C")
        FROM pg_catalog.pg_policy p WHERE p.polrelid = r.oid
      ), '[]'::jsonb),
      'rules', COALESCE((
        SELECT jsonb_agg(jsonb_build_object('name', rw.rulename, 'definition', pg_catalog.pg_get_ruledef(rw.oid, true)) ORDER BY rw.rulename COLLATE "C")
        FROM pg_catalog.pg_rewrite rw WHERE rw.ev_class = r.oid AND rw.rulename <> '_RETURN'
      ), '[]'::jsonb)
    ) ORDER BY r.nspname COLLATE "C", r.relname COLLATE "C"
  ), '[]'::jsonb) AS doc
  FROM app_relations r
), other_objects AS (
  SELECT COALESCE(jsonb_agg(obj ORDER BY (obj->>'schema') COLLATE "C", (obj->>'kind') COLLATE "C", (obj->>'name') COLLATE "C"), '[]'::jsonb) AS doc
  FROM (
    SELECT jsonb_build_object(
      'schema', n.nspname, 'kind', 'routine', 'name', p.proname,
      'identity_arguments', pg_catalog.pg_get_function_identity_arguments(p.oid),
      'arguments', pg_catalog.pg_get_function_arguments(p.oid),
      'result', pg_catalog.pg_get_function_result(p.oid),
      'language', l.lanname, 'source', p.prosrc, 'binary', p.probin,
      'kind_code', p.prokind, 'security_definer', p.prosecdef,
      'return_type', pg_catalog.format_type(p.prorettype, NULL),
      'volatility', p.provolatile, 'strict', p.proisstrict,
      'leakproof', p.proleakproof, 'parallel', p.proparallel,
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
      'constraints', COALESCE((SELECT jsonb_agg(jsonb_build_object('name', con.conname, 'definition', pg_catalog.pg_get_constraintdef(con.oid, true)) ORDER BY con.conname COLLATE "C") FROM pg_catalog.pg_constraint con WHERE con.contypid = t.oid), '[]'::jsonb),
      'element_type', CASE WHEN t.typelem = 0 THEN NULL ELSE pg_catalog.format_type(t.typelem, NULL) END,
      'base_type', CASE WHEN t.typbasetype = 0 THEN NULL ELSE pg_catalog.format_type(t.typbasetype, t.typtypmod) END,
      'relation', CASE WHEN t.typrelid = 0 THEN NULL ELSE t.typrelid::regclass::text END,
      'not_null', t.typnotnull, 'default', t.typdefault,
      'constraints', COALESCE((SELECT jsonb_agg(jsonb_build_object('name', con.conname, 'definition', pg_catalog.pg_get_constraintdef(con.oid, true)) ORDER BY con.conname COLLATE "C") FROM pg_catalog.pg_constraint con WHERE con.contypid = t.oid), '[]'::jsonb),
      'enum_values', COALESCE((
        SELECT jsonb_agg(e.enumlabel ORDER BY e.enumsortorder)
        FROM pg_catalog.pg_enum e WHERE e.enumtypid = t.oid
      ), '[]'::jsonb)
    ) AS obj
    FROM pg_catalog.pg_type t
    JOIN app_schemas n ON n.oid = t.typnamespace
    WHERE t.typtype <> 'p'
      -- The checkpoint table creates both an implicit composite row type and
      -- its array type. Neither is an independent application object; exclude
      -- only these generated types so the pre-marker fingerprint remains stable.
      AND NOT (
        n.nspname = 'public'
        AND pg_catalog.to_regclass('public.swing_engine_bootstrap_state') IS NOT NULL
        AND (
          t.oid = (
            SELECT c.reltype FROM pg_catalog.pg_class c
            WHERE c.oid = pg_catalog.to_regclass('public.swing_engine_bootstrap_state')
          )
          OR t.typelem = (
            SELECT c.reltype FROM pg_catalog.pg_class c
            WHERE c.oid = pg_catalog.to_regclass('public.swing_engine_bootstrap_state')
          )
        )
      )
      AND NOT EXISTS (
        SELECT 1 FROM pg_catalog.pg_depend d
        WHERE d.classid = 'pg_catalog.pg_type'::pg_catalog.regclass
          AND d.objid = t.oid AND d.deptype = 'e'
      )
    UNION ALL
    SELECT jsonb_build_object(
      'schema', n.nspname, 'kind', 'operator', 'name', o.oprname,
      'left_type', pg_catalog.format_type(o.oprleft, NULL),
      'right_type', pg_catalog.format_type(o.oprright, NULL),
      'result_type', pg_catalog.format_type(o.oprresult, NULL),
      'procedure', o.oprcode::regprocedure::text,
      'commutator', o.oprcom::regoperator::text,
      'negator', o.oprnegate::regoperator::text,
      'restriction', o.oprrest::regprocedure::text,
      'join', o.oprjoin::regprocedure::text
    ) AS obj
    FROM pg_catalog.pg_operator o JOIN app_schemas n ON n.oid = o.oprnamespace
    WHERE NOT EXISTS (
      SELECT 1 FROM pg_catalog.pg_depend d
      WHERE d.classid = 'pg_catalog.pg_operator'::pg_catalog.regclass AND d.objid = o.oid AND d.deptype = 'e'
    )
    UNION ALL
    SELECT jsonb_build_object(
      'schema', n.nspname, 'kind', 'collation', 'name', c.collname,
      'provider', c.collprovider, 'deterministic', c.collisdeterministic,
      'encoding', c.collencoding, 'locale', c.collcollate, 'ctype', c.collctype
    ) AS obj
    FROM pg_catalog.pg_collation c JOIN app_schemas n ON n.oid = c.collnamespace
    WHERE NOT EXISTS (
      SELECT 1 FROM pg_catalog.pg_depend d
      WHERE d.classid = 'pg_catalog.pg_collation'::pg_catalog.regclass AND d.objid = c.oid AND d.deptype = 'e'
    )
    UNION ALL
    SELECT jsonb_build_object(
      'schema', n.nspname, 'kind', 'conversion', 'name', c.conname,
      'source_encoding', c.conforencoding, 'destination_encoding', c.contoencoding,
      'function', c.conproc::regprocedure::text, 'default', c.condefault
    ) AS obj
    FROM pg_catalog.pg_conversion c JOIN app_schemas n ON n.oid = c.connamespace
    WHERE NOT EXISTS (
      SELECT 1 FROM pg_catalog.pg_depend d
      WHERE d.classid = 'pg_catalog.pg_conversion'::pg_catalog.regclass AND d.objid = c.oid AND d.deptype = 'e'
    )
    UNION ALL
    SELECT jsonb_build_object(
      'schema', n.nspname, 'kind', 'extended_statistics', 'name', st.stxname,
      'definition', pg_catalog.pg_get_statisticsobjdef(st.oid)
    ) AS obj
    FROM pg_catalog.pg_statistic_ext st JOIN app_schemas n ON n.oid = st.stxnamespace
    WHERE NOT EXISTS (
      SELECT 1 FROM pg_catalog.pg_depend d
      WHERE d.classid = 'pg_catalog.pg_statistic_ext'::pg_catalog.regclass AND d.objid = st.oid AND d.deptype = 'e'
    )
  ) custom_objects
)
SELECT jsonb_build_object(
  'database', current_database(),
  'server_version_num', current_setting('server_version_num')::integer,
  'server_tls', COALESCE((SELECT ssl FROM pg_catalog.pg_stat_ssl WHERE pid = pg_backend_pid()), false),
  'database_size', pg_catalog.pg_database_size(current_database()),
  'schemas', COALESCE((SELECT jsonb_agg(nspname ORDER BY nspname COLLATE "C") FROM app_schemas), '[]'::jsonb),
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
        SELECT jsonb_agg(pg_catalog.pg_get_indexdef(i.indexrelid) ORDER BY pg_catalog.pg_get_indexdef(i.indexrelid) COLLATE "C")
        FROM pg_catalog.pg_index i WHERE i.indrelid = c.oid
      ), '[]'::jsonb),
      'triggers', COALESCE((
        SELECT jsonb_agg(pg_catalog.pg_get_triggerdef(t.oid, true) ORDER BY pg_catalog.pg_get_triggerdef(t.oid, true) COLLATE "C")
        FROM pg_catalog.pg_trigger t WHERE t.tgrelid = c.oid AND NOT t.tgisinternal
      ), '[]'::jsonb),
      'row_security', c.relrowsecurity,
      'force_row_security', c.relforcerowsecurity
    )
    FROM pg_catalog.pg_class c
    WHERE c.oid = pg_catalog.to_regclass('public.swing_engine_bootstrap_state')
  ),
  'database_objects', jsonb_build_object(
    'extensions', COALESCE((
      SELECT jsonb_agg(jsonb_build_object('name', e.extname, 'version', e.extversion, 'schema', n.nspname) ORDER BY e.extname COLLATE "C")
      FROM pg_catalog.pg_extension e JOIN pg_catalog.pg_namespace n ON n.oid = e.extnamespace
    ), '[]'::jsonb),
    'event_triggers', COALESCE((
      SELECT jsonb_agg(jsonb_build_object('name', e.evtname, 'event', e.evtevent, 'enabled', e.evtenabled,
        'function', e.evtfoid::regprocedure::text) ORDER BY e.evtname COLLATE "C")
      FROM pg_catalog.pg_event_trigger e
    ), '[]'::jsonb),
    'publications', COALESCE((
      SELECT jsonb_agg(jsonb_build_object('name', p.pubname, 'all_tables', p.puballtables,
        'insert', p.pubinsert, 'update', p.pubupdate, 'delete', p.pubdelete, 'truncate', p.pubtruncate)
        ORDER BY p.pubname COLLATE "C")
      FROM pg_catalog.pg_publication p
    ), '[]'::jsonb),
    'foreign_data_wrappers', COALESCE((
      SELECT jsonb_agg(jsonb_build_object('name', f.fdwname, 'handler', f.fdwhandler::regproc::text,
        'validator', f.fdwvalidator::regproc::text) ORDER BY f.fdwname COLLATE "C")
      FROM pg_catalog.pg_foreign_data_wrapper f
    ), '[]'::jsonb),
    'foreign_servers', COALESCE((
      SELECT jsonb_agg(jsonb_build_object('name', f.srvname, 'wrapper', w.fdwname,
        'type', f.srvtype, 'version', f.srvversion) ORDER BY f.srvname COLLATE "C")
      FROM pg_catalog.pg_foreign_server f JOIN pg_catalog.pg_foreign_data_wrapper w ON w.oid = f.srvfdw
    ), '[]'::jsonb),
    'large_object_count', (SELECT count(*) FROM pg_catalog.pg_largeobject_metadata)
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


def _parse_metadata(output: str, expected_database: str) -> dict:
    try:
        metadata = json.loads(output)
    except (TypeError, json.JSONDecodeError):
        raise PreflightFailure("database_verification", "invalid_metadata_response") from None
    if metadata.get("database") != expected_database:
        raise PreflightFailure("database_verification", "database_mismatch")
    if not isinstance(metadata.get("database_objects"), dict):
        raise PreflightFailure("database_verification", "invalid_database_object_metadata")
    if not isinstance(metadata.get("server_tls"), bool):
        raise PreflightFailure("database_verification", "invalid_server_tls_diagnostic")
    if not isinstance(metadata.get("database_size"), int) or metadata["database_size"] < 0:
        raise PreflightFailure("database_verification", "invalid_database_size")
    if not isinstance(metadata.get("server_version_num"), int) or metadata["server_version_num"] < 10000:
        raise PreflightFailure("database_verification", "invalid_server_version")
    if (not isinstance(metadata.get("relation_count"), int)
            or not isinstance(metadata.get("object_count"), int)
            or not isinstance(metadata.get("schema_document"), list)):
        raise PreflightFailure("database_verification", "invalid_schema_metadata")
    return metadata


def _metadata(env: dict[str, str], run=subprocess.run) -> dict:
    # The successful libpq connection uses PGSSLMODE=verify-full and a trusted
    # root, so client-to-Neon TLS and hostname validation are mandatory.
    # pg_stat_ssl can be false behind Neon's TLS-terminating proxy.
    return _parse_metadata(_psql(env, METADATA_SQL, run=run), "neondb")


def _reference_psql(sql: str, env: dict[str, str], *, run=subprocess.run, read_only=True) -> str:
    host = env.get("SWING_REFERENCE_DB_HOST", "127.0.0.1").strip().lower()
    database = env.get("SWING_REFERENCE_DB_NAME", "swing_reference")
    if host not in {"127.0.0.1", "localhost", "::1"} or database != "swing_reference":
        raise PreflightFailure("reference_database", "reference_target_must_be_local_ephemeral")
    username = env.get("SWING_REFERENCE_DB_USERNAME", "")
    password = env.get("SWING_REFERENCE_DB_PASSWORD", "")
    if not username or not password:
        raise PreflightFailure("reference_database", "missing_local_reference_credentials")
    reference_env = {
        **os.environ, "PGHOST": host, "PGPORT": "5432", "PGDATABASE": database,
        "PGUSER": username, "PGPASSWORD": password, "PGSSLMODE": "disable",
        "PGCONNECT_TIMEOUT": "10", "PGAPPNAME": "swing-engine-local-schema-reference",
    }
    statement = ("BEGIN READ ONLY; " if read_only else "BEGIN; ") + sql.rstrip().rstrip(";") + "; COMMIT;"
    try:
        result = run(
            ["psql", "-X", "-qAt", "-v", "ON_ERROR_STOP=1", "-c", statement],
            env=reference_env, capture_output=True, text=True, timeout=30, check=False,
        )
    except FileNotFoundError:
        raise PreflightFailure("reference_database", "psql_unavailable") from None
    except subprocess.TimeoutExpired:
        raise PreflightFailure("reference_database", "connection_timeout") from None
    if result.returncode != 0:
        raise PreflightFailure("reference_database", "connection_or_query_failed")
    return (result.stdout or "").strip()


def _local_metadata(env: dict[str, str], run=subprocess.run) -> dict:
    return _parse_metadata(_reference_psql(METADATA_SQL, env, run=run), "swing_reference")


def _quote_identifier(value: str) -> str:
    return '"' + value.replace('"', '""') + '"'


def _data_relations(schema_document: list[dict]) -> list[dict]:
    relations = []
    for relation in schema_document:
        kind = relation.get("kind")
        if kind == "f":
            raise PreflightFailure("schema_validation", "foreign_table_not_supported")
        if kind in {"r", "p", "m"}:
            relations.append(relation)
    return relations


def _table_row_counts(env: dict[str, str], schema_document: list[dict], *, run=subprocess.run, local=False) -> dict[str, int]:
    counts = {}
    for relation in _data_relations(schema_document):
        qualified = f"{_quote_identifier(relation['schema'])}.{_quote_identifier(relation['name'])}"
        sql = f"SET row_security = off; SELECT count(*) FROM {qualified}"
        output = _reference_psql(sql, env, run=run) if local else _psql(env, sql, run=run)
        try:
            count = int(output)
        except (TypeError, ValueError):
            raise PreflightFailure("database_verification", "invalid_table_row_count") from None
        if count < 0:
            raise PreflightFailure("database_verification", "invalid_table_row_count")
        counts[f"{relation['schema']}.{relation['name']}"] = count
    return counts


def _sequence_states(env: dict[str, str], schema_document: list[dict], *, run=subprocess.run, local=False) -> dict:
    states = {}
    for relation in schema_document:
        if relation.get("kind") != "S":
            continue
        qualified = f"{_quote_identifier(relation['schema'])}.{_quote_identifier(relation['name'])}"
        sql = f"SELECT json_build_object('last_value', last_value, 'is_called', is_called)::text FROM {qualified}"
        output = _reference_psql(sql, env, run=run) if local else _psql(env, sql, run=run)
        try:
            state = json.loads(output)
            state["start"] = relation["sequence_definition"]["start"]
            if not isinstance(state.get("last_value"), int) or not isinstance(state.get("is_called"), bool):
                raise ValueError
        except (KeyError, TypeError, ValueError, json.JSONDecodeError):
            raise PreflightFailure("database_verification", "invalid_sequence_state") from None
        states[f"{relation['schema']}.{relation['name']}"] = state
    return states


def _require_pristine_sequences(states: dict) -> None:
    if any(item["is_called"] or item["last_value"] != item["start"] for item in states.values()):
        raise PreflightFailure("schema_recovery", "sequence_state_not_pristine")


REFERENCE_FORMAT = "SWING_ENGINE_GENERATED_SCHEMA_V1"


def _validate_reference(reference: dict, source_commit: str) -> None:
    if not re.fullmatch(r"[0-9a-f]{40}", source_commit):
        raise PreflightFailure("schema_recovery", "invalid_source_commit")
    if reference.get("format") != REFERENCE_FORMAT:
        raise PreflightFailure("schema_recovery", "unsupported_reference_format")
    if reference.get("source_commit") != source_commit:
        raise PreflightFailure("schema_recovery", "reference_code_version_mismatch")
    if reference.get("database") != "swing_reference":
        raise PreflightFailure("schema_recovery", "invalid_reference_database")
    document = reference.get("schema_document")
    if not isinstance(document, list) or not document:
        raise PreflightFailure("schema_recovery", "invalid_reference_schema")
    fingerprint = reference.get("schema_fingerprint", "")
    if not re.fullmatch(r"[0-9a-f]{64}", fingerprint):
        raise PreflightFailure("schema_recovery", "invalid_reference_fingerprint")
    canonical = json.dumps(document, sort_keys=True, separators=(",", ":"))
    if hashlib.sha256(canonical.encode("utf-8")).hexdigest() != fingerprint:
        raise PreflightFailure("schema_recovery", "reference_fingerprint_mismatch")
    relation_kinds = {"r", "p", "v", "m", "f", "S"}
    expected_relation_count = sum(1 for item in document if item.get("kind") in relation_kinds)
    if reference.get("object_count") != len(document) or reference.get("relation_count") != expected_relation_count:
        raise PreflightFailure("schema_recovery", "reference_object_counts_mismatch")
    if reference.get("schemas") != ["public"]:
        raise PreflightFailure("schema_recovery", "reference_contains_unexpected_schema")
    if not isinstance(reference.get("sequence_states"), dict):
        raise PreflightFailure("schema_recovery", "invalid_reference_sequence_state")
    expected_sequences = {f"{item['schema']}.{item['name']}" for item in document if item.get("kind") == "S"}
    if set(reference["sequence_states"]) != expected_sequences:
        raise PreflightFailure("schema_recovery", "reference_sequence_inventory_mismatch")
    _require_pristine_sequences(reference["sequence_states"])
    if not isinstance(reference.get("database_objects"), dict):
        raise PreflightFailure("schema_recovery", "invalid_reference_database_objects")
    if reference["database_objects"].get("large_object_count") != 0:
        raise PreflightFailure("schema_recovery", "reference_contains_large_objects")
    if not isinstance(reference.get("server_version_num"), int):
        raise PreflightFailure("schema_recovery", "invalid_reference_server_version")
    if reference.get("empty_table_count") != len(_data_relations(document)):
        raise PreflightFailure("schema_recovery", "reference_not_verified_empty")


def capture_reference_schema(output_path: str, source_commit: str, env: dict[str, str] | None = None, run=subprocess.run) -> dict:
    env = dict(os.environ if env is None else env)
    if not re.fullmatch(r"[0-9a-f]{40}", source_commit):
        raise PreflightFailure("schema_recovery", "invalid_source_commit")
    metadata = _local_metadata(env, run=run)
    if metadata.get("schemas") != ["public"] or metadata.get("marker_exists") or metadata.get("object_count", 0) == 0:
        raise PreflightFailure("schema_recovery", "reference_schema_not_generated")
    counts = _table_row_counts(env, metadata["schema_document"], run=run, local=True)
    sequences = _sequence_states(env, metadata["schema_document"], run=run, local=True)
    _require_pristine_sequences(sequences)
    if any(counts.values()):
        raise PreflightFailure("schema_recovery", "reference_database_not_empty")
    document = metadata["schema_document"]
    canonical = json.dumps(document, sort_keys=True, separators=(",", ":"))
    reference = {
        "format": REFERENCE_FORMAT, "source_commit": source_commit,
        "database": "swing_reference", "server_version_num": metadata.get("server_version_num"),
        "database_objects": metadata["database_objects"],
        "sequence_states": sequences,
        "schemas": metadata["schemas"], "object_count": metadata["object_count"],
        "relation_count": metadata["relation_count"], "schema_document": document,
        "schema_fingerprint": hashlib.sha256(canonical.encode("utf-8")).hexdigest(),
        "empty_table_count": len(counts),
    }
    _validate_reference(reference, source_commit)
    with open(output_path, "w", encoding="utf-8") as output:
        json.dump(reference, output, sort_keys=True, indent=2)
        output.write("\n")
    return reference


def load_reference(path: str, source_commit: str) -> dict:
    try:
        with open(path, "r", encoding="utf-8") as source:
            reference = json.load(source)
    except (OSError, json.JSONDecodeError):
        raise PreflightFailure("schema_recovery", "invalid_reference_file") from None
    _validate_reference(reference, source_commit)
    return reference


def _safe_schema_identifier(value: object) -> str:
    text = str(value)
    return text if re.fullmatch(r"[A-Za-z_][A-Za-z0-9_.$-]{0,127}", text) else "<nonstandard_identifier>"


def _schema_object_key(item: dict) -> tuple:
    return (
        item.get("schema", ""), item.get("kind", ""), item.get("name", ""),
        item.get("identity_arguments", ""),
    )


def _schema_field_paths(expected: object, actual: object, prefix: str, *, limit: int = 100) -> list[str]:
    """Return metadata paths only; never include SQL definitions or field values."""
    if expected == actual:
        return []
    if isinstance(expected, dict) and isinstance(actual, dict):
        paths: list[str] = []
        for key in sorted(set(expected) | set(actual)):
            child = f"{prefix}.{key}" if prefix else str(key)
            if key not in expected or key not in actual:
                paths.append(child)
            else:
                paths.extend(_schema_field_paths(expected[key], actual[key], child, limit=limit-len(paths)))
            if len(paths) >= limit:
                return paths[:limit]
        return paths
    if isinstance(expected, list) and isinstance(actual, list):
        if all(isinstance(item, dict) and "name" in item for item in expected + actual):
            left = {str(item["name"]): item for item in expected}
            right = {str(item["name"]): item for item in actual}
            paths: list[str] = []
            for name in sorted(set(left) | set(right)):
                child = f"{prefix}[{_safe_schema_identifier(name)}]"
                if name not in left or name not in right:
                    paths.append(child)
                else:
                    paths.extend(_schema_field_paths(left[name], right[name], child, limit=limit-len(paths)))
                if len(paths) >= limit:
                    return paths[:limit]
            return paths
    return [prefix or "<root>"]


def _index_manifest(items: object) -> list[dict]:
    if not isinstance(items, list):
        return []
    result = []
    for item in items:
        if not isinstance(item, dict):
            continue
        definition = item.get("definition", "")
        match = re.search(r'\bINDEX\s+(?:CONCURRENTLY\s+)?(?P<name>"[^"]+"|[^\s]+)\s+ON\b', str(definition), re.IGNORECASE)
        raw_name = match.group("name") if match else "<unparsed_index>"
        if raw_name.startswith('"') and raw_name.endswith('"'):
            raw_name = raw_name[1:-1].replace('""', '"')
        result.append({
            "name": _safe_schema_identifier(raw_name),
            "definition_sha256": hashlib.sha256(str(definition).encode("utf-8")).hexdigest(),
            "unique": item.get("unique"),
            "primary": item.get("primary"),
            "valid": item.get("valid"),
            "ready": item.get("ready"),
            "replica_identity": item.get("replica_identity"),
        })
    return sorted(result, key=lambda item: (item["name"], item["definition_sha256"]))


def schema_diff_summary(reference: dict, metadata: dict, *, max_items: int = 50) -> dict:
    """Produce bounded schema differences without values, SQL, row data, or credentials."""
    expected_items = reference.get("schema_document", [])
    actual_items = metadata.get("schema_document", [])
    expected = {_schema_object_key(item): item for item in expected_items}
    actual = {_schema_object_key(item): item for item in actual_items}
    missing_keys = sorted(set(expected) - set(actual))
    unexpected_keys = sorted(set(actual) - set(expected))
    changed = []
    for key in sorted(set(expected) & set(actual)):
        fields = _schema_field_paths(expected[key], actual[key], "")
        if fields:
            schema, kind, name, signature = key
            object_name = f"{_safe_schema_identifier(schema)}.{_safe_schema_identifier(name)}"
            if signature:
                object_name += "(overload)"
            detail = {"object": object_name, "kind": _safe_schema_identifier(kind), "fields": fields[:20]}
            if "indexes" in fields:
                detail["expected_indexes"] = _index_manifest(expected[key].get("indexes"))
                detail["actual_indexes"] = _index_manifest(actual[key].get("indexes"))
            changed.append(detail)
    db_fields = _schema_field_paths(
        reference.get("database_objects", {}), metadata.get("database_objects", {}),
        "database_objects", limit=100,
    )
    def label(key: tuple) -> str:
        schema, kind, name, signature = key
        result = f"{_safe_schema_identifier(schema)}.{_safe_schema_identifier(name)}"
        if signature:
            result += "(overload)"
        return result
    return {
        "missing_object_count": len(missing_keys),
        "missing_objects": [label(key) for key in missing_keys[:max_items]],
        "unexpected_object_count": len(unexpected_keys),
        "unexpected_objects": [label(key) for key in unexpected_keys[:max_items]],
        "changed_object_count": len(changed),
        "changed_objects": changed[:max_items],
        "changed_database_metadata_paths": db_fields[:max_items],
        "truncated": (
            len(missing_keys) > max_items or len(unexpected_keys) > max_items
            or len(changed) > max_items or len(db_fields) > max_items
        ),
    }


def audit_recovery_schema(env: dict[str, str], reference: dict, source_commit: str, run=subprocess.run) -> dict:
    validate_environment(env, require_market_secrets=False)
    _validate_reference(reference, source_commit)
    metadata = _metadata(env, run=run)
    if metadata.get("schemas") != ["public"]:
        raise PreflightFailure("schema_recovery", "unexpected_schema")
    if metadata.get("marker_exists"):
        raise PreflightFailure("schema_recovery", "marker_already_exists")
    if metadata.get("object_count", 0) == 0:
        raise PreflightFailure("schema_recovery", "empty_or_incomplete_schema")
    if metadata.get("server_version_num", 0) // 10000 != reference["server_version_num"] // 10000:
        raise PreflightFailure("schema_recovery", "reference_server_version_mismatch")
    if (metadata["schema_document"] != reference["schema_document"]
            or metadata["database_objects"] != reference["database_objects"]
            or _schema_fingerprint(metadata) != reference["schema_fingerprint"]):
        raise PreflightFailure(
            "schema_recovery", "schema_mismatch",
            details=schema_diff_summary(reference, metadata),
        )
    counts = _table_row_counts(env, metadata["schema_document"], run=run)
    sequences = _sequence_states(env, metadata["schema_document"], run=run)
    if sequences != reference["sequence_states"]:
        raise PreflightFailure("schema_recovery", "sequence_state_mismatch")
    _require_pristine_sequences(sequences)
    if any(counts.values()):
        raise PreflightFailure("schema_recovery", "existing_records")
    return {
        "relation_count": metadata["relation_count"], "object_count": metadata["object_count"],
        "table_count": len(counts), "schema_fingerprint": reference["schema_fingerprint"], "empty": True,
    }


def _sql_literal(value: str) -> str:
    return "'" + value.replace("'", "''") + "'"


def _dollar_tag(prefix: str, content: str) -> str:
    digest = hashlib.sha256(content.encode("utf-8")).hexdigest()
    counter = 0
    while True:
        tag = "$" + prefix + "_" + digest[:12] + "_" + str(counter) + "$"
        if tag not in content:
            return tag
        counter += 1


def _recovery_transaction_sql(reference: dict, source_commit: str) -> str:
    document = json.dumps(reference["schema_document"], sort_keys=True, separators=(",", ":"))
    document_tag = _dollar_tag("expected_schema", document)
    locks = [
        f"{_quote_identifier(item['schema'])}.{_quote_identifier(item['name'])}"
        for item in _data_relations(reference["schema_document"])
    ]
    if not locks:
        raise PreflightFailure("schema_recovery", "reference_has_no_data_tables")
    lock_statement = "SET LOCAL row_security = off; LOCK TABLE " + ", ".join(locks) + " IN SHARE MODE;"
    metadata_query = METADATA_SQL.strip().rstrip(";")
    database_objects = json.dumps(reference["database_objects"], sort_keys=True, separators=(",", ":"))
    database_objects_tag = _dollar_tag("expected_database_objects", database_objects)
    metadata_tag = _dollar_tag("metadata_query", metadata_query + document + database_objects)
    guard_body = f"""
DO EXPECTED_GUARD_TAG
DECLARE
  observed_text text;
  observed jsonb;
  expected_document jsonb := EXPECTED_DOCUMENT_TAG::jsonb;
  expected_database_objects jsonb := EXPECTED_DATABASE_OBJECTS_TAG::jsonb;
  relation jsonb;
  has_records boolean;
  seq_state record;
BEGIN
  EXECUTE METADATA_QUERY_TAGMETADATA_QUERY_TAG INTO observed_text;
  observed := observed_text::jsonb;
  IF observed->>'database' IS DISTINCT FROM 'neondb'
     OR observed->'schemas' IS DISTINCT FROM '["public"]'::jsonb
     OR observed->'marker_exists' IS DISTINCT FROM 'false'::jsonb
     OR (observed->>'object_count')::integer <= 0
     OR (observed->>'server_version_num')::integer / 10000 <> EXPECTED_SERVER_MAJOR
     OR observed->'schema_document' IS DISTINCT FROM expected_document
     OR observed->'database_objects' IS DISTINCT FROM expected_database_objects THEN
    RAISE EXCEPTION 'RECOVERY_SCHEMA_CHANGED';
  END IF;
  FOR relation IN SELECT value FROM jsonb_array_elements(observed->'schema_document')
                  WHERE value->>'kind' = 'S' LOOP
    EXECUTE format('SELECT last_value, is_called FROM %I.%I', relation->>'schema', relation->>'name') INTO seq_state;
    IF seq_state.is_called OR seq_state.last_value <> (relation->'sequence_definition'->>'start')::bigint THEN
      RAISE EXCEPTION 'RECOVERY_SEQUENCE_STATE_CHANGED';
    END IF;
  END LOOP;
  FOR relation IN SELECT value FROM jsonb_array_elements(observed->'schema_document')
                  WHERE value->>'kind' IN ('r', 'p', 'm') LOOP
    EXECUTE format('SELECT EXISTS (SELECT 1 FROM %I.%I)', relation->>'schema', relation->>'name')
      INTO has_records;
    IF has_records THEN
      RAISE EXCEPTION 'RECOVERY_RECORDS_FOUND';
    END IF;
  END LOOP;
  IF EXISTS (SELECT 1 FROM jsonb_array_elements(observed->'schema_document') x
             WHERE x->>'kind' = 'f') THEN
    RAISE EXCEPTION 'RECOVERY_FOREIGN_TABLE_UNSUPPORTED';
  END IF;
END
EXPECTED_GUARD_TAG;
"""
    guard = guard_body.replace("EXPECTED_GUARD_TAG", _dollar_tag("recovery_guard", guard_body))
    guard = guard.replace("EXPECTED_DOCUMENT_TAG", document_tag + document + document_tag)
    guard = guard.replace("EXPECTED_DATABASE_OBJECTS_TAG", database_objects_tag + database_objects + database_objects_tag)
    guard = guard.replace("METADATA_QUERY_TAG", metadata_tag)
    guard = guard.replace(metadata_tag + metadata_tag, metadata_tag + metadata_query + metadata_tag, 1)
    guard = guard.replace("EXPECTED_SERVER_MAJOR", str(reference["server_version_num"] // 10000))
    state = MARKER_PREFIX + source_commit + "|" + reference["schema_fingerprint"]
    return chr(10).join([
        lock_statement,
        guard,
        "CREATE TABLE public.swing_engine_bootstrap_state (state text NOT NULL PRIMARY KEY);",
        "INSERT INTO public.swing_engine_bootstrap_state (state) VALUES (" + _sql_literal(state) + ");",
    ])

def recover_bootstrap_checkpoint(env: dict[str, str], reference: dict, source_commit: str, *, authorized: bool, run=subprocess.run) -> None:
    if authorized is not True:
        raise PreflightFailure("schema_recovery", "explicit_authorization_required")
    audit_recovery_schema(env, reference, source_commit, run=run)
    transaction_sql = _recovery_transaction_sql(reference, source_commit)
    _psql(env, transaction_sql, run=run, read_only=False)
    state, _ = inspect_database(env, run=run)
    if state != "resume":
        raise PreflightFailure("schema_recovery", "checkpoint_verification_failed")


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
    primary_key = ("p", "PRIMARY KEY (state)")
    pg18_not_null = ("n", "NOT NULL state")
    signatures = [
        (item.get("type"), item.get("definition"))
        for item in constraints if isinstance(item, dict)
    ]
    constraints_valid = (
        len(signatures) == len(constraints)
        and len(signatures) in {1, 2}
        and primary_key in signatures
        and len(set(signatures)) == len(signatures)
        and all(signature in {primary_key, pg18_not_null} for signature in signatures)
    )
    return (
        marker.get("kind") == "r"
        and marker.get("columns") == expected_columns
        and constraints_valid
        and len(marker.get("indexes") or []) == 1
        and marker.get("triggers") == []
        and marker.get("row_security") is False
        and marker.get("force_row_security") is False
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
    parser.add_argument("--capture-reference", action="store_true")
    parser.add_argument("--reference-output", default="")
    parser.add_argument("--audit-recovery", action="store_true")
    parser.add_argument("--recover-schema", action="store_true")
    parser.add_argument("--authorize-recovery", action="store_true")
    parser.add_argument("--reference", default="")
    parser.add_argument("--source-commit", default="")
    args = parser.parse_args(argv[1:])
    try:
        env = dict(os.environ)
        if args.capture_reference:
            if not args.reference_output:
                raise PreflightFailure("schema_recovery", "reference_output_required")
            reference = capture_reference_schema(args.reference_output, args.source_commit, env)
            print(f"Generated local reference schema: PASS (relations={reference['relation_count']}, objects={reference['object_count']}, fingerprint={reference['schema_fingerprint']})")
            return 0
        if args.audit_recovery or args.recover_schema:
            if not args.reference:
                raise PreflightFailure("schema_recovery", "reference_file_required")
            reference = load_reference(args.reference, args.source_commit)
            if args.recover_schema:
                recover_bootstrap_checkpoint(env, reference, args.source_commit, authorized=args.authorize_recovery)
                print(f"Neon schema recovery: PASS (database=neondb, TLS=verify-full, checkpoint=verified, schema_fingerprint={reference['schema_fingerprint']})")
            else:
                report = audit_recovery_schema(env, reference, args.source_commit)
                print(f"Neon schema recovery audit: PASS (database=neondb, TLS=verify-full, tables={report['table_count']}, objects={report['object_count']}, records=0, schema_fingerprint={report['schema_fingerprint']})")
            return 0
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
        if exc.details is not None:
            print("schema_diff=" + json.dumps(exc.details, sort_keys=True, separators=(",", ":")))
        return 2


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
