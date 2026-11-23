import io
import json
import os
import unittest
from unittest.mock import patch
from urllib.error import HTTPError

from scheduler.claim import CallbackFailure, call, endpoint, failure_line


class FakeResponse:
    def __init__(self, body):
        self.body = body

    def __enter__(self):
        return self

    def __exit__(self, *_args):
        return False

    def read(self, _limit):
        return self.body


class SchedulerCallbackTests(unittest.TestCase):
    def setUp(self):
        self.env = patch.dict(os.environ, {
            "PAPER_SCHEDULER_URL": "https://worker.example",
            "PAPER_SCHEDULER_CALLBACK_TOKEN": "dummy-callback-token",
        })
        self.env.start()

    def tearDown(self):
        self.env.stop()

    def test_diagnostic_calls_read_only_endpoint_with_empty_payload(self):
        seen = {}

        def fake_urlopen(request, timeout):
            seen["url"] = request.full_url
            seen["payload"] = request.data
            seen["timeout"] = timeout
            seen["user_agent"] = request.get_header("User-agent")
            return FakeResponse(json.dumps({
                "ok": True,
                "callback_authorization": "PASS",
                "github_app": "PASS",
                "pinned_calendar": "PASS",
                "d1_claim_schema_read": "PASS",
                "writes": "NONE",
            }).encode())

        with patch("scheduler.claim.urlopen", fake_urlopen):
            result = call("diagnose")

        self.assertEqual(seen["url"], "https://worker.example/claim-check")
        self.assertEqual(json.loads(seen["payload"]), {})
        self.assertEqual(seen["timeout"], 15)
        self.assertEqual(seen["user_agent"], "swing-engine-paper-scheduler/1.0")
        self.assertEqual(result["writes"], "NONE")

    def test_controlled_401_stage_is_reported_without_response_or_secret(self):
        body = b'{"ok":false,"stage":"callback_authorization","writes":"NONE"}'
        error = HTTPError("https://worker.example/claim-check", 401, "Unauthorized", {}, io.BytesIO(body))
        with patch("scheduler.claim.urlopen", side_effect=error):
            with self.assertRaises(CallbackFailure) as raised:
                call("diagnose")
        line = failure_line("diagnose", raised.exception)
        self.assertEqual(line, "PAPER_CALLBACK_DIAGNOSTIC=BLOCKED stage=callback_authorization status=401")
        self.assertNotIn("dummy-callback-token", line)
        self.assertNotIn(body.decode(), line)

    def test_unstructured_http_error_reports_status_only(self):
        body = b'{"message":"sensitive upstream detail"}'
        error = HTTPError("https://worker.example/claim", 503, "Unavailable", {}, io.BytesIO(body))
        with patch("scheduler.claim.urlopen", side_effect=error):
            with self.assertRaises(CallbackFailure) as raised:
                call("claim", "2026-11-23", "1234")
        line = failure_line("claim", raised.exception)
        self.assertEqual(line, "PAPER_SESSION_CLAIM=BLOCKED stage=http_status status=503")
        self.assertNotIn("sensitive upstream detail", line)

    def test_cloudflare_html_403_is_classified_without_body(self):
        body = b"<html>edge denial details</html>"
        error = HTTPError(
            "https://worker.example/claim-check", 403, "Forbidden",
            {"Content-Type": "text/html"}, io.BytesIO(body),
        )
        with patch("scheduler.claim.urlopen", side_effect=error):
            with self.assertRaises(CallbackFailure) as raised:
                call("diagnose")
        line = failure_line("diagnose", raised.exception)
        self.assertEqual(line, "PAPER_CALLBACK_DIAGNOSTIC=BLOCKED stage=edge_forbidden status=403")
        self.assertNotIn("edge denial details", line)

    def test_invalid_url_is_rejected_without_echoing_value(self):
        with self.assertRaises(ValueError):
            endpoint("https://user:password@worker.example", "claim")
        with self.assertRaises(ValueError):
            endpoint("http://worker.example", "claim")


if __name__ == "__main__":
    unittest.main()
