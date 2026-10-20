import datetime as dt
import unittest
from decimal import Decimal
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from DevelopmentSeverityV6Adapter import adjusted_v6


class V6RunAdapterTest(unittest.TestCase):
    def test_no_action_window_returns_raw_history_without_copying(self):
        raw = [{"security_id": "S1", "trade_date": dt.date(2020, 1, 1), "close": Decimal("100")}]
        self.assertIs(adjusted_v6(raw, [], dt.date(2020, 1, 2)), raw)

    def test_tier1_action_changes_only_pre_ex_bars_after_causal_availability(self):
        raw = [
            {"security_id": "S1", "trade_date": dt.date(2020, 1, 1), "open": Decimal("100"),
             "high": Decimal("101"), "low": Decimal("99"), "close": Decimal("100"), "prev_close": Decimal("98")},
            {"security_id": "S1", "trade_date": dt.date(2020, 1, 2), "open": Decimal("50"),
             "high": Decimal("51"), "low": Decimal("49"), "close": Decimal("50"), "prev_close": Decimal("100")},
        ]
        factor = {"security_id": "S1", "ex_date": dt.date(2020, 1, 2), "first_observed_session": dt.date(2020, 1, 1),
                  "evidence_tier": "TIER_1_OFFICIAL_NSE_PR_BC", "numerator": 1, "denominator": 2}
        before = adjusted_v6(raw, [factor], dt.date(2020, 1, 1))
        self.assertEqual(before, [raw[0]])
        after = adjusted_v6(raw, [factor], dt.date(2020, 1, 2))
        self.assertEqual(after[0]["close"], Decimal("50"))
        self.assertEqual(after[1]["close"], Decimal("50"))
        self.assertEqual(raw[0]["close"], Decimal("100"))

    def test_tier2_action_activates_on_ex_date_without_forged_observation(self):
        raw = [{"security_id": "S2", "trade_date": dt.date(2018, 9, 6), "open": Decimal("100"),
                "high": Decimal("101"), "low": Decimal("99"), "close": Decimal("100"), "prev_close": Decimal("100")}]
        factor = {"security_id": "S2", "ex_date": dt.date(2018, 9, 7), "first_observed_session": None,
                  "evidence_tier": "TIER_2_PRIMARY_SOURCE_FALLBACK", "issuer_approval_date": dt.date(2018, 8, 8),
                  "knowledge_availability": "HISTORICAL_PRIMARY_SOURCE_CONFIRMED", "numerator": 1, "denominator": 5}
        before = adjusted_v6(raw, [factor], dt.date(2018, 9, 6))
        self.assertIs(before, raw)
        after = adjusted_v6(raw, [factor], dt.date(2018, 9, 7))
        self.assertEqual(after[0]["close"], Decimal("20"))
        self.assertIsNone(factor["first_observed_session"])


if __name__ == "__main__":
    unittest.main()
