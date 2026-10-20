import sys
import unittest
from decimal import Decimal
from pathlib import Path

TOOLS = Path(__file__).resolve().parents[1]
if str(TOOLS) not in sys.path:
    sys.path.insert(0, str(TOOLS))

import CrossSectionalRelativeStrengthV1V9FractionalRunner as runner
import CrossSectionalRelativeStrengthV1V9Runner as base_runner
import CrossSectionalRelativeStrengthV1 as strategy
from V9WiproEntitlementPreflightV2 import verify_source_freeze


class DummyFeed:
    quality_context = {}


class V9FractionalRunnerTest(unittest.TestCase):
    def test_frozen_strategy_parameters_costs_and_dataset_are_unchanged(self):
        protocol, _, calendar, versions = runner.validate_static_wiring()
        self.assertEqual(protocol["parameters"], strategy.PARAMETERS)
        self.assertEqual(protocol["costs"], strategy.COSTS)
        self.assertEqual(strategy.FP, protocol["dataset_fingerprint"])
        self.assertEqual(base_runner.PROTOCOL_FINGERPRINT,
                         runner.EXPECTED_STRATEGY_FINGERPRINT)
        self.assertEqual("FRACTIONAL_MECHANICAL_ENTITLEMENT_V1",
                         versions["execution_accounting"])
        self.assertEqual(strategy.ACCOUNTING_VERSION, "MECHANICAL_ENTITLEMENT_V1")
        self.assertTrue(calendar["calendar_sha256"])

    def test_binding_changes_only_accounting_globals_and_restores_them(self):
        old_apply = strategy.apply_open_entitlements
        old_version = strategy.ACCOUNTING_VERSION
        old_step = strategy.Portfolio.step
        with runner._bind_fractional_accounting(object(), DummyFeed()):
            self.assertIs(strategy.apply_open_entitlements,
                          runner.fractional_accounting.apply_open_entitlements)
            self.assertEqual(strategy.ACCOUNTING_VERSION,
                             "FRACTIONAL_MECHANICAL_ENTITLEMENT_V1")
        self.assertIs(strategy.apply_open_entitlements, old_apply)
        self.assertEqual(strategy.ACCOUNTING_VERSION, old_version)
        self.assertIs(strategy.Portfolio.step, old_step)

    def test_base_38_execution_inputs_remain_byte_identical(self):
        verified = verify_source_freeze()
        self.assertEqual(38, verified["frozen_input_count"])

    def test_reporting_helpers_calculate_concentration_and_sharpe(self):
        trades = [
            {"security_id": "a", "pnl": Decimal("10")},
            {"security_id": "b", "pnl": Decimal("5")},
            {"security_id": "a", "pnl": Decimal("5")},
            {"security_id": "c", "pnl": Decimal("-2")},
        ]
        concentration = runner._concentration(trades)
        self.assertEqual(["a", "b"], concentration["top_2"]["securities"])
        self.assertEqual("15", concentration["top_1"]["net_pnl"])
        curve = [{"equity": Decimal(v)} for v in (100, 102, 101, 104, 105)]
        self.assertIsNotNone(runner._sharpe(curve))


if __name__ == "__main__":
    unittest.main()
