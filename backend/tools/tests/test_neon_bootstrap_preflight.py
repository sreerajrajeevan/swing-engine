import hashlib
import json
import pathlib
import sys
import unittest
from unittest.mock import Mock

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))

from neon_bootstrap_preflight import (
    EXPECTED_HOST_VARIABLE,
    MARKER_PREFIX,
    PreflightFailure,
    REQUIRED_SECRETS,
    check_read_only_connection,
    audit_recovery_schema,
    capture_reference_schema,
    recover_bootstrap_checkpoint,
    _recovery_transaction_sql,
    inspect_database,
    record_bootstrap_schema,
    validate_environment,
)

HOST = "ep-production-example.us-east-2.aws.neon.tech"
ENV = {
    "PAPER_BOOTSTRAP_DB_URL": f"jdbc:postgresql://{HOST}:5432/neondb?sslmode=verify-full",
    "PAPER_BOOTSTRAP_DB_USERNAME": "owner-test",
    "PAPER_BOOTSTRAP_DB_PASSWORD": "password-test",
    "ANGEL_API_KEY": "api-test",
    "ANGEL_CLIENT_CODE": "client-test",
    "ANGEL_PIN": "pin-test",
    "ANGEL_TOTP_SECRET": "totp-test",
    EXPECTED_HOST_VARIABLE: HOST,
}


def metadata(*, relations=None, marker=False, marker_relation=None):
    return {
        "database": "neondb",
        "database_objects": {"extensions": [], "event_triggers": [], "publications": [], "foreign_data_wrappers": [], "foreign_servers": [], "large_object_count": 0},
        "server_version_num": 170000,
        "server_tls": True,
        "database_size": 4096,
        "schemas": ["public"],
        "relation_count": len(relations or []),
        "object_count": len(relations or []),
        "schema_document": relations or [],
        "marker_exists": marker,
        "marker_relation": marker_relation,
    }


def process(stdout="", returncode=0, stderr=""):
    return Mock(returncode=returncode, stdout=stdout, stderr=stderr)


def valid_marker_relation():
    return {
        "kind": "r",
        "columns": [{
            "position": 1, "name": "state", "type": "text",
            "not_null": True, "default": None,
        }],
        "constraints": [
            {"type": "n", "definition": "NOT NULL state"},
            {"type": "p", "definition": "PRIMARY KEY (state)"},
        ],
        "indexes": ["CREATE UNIQUE INDEX swing_engine_bootstrap_state_pkey ON public.swing_engine_bootstrap_state USING btree (state)"],
        "triggers": [],
        "row_security": False,
        "force_row_security": False,
    }


class NeonBootstrapPreflightTests(unittest.TestCase):
    def test_accepts_expected_neon_host_database_and_verified_tls(self):
        self.assertEqual(validate_environment(ENV), (HOST, 5432))

    def test_all_bootstrap_secret_names_are_required(self):
        for name in REQUIRED_SECRETS:
            with self.subTest(name=name), self.assertRaises(PreflightFailure) as caught:
                validate_environment({**ENV, name: ""})
            self.assertIn(name, caught.exception.category)
            self.assertNotIn(ENV["PAPER_BOOTSTRAP_DB_PASSWORD"], str(caught.exception))

    def test_expected_host_variable_is_required(self):
        with self.assertRaises(PreflightFailure) as caught:
            validate_environment({key: value for key, value in ENV.items() if key != EXPECTED_HOST_VARIABLE})
        self.assertEqual(caught.exception.category, "missing_variable:" + EXPECTED_HOST_VARIABLE)

    def test_rejects_wrong_endpoint_host(self):
        with self.assertRaises(PreflightFailure) as caught:
            validate_environment({**ENV, EXPECTED_HOST_VARIABLE: "ep-other.neon.tech"})
        self.assertEqual(caught.exception.category, "host_does_not_match_expected_neon_production")

    def test_rejects_non_neon_host_and_other_database(self):
        for url, expected in [
            ("jdbc:postgresql://example.org:5432/neondb?sslmode=verify-full",
             "host_does_not_match_expected_neon_production"),
            (f"jdbc:postgresql://{HOST}:5432/postgres?sslmode=verify-full",
             "database_must_be_neondb"),
        ]:
            with self.subTest(url=url), self.assertRaises(PreflightFailure) as caught:
                validate_environment({**ENV, "PAPER_BOOTSTRAP_DB_URL": url})
            self.assertEqual(caught.exception.category, expected)

    def test_rejects_require_only_and_credentials_inside_url(self):
        cases = [
            (f"jdbc:postgresql://{HOST}:5432/neondb?sslmode=require", "sslmode_verify_full_required"),
            (f"jdbc:postgresql://{HOST}:5432/neondb?sslmode=verify-full&password=secret",
             "credentials_must_be_separate_secrets"),
            (f"jdbc:postgresql://user:pw@{HOST}:5432/neondb?sslmode=verify-full",
             "invalid_or_embedded_credentials"),
        ]
        for url, category in cases:
            with self.subTest(url=url), self.assertRaises(PreflightFailure) as caught:
                validate_environment({**ENV, "PAPER_BOOTSTRAP_DB_URL": url})
            self.assertEqual(caught.exception.category, category)

    def test_empty_database_is_fresh_and_uses_client_certificate_and_hostname_verification(self):
        result = process(json.dumps(metadata()))
        run = Mock(return_value=result)
        state, size = check_read_only_connection(ENV, run=run)
        self.assertEqual((state, size), ("fresh", 4096))
        args, kwargs = run.call_args
        self.assertEqual(args[0][0], "psql")
        self.assertNotIn("password-test", " ".join(args[0]))
        self.assertIn("BEGIN READ ONLY", args[0][-1])
        self.assertIn("pg_database_size", args[0][-1])
        self.assertIn("pg_stat_ssl", args[0][-1])
        self.assertEqual(kwargs["env"]["PGPASSWORD"], ENV["PAPER_BOOTSTRAP_DB_PASSWORD"])
        self.assertEqual(kwargs["env"]["PGSSLMODE"], "verify-full")
        self.assertEqual(kwargs["env"]["PGSSLROOTCERT"], "/etc/ssl/certs/ca-certificates.crt")

    def test_empty_database_with_an_unexpected_schema_is_rejected(self):
        data = metadata()
        data["schemas"] = ["public", "unexpected"]
        with self.assertRaises(PreflightFailure) as caught:
            inspect_database(ENV, run=Mock(return_value=process(json.dumps(data))))
        self.assertEqual(caught.exception.category, "unknown_schema")

    def test_unknown_table_without_our_marker_is_rejected_not_treated_as_resume(self):
        existing = [{"schema": "public", "name": "users", "kind": "r", "columns": []}]
        with self.assertRaises(PreflightFailure) as caught:
            inspect_database(ENV, run=Mock(return_value=process(json.dumps(metadata(relations=existing)))))
        self.assertEqual(caught.exception.category, "unmarked_existing_database")

    def test_resume_accepts_only_exact_marked_schema(self):
        relations = [{
            "schema": "public", "name": "stocks", "kind": "r",
            "columns": [{"name": "symbol", "type": "text", "not_null": True}],
        }]
        data = metadata(relations=relations, marker=True, marker_relation=valid_marker_relation())
        canonical = json.dumps(data["schema_document"], sort_keys=True, separators=(",", ":"))
        digest = hashlib.sha256(canonical.encode("utf-8")).hexdigest()
        marker_state = MARKER_PREFIX + "a" * 40 + "|" + digest
        run = Mock(side_effect=[
            process(json.dumps(data)),
            process(json.dumps([marker_state])),
        ])
        state, actual = inspect_database(ENV, run=run)
        self.assertEqual(state, "resume")
        self.assertEqual(actual["database_size"], 4096)
        self.assertEqual(run.call_count, 2)


    def test_marker_accepts_pg17_and_pg18_constraint_catalog_shapes_only(self):
        from neon_bootstrap_preflight import _valid_marker_structure
        pg18 = valid_marker_relation()
        self.assertTrue(_valid_marker_structure({"marker_relation": pg18}))

        pg17 = {**pg18, "constraints": [{"type": "p", "definition": "PRIMARY KEY (state)"}]}
        self.assertTrue(_valid_marker_structure({"marker_relation": pg17}))

        for constraints in [
            pg18["constraints"] + [{"type": "c", "definition": "CHECK (state <> '')"}],
            [{"type": "p", "definition": "PRIMARY KEY (other)"}],
            [{"type": "n", "definition": "NOT NULL other"},
             {"type": "p", "definition": "PRIMARY KEY (state)"}],
            pg18["constraints"] + [pg18["constraints"][0]],
        ]:
            with self.subTest(constraints=constraints):
                invalid = {**pg18, "constraints": constraints}
                self.assertFalse(_valid_marker_structure({"marker_relation": invalid}))

    def test_schema_checkpoint_executes_literal_marker_sql_without_psql_variables(self):
        relations = [{"schema": "public", "name": "stocks", "kind": "r", "columns": []}]
        before = metadata(relations=relations)
        canonical = json.dumps(before["schema_document"], sort_keys=True, separators=(",", ":"))
        digest = hashlib.sha256(canonical.encode("utf-8")).hexdigest()
        expected_state = MARKER_PREFIX + "a" * 40 + "|" + digest
        after = metadata(relations=relations, marker=True, marker_relation=valid_marker_relation())
        run = Mock(side_effect=[
            process(json.dumps(before)),
            process(""),
            process(json.dumps(after)),
            process(json.dumps([expected_state])),
        ])

        record_bootstrap_schema(ENV, "a" * 40, run=run)

        write_args, write_kwargs = run.call_args_list[1]
        self.assertIn("CREATE TABLE public.swing_engine_bootstrap_state", write_args[0][-1])
        self.assertIn(f"VALUES ('{expected_state}')", write_args[0][-1])
        # COMMIT must be a separate SQL statement, not part of INSERT.
        self.assertTrue(write_args[0][-1].endswith(f"VALUES ('{expected_state}'); COMMIT;"))
        self.assertNotIn(":'bootstrap_state'", write_args[0][-1])
        self.assertNotIn("bootstrap_state=", " ".join(write_args[0]))
        self.assertEqual(write_kwargs["env"]["PGSSLMODE"], "verify-full")
        self.assertEqual(run.call_args_list[1][1]["env"]["PGAPPNAME"], "swing-engine-bootstrap-preflight")

    def test_schema_checkpoint_rejects_empty_schema_or_invalid_commit(self):
        with self.assertRaises(PreflightFailure) as caught:
            record_bootstrap_schema(ENV, "not-a-commit", run=Mock())
        self.assertEqual(caught.exception.category, "invalid_source_commit")

    def test_resume_rejects_schema_drift_or_unknown_table(self):
        original = [{"schema": "public", "name": "stocks", "kind": "r", "columns": []}]
        changed = original + [{"schema": "public", "name": "unexpected", "kind": "r", "columns": []}]
        original_data = metadata(relations=original, marker=True, marker_relation=valid_marker_relation())
        digest = hashlib.sha256(json.dumps(original, sort_keys=True, separators=(",", ":")).encode()).hexdigest()
        # Marker signs only the schema observed immediately after our clean creation.
        run = Mock(side_effect=[
            process(json.dumps(metadata(relations=changed, marker=True, marker_relation=valid_marker_relation()))),
            process(json.dumps([MARKER_PREFIX + "a" * 40 + "|" + digest])),
        ])
        with self.assertRaises(PreflightFailure) as caught:
            inspect_database(ENV, run=run)
        self.assertEqual(caught.exception.category, "schema_fingerprint_mismatch")

    def test_resume_rejects_incompatible_marker_schema(self):
        data = metadata(relations=[{"schema": "public", "name": "stocks", "kind": "r"}],
                        marker=True, marker_relation={"kind": "r", "columns": [], "constraints": []})
        with self.assertRaises(PreflightFailure) as caught:
            inspect_database(ENV, run=Mock(return_value=process(json.dumps(data))))
        self.assertEqual(caught.exception.category, "incompatible_bootstrap_marker")

    def test_accepts_neon_proxy_server_tls_false_when_client_verify_full_succeeds(self):
        data = metadata()
        data["server_tls"] = False
        run = Mock(return_value=process(json.dumps(data)))
        state, actual = check_read_only_connection(ENV, run=run)
        self.assertEqual(state, "fresh")
        self.assertEqual(actual, 4096)
        self.assertEqual(run.call_args.kwargs["env"]["PGSSLMODE"], "verify-full")
        self.assertEqual(run.call_args.kwargs["env"]["PGSSLROOTCERT"],
                         "/etc/ssl/certs/ca-certificates.crt")

    def test_connection_error_is_sanitized(self):
        with self.assertRaises(PreflightFailure) as caught:
            inspect_database(ENV, run=Mock(return_value=process(returncode=2, stderr="password-test leaked")))
        self.assertEqual(caught.exception.category, "connection_or_query_failed")
        self.assertNotIn("password-test", str(caught.exception))


    def recovery_reference(self, relations=None):
        relations = relations or [{
            "schema": "public", "name": "stocks", "kind": "r",
            "columns": [{"position": 1, "name": "symbol", "type": "text", "not_null": True, "default": None}],
            "constraints": [], "indexes": [], "triggers": [], "policies": [], "rules": [],
        }]
        canonical = json.dumps(relations, sort_keys=True, separators=(",", ":"))
        return {
            "format": "SWING_ENGINE_GENERATED_SCHEMA_V1",
            "source_commit": "b" * 40,
            "database": "swing_reference",
            "database_objects": {"extensions": [], "event_triggers": [], "publications": [], "foreign_data_wrappers": [], "foreign_servers": [], "large_object_count": 0},
            "sequence_states": {},
            "server_version_num": 170000,
            "schemas": ["public"],
            "object_count": len(relations),
            "relation_count": len(relations),
            "schema_document": relations,
            "schema_fingerprint": hashlib.sha256(canonical.encode()).hexdigest(),
            "empty_table_count": sum(item.get("kind") in {"r", "p", "m"} for item in relations),
        }

    def test_local_reference_connection_is_forced_to_loopback_and_never_neon(self):
        from neon_bootstrap_preflight import _reference_psql
        local_env = {"SWING_REFERENCE_DB_USERNAME": "reference", "SWING_REFERENCE_DB_PASSWORD": "local-only"}
        run = Mock(return_value=process("1"))
        self.assertEqual(_reference_psql("SELECT 1", local_env, run=run), "1")
        self.assertEqual(run.call_args.kwargs["env"]["PGHOST"], "127.0.0.1")
        self.assertEqual(run.call_args.kwargs["env"]["PGSSLMODE"], "disable")
        with self.assertRaises(PreflightFailure) as caught:
            _reference_psql("SELECT 1", {**local_env, "SWING_REFERENCE_DB_HOST": "example.org"}, run=run)
        self.assertEqual(caught.exception.category, "reference_target_must_be_local_ephemeral")
        self.assertEqual(run.call_count, 1)

    def test_recovery_audit_keeps_production_verify_full_required(self):
        from unittest.mock import patch
        reference = self.recovery_reference()
        insecure = {**ENV, "PAPER_BOOTSTRAP_DB_URL": f"jdbc:postgresql://{HOST}:5432/neondb?sslmode=require"}
        with patch("neon_bootstrap_preflight._metadata") as metadata_call:
            with self.assertRaises(PreflightFailure) as caught:
                audit_recovery_schema(insecure, reference, "b" * 40)
        self.assertEqual(caught.exception.category, "sslmode_verify_full_required")
        metadata_call.assert_not_called()

    def test_row_audit_disables_rls_filtering_and_quotes_identifiers(self):
        from neon_bootstrap_preflight import _table_row_counts
        run = Mock(return_value=process("0"))
        counts = _table_row_counts(ENV, [{"schema": "public", "name": "a\"b", "kind": "r"}], run=run)
        self.assertEqual(counts, {"public.a\"b": 0})
        sql = run.call_args.args[0][-1]
        self.assertIn("BEGIN READ ONLY; SET row_security = off; SELECT count(*) FROM \"public\".\"a\"\"b\"; COMMIT;", sql)

    def test_recovery_audit_accepts_only_exact_empty_reference_schema(self):
        from unittest.mock import patch
        reference = self.recovery_reference()
        live = metadata(relations=reference["schema_document"])
        with patch("neon_bootstrap_preflight._metadata", return_value=live), \
             patch("neon_bootstrap_preflight._table_row_counts", return_value={"public.stocks": 0}):
            report = audit_recovery_schema(ENV, reference, "b" * 40)
        self.assertEqual(report["table_count"], 1)
        self.assertEqual(report["object_count"], 1)
        self.assertTrue(report["empty"])

    def test_recovery_audit_rejects_unexpected_objects_and_schema_drift(self):
        from unittest.mock import patch
        reference = self.recovery_reference()
        live = metadata(relations=reference["schema_document"] + [{"schema": "public", "name": "surprise", "kind": "r"}])
        with patch("neon_bootstrap_preflight._metadata", return_value=live), \
             patch("neon_bootstrap_preflight._table_row_counts") as counts:
            with self.assertRaises(PreflightFailure) as caught:
                audit_recovery_schema(ENV, reference, "b" * 40)
        self.assertEqual(caught.exception.category, "schema_mismatch")
        counts.assert_not_called()

    def test_recovery_audit_rejects_nonzero_existing_records(self):
        from unittest.mock import patch
        reference = self.recovery_reference()
        live = metadata(relations=reference["schema_document"])
        with patch("neon_bootstrap_preflight._metadata", return_value=live), \
             patch("neon_bootstrap_preflight._table_row_counts", return_value={"public.stocks": 1}):
            with self.assertRaises(PreflightFailure) as caught:
                audit_recovery_schema(ENV, reference, "b" * 40)
        self.assertEqual(caught.exception.category, "existing_records")

    def test_recovery_audit_rejects_unexpected_schema_marker_or_server_version(self):
        from unittest.mock import patch
        reference = self.recovery_reference()
        for change, category in [
            ({"schemas": ["public", "extra"]}, "unexpected_schema"),
            ({"marker_exists": True}, "marker_already_exists"),
            ({"server_version_num": 160000}, "reference_server_version_mismatch"),
        ]:
            with self.subTest(category=category):
                changed = metadata(relations=reference["schema_document"])
                changed.update(change)
                with patch("neon_bootstrap_preflight._metadata", return_value=changed), \
                     patch("neon_bootstrap_preflight._table_row_counts", return_value={"public.stocks": 0}):
                    with self.assertRaises(PreflightFailure) as caught:
                        audit_recovery_schema(ENV, reference, "b" * 40)
                    self.assertEqual(caught.exception.category, category)

    def test_recovery_audit_rejects_advanced_sequences_even_when_tables_are_empty(self):
        from unittest.mock import patch
        reference = self.recovery_reference([{
            "schema": "public", "name": "stock_seq", "kind": "S",
            "sequence_definition": {"start": 1, "increment": 1},
        }])
        reference["sequence_states"] = {"public.stock_seq": {"start": 1, "last_value": 1, "is_called": False}}
        live = metadata(relations=reference["schema_document"])
        with patch("neon_bootstrap_preflight._metadata", return_value=live), \
             patch("neon_bootstrap_preflight._table_row_counts", return_value={}), \
             patch("neon_bootstrap_preflight._sequence_states", return_value={"public.stock_seq": {"start": 1, "last_value": 2, "is_called": True}}):
            with self.assertRaises(PreflightFailure) as caught:
                audit_recovery_schema(ENV, reference, "b" * 40)
        self.assertEqual(caught.exception.category, "sequence_state_mismatch")

    def test_recovery_audit_rejects_unexpected_database_level_objects(self):
        from unittest.mock import patch
        reference = self.recovery_reference()
        live = metadata(relations=reference["schema_document"])
        live["database_objects"]["publications"] = [{"name": "unexpected"}]
        with patch("neon_bootstrap_preflight._metadata", return_value=live), \
             patch("neon_bootstrap_preflight._table_row_counts") as counts:
            with self.assertRaises(PreflightFailure) as caught:
                audit_recovery_schema(ENV, reference, "b" * 40)
        self.assertEqual(caught.exception.category, "schema_mismatch")
        counts.assert_not_called()

    def test_reference_fingerprint_and_source_commit_are_verified(self):
        from neon_bootstrap_preflight import _validate_reference
        reference = self.recovery_reference()
        _validate_reference(reference, "b" * 40)
        with self.assertRaises(PreflightFailure) as caught:
            _validate_reference(reference, "c" * 40)
        self.assertEqual(caught.exception.category, "reference_code_version_mismatch")
        tampered = {**reference, "schema_document": reference["schema_document"] + [{"schema": "public", "name": "extra", "kind": "r"}]}
        with self.assertRaises(PreflightFailure) as caught:
            _validate_reference(tampered, "b" * 40)
        self.assertEqual(caught.exception.category, "reference_fingerprint_mismatch")

    def test_reference_capture_requires_generated_empty_local_schema_and_writes_manifest(self):
        import tempfile
        from unittest.mock import patch
        reference = self.recovery_reference()
        local = {**metadata(relations=reference["schema_document"]), "database": "swing_reference"}
        with tempfile.NamedTemporaryFile() as output, \
             patch("neon_bootstrap_preflight._local_metadata", return_value=local), \
             patch("neon_bootstrap_preflight._table_row_counts", return_value={"public.stocks": 0}):
            saved = capture_reference_schema(output.name, "b" * 40, env={})
            output.seek(0)
            parsed = json.load(output)
        self.assertEqual(parsed["schema_fingerprint"], saved["schema_fingerprint"])
        self.assertEqual(parsed["source_commit"], "b" * 40)
        self.assertEqual(parsed["empty_table_count"], 1)

    def test_reference_capture_rejects_nonempty_generated_schema(self):
        from unittest.mock import patch
        reference = self.recovery_reference()
        local = {**metadata(relations=reference["schema_document"]), "database": "swing_reference"}
        with patch("neon_bootstrap_preflight._local_metadata", return_value=local), \
             patch("neon_bootstrap_preflight._table_row_counts", return_value={"public.stocks": 1}):
            with self.assertRaises(PreflightFailure) as caught:
                capture_reference_schema("/unused", "b" * 40, env={})
        self.assertEqual(caught.exception.category, "reference_database_not_empty")

    def test_recovery_requires_explicit_authorization_before_any_database_call(self):
        from unittest.mock import Mock
        run = Mock()
        with self.assertRaises(PreflightFailure) as caught:
            recover_bootstrap_checkpoint(ENV, self.recovery_reference(), "b" * 40, authorized=False, run=run)
        self.assertEqual(caught.exception.category, "explicit_authorization_required")
        run.assert_not_called()

    def test_recovery_transaction_rechecks_locked_schema_and_rows_before_marker_atomically(self):
        from unittest.mock import patch
        reference = self.recovery_reference()
        live = metadata(relations=reference["schema_document"])
        with patch("neon_bootstrap_preflight._metadata", return_value=live), \
             patch("neon_bootstrap_preflight._table_row_counts", return_value={"public.stocks": 0}), \
             patch("neon_bootstrap_preflight._psql") as psql, \
             patch("neon_bootstrap_preflight.inspect_database", return_value=("resume", live)):
            recover_bootstrap_checkpoint(ENV, reference, "b" * 40, authorized=True)
        sql = psql.call_args.args[1]
        self.assertIn("LOCK TABLE \"public\".\"stocks\" IN SHARE MODE", sql)
        self.assertIn("RECOVERY_SCHEMA_CHANGED", sql)
        self.assertIn("RECOVERY_RECORDS_FOUND", sql)
        self.assertIn("RECOVERY_SEQUENCE_STATE_CHANGED", sql)
        self.assertIn("SET LOCAL row_security = off", sql)
        self.assertIn("CREATE TABLE public.swing_engine_bootstrap_state", sql)
        self.assertIn("INSERT INTO public.swing_engine_bootstrap_state", sql)
        self.assertFalse(psql.call_args.kwargs["read_only"])

    def test_transaction_sql_quotes_untrusted_identifiers_and_binds_reference_fingerprint(self):
        reference = self.recovery_reference([{
            "schema": 'public"; DROP SCHEMA public;--', "name": 'x"; select 1;--', "kind": "r",
        }])
        sql = _recovery_transaction_sql(reference, "b" * 40)
        self.assertIn('"public""; DROP SCHEMA public;--"."x""; select 1;--"', sql)
        self.assertIn(reference["schema_fingerprint"], sql)



    def test_recovery_audit_emits_sanitized_schema_diff_without_values(self):
        from unittest.mock import patch
        from neon_bootstrap_preflight import schema_diff_summary
        reference = self.recovery_reference([
            {"schema": "public", "name": "stocks", "kind": "r",
             "columns": [{"name": "symbol", "type": "text"}]},
        ])
        live = metadata(relations=[
            {"schema": "public", "name": "stocks", "kind": "r",
             "columns": [{"name": "symbol", "type": "varchar(32)"}]},
            {"schema": "public", "name": "extra_table", "kind": "r", "columns": []},
        ])
        live["database_objects"]["publications"] = [{"name": "unexpected_publication"}]
        report = schema_diff_summary(reference, live)
        rendered = json.dumps(report, sort_keys=True)
        self.assertEqual(report["missing_object_count"], 0)
        self.assertEqual(report["unexpected_objects"], ["public.extra_table"])
        self.assertEqual(report["changed_objects"][0]["fields"], ["columns[symbol].type"])
        self.assertIn("database_objects.publications", rendered)
        self.assertNotIn("varchar(32)", rendered)
        self.assertNotIn("text", rendered)
        self.assertIn("database_objects.publications[unexpected_publication]", rendered)

        with patch("neon_bootstrap_preflight._metadata", return_value=live):
            with self.assertRaises(PreflightFailure) as caught:
                audit_recovery_schema(ENV, reference, "b" * 40)
        self.assertEqual(caught.exception.category, "schema_mismatch")
        self.assertEqual(caught.exception.details, report)

    def test_schema_diff_never_emits_routine_source_or_nonstandard_identifiers(self):
        from neon_bootstrap_preflight import schema_diff_summary
        reference = self.recovery_reference([
            {"schema": "public", "name": "safe_fn", "kind": "routine",
             "identity_arguments": "", "source": "expected"},
        ])
        live = metadata(relations=[
            {"schema": "public", "name": "safe_fn", "kind": "routine",
             "identity_arguments": "", "source": "password=do-not-log"},
            {"schema": "public", "name": "password=secret-value", "kind": "routine",
             "identity_arguments": "", "source": "x"},
        ])
        report = schema_diff_summary(reference, live)
        rendered = json.dumps(report, sort_keys=True)
        self.assertNotIn("password=do-not-log", rendered)
        self.assertNotIn("secret-value", rendered)
        self.assertIn("<nonstandard_identifier>", rendered)

    def test_schema_diff_reports_index_names_and_hashes_without_sql(self):
        from neon_bootstrap_preflight import schema_diff_summary
        expected_def = "CREATE INDEX stock_old_idx ON public.stocks USING btree (symbol)"
        actual_def = "CREATE INDEX stock_new_idx ON public.stocks USING btree (symbol DESC /* password=never-log */)"
        reference = self.recovery_reference([{
            "schema": "public", "name": "stocks", "kind": "r",
            "indexes": [{"definition": expected_def, "unique": False, "primary": False,
                         "valid": True, "ready": True, "replica_identity": False}],
        }])
        live = metadata(relations=[{
            "schema": "public", "name": "stocks", "kind": "r",
            "indexes": [{"definition": actual_def, "unique": False, "primary": False,
                         "valid": True, "ready": True, "replica_identity": False}],
        }])
        detail = schema_diff_summary(reference, live)["changed_objects"][0]
        self.assertEqual(detail["expected_indexes"][0]["name"], "stock_old_idx")
        self.assertEqual(detail["actual_indexes"][0]["name"], "stock_new_idx")
        self.assertNotEqual(detail["expected_indexes"][0]["definition_sha256"],
                            detail["actual_indexes"][0]["definition_sha256"])
        self.assertNotIn("CREATE INDEX", json.dumps(detail))
        self.assertNotIn("password=never-log", json.dumps(detail))


    def test_index_metadata_aggregation_uses_locale_independent_ordering(self):
        from neon_bootstrap_preflight import METADATA_SQL
        self.assertEqual(METADATA_SQL.count('pg_catalog.pg_get_indexdef(i.indexrelid) COLLATE "C"'), 2)
        self.assertNotIn(
            "ORDER BY pg_catalog.pg_get_indexdef(i.indexrelid))",
            METADATA_SQL,
        )


    def test_schema_document_text_aggregations_use_c_collation(self):
        from neon_bootstrap_preflight import METADATA_SQL
        required_orderings = [
            'ORDER BY r.nspname COLLATE "C", r.relname COLLATE "C"',
            'ORDER BY nspname COLLATE "C"',
            "ORDER BY (obj->>'schema') COLLATE \"C\"",
            'ORDER BY p.polname COLLATE "C"',
            'ORDER BY e.extname COLLATE "C"',
            'ORDER BY e.evtname COLLATE "C"',
            'ORDER BY p.pubname COLLATE "C"',
            'ORDER BY f.fdwname COLLATE "C"',
            'ORDER BY f.srvname COLLATE "C"',
        ]
        for ordering in required_orderings:
            with self.subTest(ordering=ordering):
                self.assertIn(ordering, METADATA_SQL)


    def test_marker_generated_row_type_is_excluded_from_schema_fingerprint(self):
        from neon_bootstrap_preflight import METADATA_SQL
        self.assertIn(
            "t.typrelid = pg_catalog.to_regclass('public.swing_engine_bootstrap_state')",
            METADATA_SQL,
        )
        self.assertIn("t.typtype = 'c'", METADATA_SQL)
        self.assertIn("to_regclass('public.swing_engine_bootstrap_state') IS NOT NULL", METADATA_SQL)

if __name__ == "__main__":
    unittest.main()
