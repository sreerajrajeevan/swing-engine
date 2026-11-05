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
        "constraints": [{"type": "p", "definition": "PRIMARY KEY (state)"}],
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


if __name__ == "__main__":
    unittest.main()
