import sys
import unittest
from datetime import date
from pathlib import Path

TOOLS = Path(__file__).resolve().parents[1]
if str(TOOLS) not in sys.path:
    sys.path.insert(0, str(TOOLS))

import CrossSectionalRelativeStrengthV1V9Runner as frozen_runner
from V9DiagnosticStopReader import (
    DiagnosticStopBeforeSession,
    V9DiagnosticStopFeed,
    V9DiagnosticStopReader,
)
from V9WiproEntitlementPreflightV2 import verify_source_freeze


class DummyReader:
    fingerprint = frozen_runner.V9_FINGERPRINT

    def __init__(self):
        self.read_calls = []
        self.factor_as_of = None

    def factors(self, as_of):
        self.factor_as_of = as_of
        return [{
            "action_id": "test-action",
            "security_id": "test-security",
            "ex_date": date(2019, 3, 6),
            "first_observed_session": date(2019, 3, 5),
            "numerator": 1,
            "denominator": 2,
            "evidence_tier": "TIER_1_OFFICIAL_NSE_PR_BC",
        }]

    def read(self, start, end, kind="universe"):
        self.read_calls.append((start, end, kind))
        return []


class DummyFeed:
    def __init__(self):
        self.days_yielded = []

    def days(self, start, end):
        if start <= date(2019, 3, 5) <= end:
            self.days_yielded.append(date(2019, 3, 5))
            yield date(2019, 3, 5), {}, {}
        if start <= date(2019, 3, 6) <= end:
            self.days_yielded.append(date(2019, 3, 6))
            yield date(2019, 3, 6), {}, {}


class V9WiproEntitlementPreflightV2Test(unittest.TestCase):
    def test_date_corporate_action_values_compare_with_date_boundary(self):
        reader = DummyReader()
        feed = frozen_runner.V9Feed(reader, set(), date(2019, 3, 5))
        self.assertEqual(date(2019, 3, 5), reader.factor_as_of)
        self.assertIn(date(2019, 3, 6), feed.actions_by_day)

    def test_march_5_is_allowed_as_last_processed_session(self):
        delegate = DummyReader()
        guarded = V9DiagnosticStopReader(delegate, date(2019, 3, 6))
        base = DummyFeed()
        bounded = V9DiagnosticStopFeed(base, guarded, date(2019, 3, 6))
        rows = list(bounded.days(date(2019, 3, 5), date(2019, 3, 5)))
        self.assertEqual([date(2019, 3, 5)], [row[0] for row in rows])
        self.assertEqual([date(2019, 3, 5)], base.days_yielded)

    def test_march_6_stops_before_processing_or_delegating_read(self):
        delegate = DummyReader()
        guarded = V9DiagnosticStopReader(delegate, date(2019, 3, 6))
        base = DummyFeed()
        bounded = V9DiagnosticStopFeed(base, guarded, date(2019, 3, 6))
        yielded = []
        with self.assertRaises(DiagnosticStopBeforeSession) as raised:
            for row in bounded.days(date(2019, 3, 5), date(2019, 3, 6)):
                yielded.append(row[0])
        self.assertEqual([date(2019, 3, 5)], yielded)
        self.assertEqual([date(2019, 3, 5)], base.days_yielded)
        self.assertEqual([], delegate.read_calls)
        self.assertEqual(date(2019, 3, 6), raised.exception.requestedSession)

    def test_all_38_frozen_execution_hashes_still_match(self):
        result = verify_source_freeze()
        self.assertEqual(38, result["frozen_input_count"])
        self.assertEqual(38, len(result["files"]))


if __name__ == "__main__":
    unittest.main()
