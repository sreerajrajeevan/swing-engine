import pathlib
import sys
import unittest
from datetime import date

ROOT = pathlib.Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

from V9DiagnosticStopReader import (
    DiagnosticStopBeforeSession,
    V9DiagnosticStopFeed,
    V9DiagnosticStopReader,
)
import V9WiproEntitlementPreflight as preflight
import CrossSectionalRelativeStrengthV1 as strategy
import CrossSectionalRelativeStrengthV1V9Adapter as v9_adapter
from unittest.mock import patch


STOP = date(2019, 3, 6)


class FakeV9Reader:
    fingerprint = "0241a110d87d4ad5d3bb667cd0fae3c1b927af0d53d68ab4cce87626318f7ef9"

    def __init__(self):
        self.calls = []
        self._rows = {}
        self._factors = []

    def read(self, start, end, kind="universe"):
        self.calls.append((start, end, kind))
        return list(self._rows.get((start, end, kind), []))

    def factors(self, as_of):
        return [row for row in self._factors if row["ex_date"] <= as_of]

    def close(self):
        pass


class V9DiagnosticPreflightTest(unittest.TestCase):
    def test_pre_boundary_reads_are_exact_delegate_results(self):
        raw = FakeV9Reader()
        expected = [{"trade_date": date(2019, 3, 5), "security_id": "s1"}]
        raw._rows[(date(2019, 3, 5), date(2019, 3, 5), "prices")] = expected
        guarded = V9DiagnosticStopReader(raw, STOP)
        self.assertEqual(expected, guarded.read(date(2019, 3, 5), date(2019, 3, 5), "prices"))
        self.assertEqual([(date(2019, 3, 5), date(2019, 3, 5), "prices")], raw.calls)

    def test_boundary_read_raises_before_delegate(self):
        raw = FakeV9Reader()
        guarded = V9DiagnosticStopReader(raw, STOP)
        with self.assertRaises(DiagnosticStopBeforeSession) as caught:
            guarded.read(STOP, STOP, "prices")
        self.assertEqual(STOP, caught.exception.requestedSession)
        self.assertEqual([], raw.calls)

    def test_range_crossing_boundary_fails_closed_before_delegate(self):
        raw = FakeV9Reader()
        guarded = V9DiagnosticStopReader(raw, STOP)
        with self.assertRaises(DiagnosticStopBeforeSession):
            guarded.read(date(2019, 3, 5), STOP, "prices")
        self.assertEqual([], raw.calls)

    def test_factor_lookup_at_boundary_fails_before_delegate(self):
        raw = FakeV9Reader()
        raw.factors = lambda _as_of: self.fail("delegate must not receive boundary factor query")
        guarded = V9DiagnosticStopReader(raw, STOP)
        with self.assertRaises(DiagnosticStopBeforeSession) as caught:
            guarded.factors(STOP)
        self.assertEqual(STOP, caught.exception.requestedSession)

    def test_bounded_feed_yields_prior_session_then_raises_without_action_application(self):
        raw = FakeV9Reader()
        guarded = V9DiagnosticStopReader(raw, STOP)
        factor = {"action_id": "wipro-bonus", "security_id": "s1",
                  "ex_date": STOP, "first_observed_session": None,
                  "numerator": 3, "denominator": 4,
                  "evidence_tier": "TIER_2_PRIMARY_SOURCE_FALLBACK",
                  "issuer_approval_date": date(2019, 2, 22),
                  "knowledge_availability": "HISTORICAL_PRIMARY_SOURCE_CONFIRMED"}
        raw._factors = [factor]
        base = v9_adapter.V9Feed(guarded, [date(2019, 3, 5)], "2019-03-05")
        feed = V9DiagnosticStopFeed(base, guarded, STOP)
        applied = []
        with self.assertRaises(DiagnosticStopBeforeSession) as caught:
            for day, _bars, _flags in feed.days(date(2019, 3, 5), date(2022, 12, 30)):
                applied.extend(a.action_id for a in feed.actions_by_day.get(day, ()))
                self.assertEqual(date(2019, 3, 5), day)
        self.assertEqual([], applied)
        self.assertNotIn(STOP, feed.actions_by_day)
        self.assertEqual(STOP, caught.exception.requestedSession)
        self.assertEqual(date(2019, 3, 5), raw.calls[-1][1])

    def test_simulator_traceback_keeps_state_through_previous_session_inspectable(self):
        raw = FakeV9Reader()
        guarded = V9DiagnosticStopReader(raw, STOP)
        class SeededPortfolio(strategy.Portfolio):
            def __init__(self, stress=0):
                super().__init__(stress)
                self.cash = strategy.D("999300")
                self.positions["s1"] = strategy.Position(
                    "s1", "TEST", date(2019, 2, 28), date(2019, 3, 1),
                    strategy.D("100"), strategy.D("90"), 7, strategy.D("1"),
                    strategy.D("70"), held=3, mark=strategy.D("100"),
                    entry_cost_basis=strategy.D("700"))

        class BaseFeed:
            actions_by_day = {}
            factors = []
            input_hash = None
            row_counts = {}
            quality_context = {}

            def days(self, _start, _end):
                day = date(2019, 3, 5)
                bar = strategy.Bar("s1", day, "TEST", strategy.D("101"),
                                   strategy.D("102"), strategy.D("100"), strategy.D("101.5"))
                yield day, {"s1": bar}, {"s1": {"development_research_eligible": False}}
                guarded.read(STOP, STOP, "prices")

        feed = BaseFeed()
        try:
            with patch.object(strategy, "Portfolio", SeededPortfolio):
                strategy.simulate(feed, [date(2019, 3, 5)])
        except DiagnosticStopBeforeSession as exc:
            frame = preflight._simulate_frame(exc, strategy.simulate)
            self.assertEqual("2019-03-05", frame.f_locals["portfolios"][0].curve[-1]["date"])
            self.assertEqual(7, frame.f_locals["portfolios"][0].positions["s1"].quantity)
            self.assertEqual(4, frame.f_locals["portfolios"][0].positions["s1"].held)
        else:
            self.fail("Expected the diagnostic boundary exception")

    def test_protected_read_is_blocked_without_delegate_access(self):
        raw = FakeV9Reader()
        guarded = V9DiagnosticStopReader(raw, STOP)
        with self.assertRaises(DiagnosticStopBeforeSession):
            guarded.read(date(2023, 1, 3), date(2023, 1, 3), "universe")
        self.assertEqual([], raw.calls)

    def test_frozen_execution_hashes_are_unchanged(self):
        result = preflight.verify_source_freeze()
        self.assertEqual(38, result["frozen_input_count"])


if __name__ == "__main__":
    unittest.main()
