import datetime as dt
import json
import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))

from angelone_readonly_probe import (
    API_ROOT,
    CANDLE_PATH,
    LOGIN_PATH,
    ProbeFailure,
    run_probe,
    totp,
)

ENV = {
    "ANGEL_API_KEY": "api-key-test",
    "ANGEL_CLIENT_CODE": "client-test",
    "ANGEL_PIN": "pin-test",
    "ANGEL_TOTP_SECRET": "JBSWY3DPEHPK3PXP",
}
ADDRESSES = ("10.0.0.2", "203.0.113.4", "02:00:00:00:00:01")


class Response:
    def __init__(self, body):
        self.status = 200
        self.body = json.dumps(body).encode()

    def __enter__(self):
        return self

    def __exit__(self, *_):
        return False

    def read(self):
        return self.body


class AngelProbeTests(unittest.TestCase):
    def test_totp_is_six_digits_and_deterministic(self):
        self.assertEqual(totp("JBSWY3DPEHPK3PXP", at=1_700_000_000),
                         totp("JBSWY3DPEHPK3PXP", at=1_700_000_000))
        self.assertRegex(totp("JBSWY3DPEHPK3PXP", at=1_700_000_000), r"^\d{6}$")

    def test_success_authenticates_then_makes_exactly_one_candle_request(self):
        calls = []

        def opener(request, timeout):
            calls.append(request)
            self.assertEqual(timeout, 15)
            if request.full_url.endswith(LOGIN_PATH):
                return Response({"status": True, "data": {"jwtToken": "jwt-test-secret"}})
            if request.full_url.endswith(CANDLE_PATH):
                return Response({"status": True, "data": [["2026-09-30T00:00:00+05:30", 1, 2, 0.5, 1.5, 123]]})
            self.fail("Unexpected network request")

        result = run_probe(ENV, "2026-09-30", opener=opener, addresses=ADDRESSES,
                           now=1_700_000_000)
        self.assertEqual([r.full_url for r in calls], [API_ROOT + LOGIN_PATH, API_ROOT + CANDLE_PATH])
        self.assertEqual(result["authentication"], "PASS")
        self.assertEqual(result["candle_request"], "PASS")
        self.assertEqual(result["returned_rows"], 1)
        self.assertEqual(result["market_data_requests"], 1)
        self.assertNotIn("jwt-test-secret", json.dumps(result))
        self.assertNotIn("api-key-test", json.dumps(result))
        candle_body = json.loads(calls[1].data)
        self.assertEqual(candle_body["symboltoken"], "2885")
        self.assertEqual(candle_body["interval"], "ONE_DAY")
        self.assertEqual(calls[1].get_header("X-clientpublicip"), ADDRESSES[1])
        self.assertNotIn("order", calls[0].full_url + calls[1].full_url.lower())

    def test_failed_authentication_does_not_request_candles(self):
        calls = []

        def opener(request, timeout):
            calls.append(request)
            return Response({"status": False, "data": {}})

        with self.assertRaises(ProbeFailure) as caught:
            run_probe(ENV, "2026-09-30", opener=opener, addresses=ADDRESSES,
                      now=1_700_000_000)
        self.assertEqual(caught.exception.stage, "authentication")
        self.assertEqual(len(calls), 1)
        self.assertEqual(calls[0].full_url, API_ROOT + LOGIN_PATH)

    def test_missing_secret_stops_before_any_request(self):
        def opener(*_args, **_kwargs):
            self.fail("No provider request is allowed when a secret is missing")

        with self.assertRaises(ProbeFailure) as caught:
            run_probe({**ENV, "ANGEL_PIN": ""}, "2026-09-30", opener=opener,
                      addresses=ADDRESSES, now=1_700_000_000)
        self.assertEqual(caught.exception.stage, "preflight")
        self.assertIn("ANGEL_PIN", caught.exception.category)


    def test_future_date_stops_before_any_request(self):
        def opener(*_args, **_kwargs):
            self.fail("No provider request is allowed for a future date")

        with self.assertRaises(ProbeFailure) as caught:
            run_probe(ENV, "2026-09-30", opener=opener, addresses=ADDRESSES,
                      now=1_700_000_000, today=dt.date(2026, 9, 29))
        self.assertEqual(caught.exception.category, "future_candle_date")

    def test_invalid_date_stops_before_any_request(self):
        def opener(*_args, **_kwargs):
            self.fail("No provider request is allowed for an invalid date")

        with self.assertRaises(ProbeFailure):
            run_probe(ENV, "2026-9-30", opener=opener, addresses=ADDRESSES,
                      now=1_700_000_000)


if __name__ == "__main__":
    unittest.main()
