import pathlib
import sys
import unittest
from unittest.mock import Mock

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))

from neon_bootstrap_preflight import (
    EXPECTED_HOST_VARIABLE,
    PreflightFailure,
    REQUIRED_SECRETS,
    check_read_only_connection,
    validate_environment,
)

HOST = "ep-production-example.us-east-2.aws.neon.tech"
ENV = {
    "PAPER_BOOTSTRAP_DB_URL": f"jdbc:postgresql://{HOST}:5432/neondb?sslmode=require",
    "PAPER_BOOTSTRAP_DB_USERNAME": "owner-test",
    "PAPER_BOOTSTRAP_DB_PASSWORD": "password-test",
    "ANGEL_API_KEY": "api-test",
    "ANGEL_CLIENT_CODE": "client-test",
    "ANGEL_PIN": "pin-test",
    "ANGEL_TOTP_SECRET": "totp-test",
    EXPECTED_HOST_VARIABLE: HOST,
}


class NeonBootstrapPreflightTests(unittest.TestCase):
    def test_accepts_expected_neon_host_database_and_tls(self):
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
            ("jdbc:postgresql://example.org:5432/neondb?sslmode=require",
             "host_does_not_match_expected_neon_production"),
            (f"jdbc:postgresql://{HOST}:5432/postgres?sslmode=require",
             "database_must_be_neondb"),
        ]:
            with self.subTest(url=url), self.assertRaises(PreflightFailure) as caught:
                validate_environment({**ENV, "PAPER_BOOTSTRAP_DB_URL": url})
            self.assertEqual(caught.exception.category, expected)

    def test_rejects_missing_tls_or_credentials_inside_url(self):
        cases = [
            (f"jdbc:postgresql://{HOST}:5432/neondb", "sslmode_require_required"),
            (f"jdbc:postgresql://{HOST}:5432/neondb?sslmode=require&password=secret",
             "credentials_must_be_separate_secrets"),
            (f"jdbc:postgresql://user:pw@{HOST}:5432/neondb?sslmode=require",
             "invalid_or_embedded_credentials"),
        ]
        for url, category in cases:
            with self.subTest(url=url), self.assertRaises(PreflightFailure) as caught:
                validate_environment({**ENV, "PAPER_BOOTSTRAP_DB_URL": url})
            self.assertEqual(caught.exception.category, category)

    def test_connection_is_read_only_and_reports_database_size_without_argv_password(self):
        result = Mock(returncode=0, stdout="neondb|true|4096|0\n", stderr="")
        run = Mock(return_value=result)
        self.assertEqual(check_read_only_connection(ENV, run=run), 4096)
        args, kwargs = run.call_args
        self.assertEqual(args[0][0], "psql")
        self.assertNotIn("password-test", " ".join(args[0]))
        self.assertIn("BEGIN READ ONLY", args[0][-1])
        self.assertIn("pg_database_size", args[0][-1])
        self.assertIn("pg_catalog.pg_class", args[0][-1])
        self.assertEqual(kwargs["env"]["PGPASSWORD"], ENV["PAPER_BOOTSTRAP_DB_PASSWORD"])
        self.assertEqual(kwargs["env"]["PGSSLMODE"], "require")

    def test_rejects_nonempty_database_before_bootstrap(self):
        result = Mock(returncode=0, stdout="neondb|true|4096|2\n", stderr="")
        with self.assertRaises(PreflightFailure) as caught:
            check_read_only_connection(ENV, run=Mock(return_value=result))
        self.assertEqual(caught.exception.category, "database_not_empty")

    def test_connection_error_is_sanitized(self):
        result = Mock(returncode=2, stdout="", stderr="password-test leaked")
        with self.assertRaises(PreflightFailure) as caught:
            check_read_only_connection(ENV, run=Mock(return_value=result))
        self.assertEqual(caught.exception.category, "connection_or_authentication_failed")
        self.assertNotIn("password-test", str(caught.exception))


if __name__ == "__main__":
    unittest.main()
