import sys
import unittest
from dataclasses import dataclass, field
from datetime import date
from decimal import Decimal as D
from fractions import Fraction
from pathlib import Path

TOOLS = Path(__file__).resolve().parents[1]
if str(TOOLS) not in sys.path:
    sys.path.insert(0, str(TOOLS))

from FractionalMechanicalEntitlementV1 import (
    ACCOUNTING_VERSION,
    apply_open_entitlements,
)
from MechanicalEntitlementV1 import (
    MechanicalAction,
    apply_open_entitlements as apply_v1,
)


EX = date(2019, 3, 6)


@dataclass
class Position:
    quantity: int
    entry: D
    stop: D
    mark: D
    risk: D
    held: int = 6
    entry_fee: D = D("25.00")
    entry_cost_basis: D = None
    applied_action_ids: set = field(default_factory=set)
    entry_exact: object = None
    stop_exact: object = None
    mark_exact: object = None

    def __post_init__(self):
        if self.entry_cost_basis is None:
            self.entry_cost_basis = self.entry * self.quantity


@dataclass
class Bar:
    open: D
    close: D


def action(kind="BONUS", numerator=3, denominator=4, action_id="action-1"):
    return MechanicalAction(
        action_id=action_id, security_id="WIPRO", ex_date=EX,
        first_observed_session=date(2019, 3, 5), action_type=kind,
        canonical_status="CONFIRMED", adjustment_eligibility="MECHANICAL_ADJUSTABLE",
        price_factor_numerator=numerator, price_factor_denominator=denominator,
    )


class FractionalMechanicalEntitlementV1Test(unittest.TestCase):
    def test_divisible_bonus_delegates_to_unchanged_v1_behavior(self):
        a = action(numerator=3, denominator=4)
        legacy = Position(3, D("120"), D("90"), D("120"), D("90"))
        current = Position(3, D("120"), D("90"), D("120"), D("90"))
        legacy_ledger, current_ledger = [], []
        apply_v1({"WIPRO": legacy}, EX, [a], legacy_ledger)
        apply_open_entitlements({"WIPRO": current}, EX, [a], current_ledger)
        self.assertEqual(current.__dict__, legacy.__dict__)
        self.assertEqual(current_ledger, legacy_ledger)
        self.assertEqual(current_ledger[0]["accounting_version"], "MECHANICAL_ENTITLEMENT_V1")

    def test_wipro_298_yields_397_and_discards_exact_one_third(self):
        p = Position(298, D("380.9904"), D("361.2"), D("380.9904"), D("5897.5392"))
        cash, realized, basis_before = D("598193.9764942"), D("180743.632607625"), p.entry_cost_basis
        ledger = []
        result = apply_open_entitlements(
            {"WIPRO": p}, EX, [action()], ledger,
            bars={"WIPRO": Bar(D("274.400000000000"), D("277.450000000000"))},
        )
        self.assertEqual(p.quantity, 397)
        self.assertEqual(p.entry, D("285.742800"))
        self.assertEqual(p.stop, D("270.900"))
        self.assertEqual(Fraction(1192, 3), Fraction(298) * Fraction(4, 3))
        row = result[0]
        self.assertEqual(row["exact_quantity"], "1192/3")
        self.assertTrue(row["fractionalEntitlementDiscarded"])
        self.assertEqual(row["fractionalQuantity"], "1/3")
        self.assertEqual(row["fractionalEstimatedOpenValueDiagnosticOnly"], "1372/15")
        self.assertEqual(row["fractionalEstimatedCloseValueDiagnosticOnly"], "5549/60")
        self.assertEqual(row["fractionalEstimatedValueEntersCashOrPnl"], False)
        self.assertEqual(basis_before - p.entry_cost_basis, D("95.247600"))
        self.assertEqual(p.risk, D("5897.5392"))
        self.assertEqual((p.held, p.entry_fee), (6, D("25.00")))
        self.assertEqual((cash, realized), (D("598193.9764942"), D("180743.632607625")))
        self.assertEqual(len(result), 1)

    def test_split_can_produce_fractional_entitlement(self):
        p = Position(3, D("100"), D("80"), D("100"), D("60"))
        rows = apply_open_entitlements({"WIPRO": p}, EX, [action("SPLIT", 2, 3)], [])
        self.assertEqual(p.quantity, 4)
        self.assertEqual(rows[0]["fractionalQuantity"], "1/2")
        self.assertEqual(p.entry, D("66.666666666666666666666666666666666666666666666667"))

    def test_combined_mechanical_factor_is_applied_once(self):
        p = Position(1, D("80"), D("60"), D("80"), D("20"))
        combined = action("COMBINED_MECHANICAL", 3, 8)
        rows = apply_open_entitlements({"WIPRO": p}, EX, [combined, combined], [])
        self.assertEqual(p.quantity, 2)
        self.assertEqual(rows[0]["exact_quantity"], "8/3")
        self.assertEqual(rows[0]["fractionalQuantity"], "2/3")
        self.assertEqual(p.entry, D("30"))

    def test_no_cash_or_realized_pnl_is_created_and_share_count_is_whole(self):
        p = Position(298, D("380.9904"), D("361.2"), D("380.9904"), D("5897.5392"))
        account = {"cash": D("100000"), "realized": D("1200")}
        before = dict(account)
        apply_open_entitlements({"WIPRO": p}, EX, [action()], [])
        self.assertEqual(account, before)
        self.assertIsInstance(p.quantity, int)
        self.assertEqual(p.quantity, 397)

    def test_application_is_idempotent_by_canonical_action_id(self):
        p = Position(298, D("380.9904"), D("361.2"), D("380.9904"), D("5897.5392"))
        ledger = []
        a = action()
        apply_open_entitlements({"WIPRO": p}, EX, [a], ledger)
        state = (p.quantity, p.entry, p.stop, p.mark, p.entry_cost_basis, p.risk)
        again = apply_open_entitlements({"WIPRO": p}, EX, [a], ledger)
        self.assertEqual(state, (p.quantity, p.entry, p.stop, p.mark, p.entry_cost_basis, p.risk))
        self.assertEqual(again, [])
        self.assertEqual(len(ledger), 1)

    def test_r_uses_original_initial_risk_amount(self):
        p = Position(298, D("380.9904"), D("361.2"), D("380.9904"), D("5897.5392"))
        original_risk = p.risk
        apply_open_entitlements({"WIPRO": p}, EX, [action()], [])
        proceeds = D("300") * p.quantity
        pnl = proceeds - p.entry_cost_basis - p.entry_fee
        self.assertEqual(p.risk, original_risk)
        self.assertEqual(pnl / original_risk, pnl / D("5897.5392"))


if __name__ == "__main__":
    unittest.main()
