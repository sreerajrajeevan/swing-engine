import unittest
from datetime import date
from decimal import Decimal

from DevelopmentSeverityV6Reader import adjusted_history


class DevelopmentV6ReaderTest(unittest.TestCase):
    def setUp(self):
        self.raw = [
            {"trade_date": date(2018, 9, 6), "open": Decimal("1645.5"), "high": Decimal("1690.45"),
             "low": Decimal("1622.2"), "close": Decimal("1676.15"), "prev_close": Decimal("1643.45")},
            {"trade_date": date(2018, 9, 7), "open": Decimal("343"), "high": Decimal("349.7"),
             "low": Decimal("320"), "close": Decimal("326.3"), "prev_close": Decimal("1676.15")},
        ]
        self.factor = {"action_id": "target", "security_id": "security", "ex_date": date(2018, 9, 7),
                       "first_observed_session": None, "numerator": 1, "denominator": 5,
                       "evidence_tier": "TIER_2_PRIMARY_SOURCE_FALLBACK",
                       "issuer_approval_date": date(2018, 8, 8),
                       "knowledge_availability": "HISTORICAL_PRIMARY_SOURCE_CONFIRMED"}

    def test_pre_ex_asof_returns_unadjusted_prices(self):
        rows = adjusted_history(self.raw, [self.factor], "2018-09-06")
        self.assertEqual(1, len(rows))
        self.assertEqual(Decimal("1676.15"), rows[0]["close"])
        self.assertEqual(Decimal("1676.15"), self.raw[0]["close"])

    def test_ex_date_asof_adjusts_only_pre_ex_history_and_preserves_raw(self):
        rows = adjusted_history(self.raw, [self.factor], "2018-09-07")
        self.assertEqual(Decimal("335.23"), rows[0]["close"])
        self.assertEqual(Decimal("343"), rows[1]["open"])
        self.assertEqual(Decimal("349.7"), rows[1]["high"])
        self.assertEqual(Decimal("320"), rows[1]["low"])
        self.assertEqual(Decimal("326.3"), rows[1]["close"])
        self.assertEqual(Decimal("1676.15"), rows[1]["prev_close"])
        self.assertEqual(Decimal("1676.15"), self.raw[0]["close"])

    def test_tier2_action_cannot_adjust_before_ex_date(self):
        rows = adjusted_history(self.raw[:1], [self.factor], "2018-09-06")
        self.assertEqual(self.raw[0], rows[0])


if __name__ == "__main__":
    unittest.main()
