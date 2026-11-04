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
    def test_accepts_neon_production_host_database_and_tls(self):
        self.assertEqual(validate_environment(ENV), (HOST, 5432))

    def test_reports_missing_names_without_values(self):
        with self.assertRaises(PreflightFailure) as caught:
            validate_environment({**ENV, "ANGEL_PIN": ""})
        self.assertEqual(caught.exception.category, "missing_values:ANGEL_PIN")
        self.assertNotIn("password-test", str(caught.exception))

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

    def test_rejects_missing_tls_and_url_embedded_credentials(self):
        with self.assertRaises(PreflightFailure) as caught:
            validate_environment({**ENV, "PAPER_BOOTSTRAP_DB_URL":
                f"jdbc:postgresql://{HOST}:5432/neondb"})
        self.assertEqual(caught.exception.category, "sslmode_require_required")
        with self.assertRaises(PreflightFailure) as caught:
            validate_environment({**ENV, "PAPER_BOOTSTRAP_DB_URL":
                f"jdbc:postgresql://user:pw@{HOST}:5432/neondb?sslmode=require"})
        self.assertEqual(caught.exception.category, "invalid_or_embedded_credentials")

    def test_connection_is_read_only_and_never_prints_or_passes_password_in_arguments(self):
        result = Mock(returncode=0, stdout="neondb|true\n", stderr="")
        run = Mock(return_value=result)
        check_read_only_connection(ENV, run=run)
        args, kwargs = run.call_args
        self.assertEqual(args[0][0], "psql")
        self.assertNotIn("password-test", " ".join(args[0]))
        self.assertIn("BEGIN READ ONLY", args[0][-1])
        self.assertEqual(kwargs["env"]["PGPASSWORD"], ENV["PAPER_BOOTSTRAP_DB_PASSWORD"])
        self.assertEqual(kwargs["env"]["PGSSLMODE"], "require")
        self.assertNotIn("password-test", str(PreflightFailure("db", "safe")))

    def test_connection_error_is_sanitized(self):
        result = Mock(returncode=2, stdout="", stderr="password-test leaked")
        with self.assertRaises(PreflightFailure) as caught:
            check_read_only_connection(ENV, run=Mock(return_value=result))
        self.assertEqual(caught.exception.category, "connection_or_authentication_failed")
        self.assertNotIn("password-test", str(caught.exception))


if __name__ == "__main__":
    unittest.main()
