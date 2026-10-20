import sys
import unittest
from datetime import date
from decimal import Decimal as D
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import CrossSectionalRelativeStrengthV1 as engine
from DevelopmentSeverityV8Reader import validate_range
from ElectiveCorporateActionPolicyV1 import (
    EVENT_CATEGORY, PORTFOLIO_EFFECT, STRATEGY_ELECTION,
    event_record, is_unambiguous_buyback,
)


class ElectiveCorporateActionPolicyV1Test(unittest.TestCase):
    def test_unambiguous_buyback_variants_are_non_mechanical(self):
        for action_type, purpose in (("BUYBACK", "Buy Back"), ("BUYBACK", "BUYBACK"),
                                     ("TENDER BUYBACK", "Tender Buy Back")):
            with self.subTest(purpose=purpose):
                self.assertTrue(is_unambiguous_buyback(action_type, purpose))
        record = event_record(status="CONFIRMED_PRIMARY_EVIDENCE",
                              source_reported_ex_date=date(2019, 3, 5),
                              record_date=date(2019, 3, 6))
        self.assertEqual(record["event_category"], EVENT_CATEGORY)
        self.assertEqual(record["portfolio_effect"], PORTFOLIO_EFFECT)
        self.assertEqual(record["strategy_election"], STRATEGY_ELECTION)
        for field in ("mechanical_effective_date", "price_adjustment_factor", "share_multiplier",
                      "quantity_change", "cash_movement", "realized_pnl"):
            self.assertIsNone(record[field])

    def test_stronger_or_other_elective_events_are_not_reclassified(self):
        for action_type, purpose in (("BUYBACK", "Buy Back with Rights Issue"),
                                     ("BUYBACK", "Buy Back and Split"),
                                     ("RIGHTS", "Rights Issue"),
                                     ("SPLIT", "Face Value Split")):
            with self.subTest(purpose=purpose):
                self.assertFalse(is_unambiguous_buyback(action_type, purpose))

    def test_techm_position_continues_without_buyback_accounting_transaction(self):
        portfolio = engine.Portfolio()
        position = engine.Position("techm-economic-id", "TECHM", date(2019, 2, 28),
                                   date(2019, 3, 1), D("800"), D("780"), 10,
                                   D("16"), D("200"), held=4, mark=D("831.8"))
        portfolio.positions[position.security] = position
        portfolio.cash = D("991984")
        cash_before, realized_before = portfolio.cash, portfolio.realized
        entry_basis, risk, stop, quantity = (position.entry_cost_basis, position.risk,
                                              position.stop, position.quantity)
        mar5 = engine.Bar(position.security, date(2019, 3, 5), "TECHM", D("822.5"),
                          D("824.7"), D("808.05"), D("810"))
        mar6 = engine.Bar(position.security, date(2019, 3, 6), "TECHM", D("812"),
                          D("829.7"), D("812"), D("823.55"))
        self.assertTrue(portfolio.step(mar5.day, {position.security: mar5}, {position.security: True}))
        state_after_mar5 = (position.quantity, position.entry, position.stop, position.risk,
                            position.held, portfolio.cash, portfolio.realized,
                            len(portfolio.entitlement_ledger), len(portfolio.trades))
        self.assertTrue(portfolio.step(mar6.day, {position.security: mar6}, {position.security: True}))
        self.assertEqual((position.quantity, position.entry, position.stop, position.risk),
                         (quantity, D("800"), stop, risk))
        self.assertEqual(position.entry_cost_basis, entry_basis)
        self.assertEqual(position.held, 6)
        self.assertEqual((portfolio.cash, portfolio.realized), (cash_before, realized_before))
        self.assertEqual(portfolio.entitlement_ledger, [])
        self.assertEqual(portfolio.trades, [])
        self.assertEqual(state_after_mar5, (10, D("800"), D("780"), D("200"), 5,
                                             cash_before, realized_before, 0, 0))

    def test_v8_reader_rejects_protected_and_post_cutoff_ranges(self):
        validate_range("2019-03-01", "2019-03-06")
        with self.assertRaises(PermissionError):
            validate_range("2023-01-02", "2023-01-03")
        with self.assertRaises(PermissionError):
            validate_range("2025-03-28", "2025-03-28")
        with self.assertRaises(ValueError):
            validate_range("2020-01-02", "2020-01-01")


if __name__ == "__main__":
    unittest.main()
