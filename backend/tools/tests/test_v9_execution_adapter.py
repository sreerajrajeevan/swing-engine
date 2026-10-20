import hashlib
import json
import pathlib
import sys
from fractions import Fraction
import unittest
from datetime import date
from unittest.mock import patch

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))

import CrossSectionalRelativeStrengthV1 as strategy
import CrossSectionalRelativeStrengthV1V8Adapter as v8_adapter
import CrossSectionalRelativeStrengthV1V9Adapter as v9_adapter
import CrossSectionalRelativeStrengthV1V9Runner as runner
import DevelopmentSeverityV8Reader as v8_reader
import DevelopmentSeverityV9Reader as v9_reader
from DevelopmentSeverityV9Reader import ACCESS_END, V9, V9_FINGERPRINT
from MechanicalEntitlementV1 import ACCOUNTING_VERSION


class _Column:
    def __init__(self, name):
        self.name = name


class _FakeCursor:
    def __init__(self, manifest, factors):
        self.manifest = manifest
        self.factors = factors
        self.description = []
        self._one = None
        self._all = []
        self.sql = ""

    def __enter__(self):
        return self

    def __exit__(self, *_args):
        return False

    def execute(self, sql, _parameters=None):
        self.sql = sql
        if "nse_free_development_v9_manifest" in sql:
            self._one = self.manifest
        elif "nse_free_development_v9_factors" in sql:
            self.description = [_Column(k) for k in self.factors[0]] if self.factors else []
            self._all = [tuple(row.values()) for row in self.factors]
        else:
            self.description = []
            self._all = []

    def fetchone(self):
        return self._one

    def fetchall(self):
        return self._all


class _FakeConnection:
    def __init__(self, manifest, factors):
        self.manifest = manifest
        self.factors = factors
        self.closed = False
        self.queries = []

    def cursor(self):
        cursor = _FakeCursor(self.manifest, self.factors)
        self.queries.append(cursor)
        return cursor

    def commit(self):
        pass

    def close(self):
        self.closed = True


class V9ExecutionAdapterTest(unittest.TestCase):
    def test_exact_v9_manifest_fingerprint_is_required(self):
        manifest = {"dataset_version": V9, "dataset_tag": "DEVELOPMENT_ONLY",
                    "development_accessible_through": ACCESS_END,
                    "corporate_action_evidence_policy_version": "CORPORATE_ACTION_EVIDENCE_V2",
                    "corporate_action_evidence_policy_sha256": hashlib.sha256(
                        pathlib.Path(v9_reader.evidence_policy.__file__).read_bytes()).hexdigest()}
        with patch.object(v9_reader, "digest", return_value=V9_FINGERPRINT):
            self.assertEqual(manifest, v9_reader.verify_manifest_record(
                (V9, "DEVELOPMENT_ONLY", V9_FINGERPRINT, json.dumps(manifest))))
        with patch.object(v9_reader, "digest", return_value=V9_FINGERPRINT):
            with self.assertRaises(ValueError):
                v9_reader.verify_manifest_record((V9, "DEVELOPMENT_ONLY", "0" * 64, json.dumps(manifest)))

    def test_protected_dates_remain_inaccessible(self):
        with self.assertRaises(PermissionError):
            v9_reader.validate_range("2023-01-03", "2023-01-03")

    def test_v9_feed_exposes_wipro_action_from_v9_factors(self):
        action = {
            "action_id": "169dc532-be65-5345-80d5-7ca359b71436",
            "security_id": "5c3640ca-0a1e-4243-a0ae-ee6f50c88d6e",
            "ex_date": date(2019, 3, 6), "first_observed_session": None,
            "numerator": 3, "denominator": 4,
            "evidence_tier": "TIER_2_PRIMARY_SOURCE_FALLBACK",
            "issuer_approval_date": date(2019, 2, 22),
            "knowledge_availability": "HISTORICAL_PRIMARY_SOURCE_CONFIRMED",
            "share_multiplier_numerator": 4, "share_multiplier_denominator": 3,
            "price_factor_numerator": 3, "price_factor_denominator": 4,
        }

        manifest = {"dataset_version": V9, "dataset_tag": "DEVELOPMENT_ONLY",
                    "development_accessible_through": ACCESS_END,
                    "corporate_action_evidence_policy_version": "CORPORATE_ACTION_EVIDENCE_V2",
                    "corporate_action_evidence_policy_sha256": hashlib.sha256(
                        pathlib.Path(v9_reader.evidence_policy.__file__).read_bytes()).hexdigest()}
        conn = _FakeConnection((V9, "DEVELOPMENT_ONLY", V9_FINGERPRINT, json.dumps(manifest)), [action])
        with patch.object(v9_reader, "digest", return_value=V9_FINGERPRINT), \
                patch.object(v9_reader, "connect", return_value=conn):
            reader = v9_reader.DevelopmentSeverityV9Reader("unused")
            feed = v9_adapter.V9Feed(reader, [], date(2022, 12, 30))
            self.assertEqual([action], reader.factors(date(2022, 12, 30)))
        self.assertEqual([action["action_id"]], [a.action_id for a in feed.actions_by_day[date(2019, 3, 6)]])
        self.assertEqual((3, 4), (feed.actions_by_day[date(2019, 3, 6)][0].price_factor.numerator,
                                 feed.actions_by_day[date(2019, 3, 6)][0].price_factor.denominator))
        self.assertEqual(Fraction(4, 3), feed.actions_by_day[date(2019, 3, 6)][0].share_multiplier)
        self.assertEqual("5c3640ca-0a1e-4243-a0ae-ee6f50c88d6e",
                         feed.actions_by_day[date(2019, 3, 6)][0].security_id)
        self.assertEqual("TIER_2_PRIMARY_SOURCE_FALLBACK",
                         feed.actions_by_day[date(2019, 3, 6)][0].evidence_tier)
        self.assertTrue(any("nse_free_development_v9_factors" in cursor.sql for cursor in conn.queries))

    def test_v9_feed_requires_exact_dataset_binding(self):
        class Reader:
            fingerprint = "0" * 64

        with self.assertRaises(ValueError):
            v9_adapter.V9Feed(Reader(), [], date(2022, 12, 30))

    def test_v8_feed_iteration_is_inherited_unchanged(self):
        self.assertIs(v9_adapter.V9Feed.days, v8_adapter.V8Feed.days)
        self.assertIs(v9_adapter.V9Feed.__mro__[1], v8_adapter.V8Feed)

    def test_frozen_strategy_execution_inputs_are_unchanged(self):
        self.assertEqual("298e702ac792c743375813c636e877bbcb5b0d49d4821617597d44b622060e0d",
                         runner.PROTOCOL_FINGERPRINT)
        self.assertEqual("CROSS_SECTIONAL_RELATIVE_STRENGTH_V1", strategy.STRATEGY)
        self.assertEqual("MECHANICAL_ENTITLEMENT_V1", ACCOUNTING_VERSION)
        self.assertEqual("8a5dd0631565b615900246d07e8c68b38647a944c7291a574fd2cfbeaf788c17",
                         hashlib.sha256((ROOT / "tools/MechanicalEntitlementV1.py").read_bytes()).hexdigest())
        self.assertEqual("84b8ea4143048c47d8a2306641cd6bf16428e881cf195707aa6a33bd73e453aa",
                         hashlib.sha256((ROOT / "tools/CrossSectionalRelativeStrengthV1.py").read_bytes()).hexdigest())
        protocol, _sessions, calendar_manifest, versions = runner.validate_static_wiring()
        self.assertEqual(strategy.PARAMETERS, protocol["parameters"])
        self.assertEqual(strategy.COSTS, protocol["costs"])
        self.assertEqual(protocol["calendar_sha256"], calendar_manifest["calendar_sha256"])
        self.assertEqual("SECURITY_CONTINUITY_EVIDENCE_V1", versions["identity_continuity"])

    def test_opening_feed_does_not_start_strategy(self):
        class Reader:
            fingerprint = V9_FINGERPRINT

            def factors(self, _as_of):
                return []

            def close(self):
                pass

        with patch.object(runner, "validate_static_wiring",
                          return_value=({}, [], {}, {})), \
                patch.object(runner, "DevelopmentSeverityV9Reader", return_value=Reader()), \
                patch.object(strategy, "simulate") as simulate:
            _reader, feed, _sessions = runner.open_v9_feed("unused", "2022-12-30")
            self.assertIsInstance(feed, v9_adapter.V9Feed)
            simulate.assert_not_called()

    def test_runner_default_is_wiring_only(self):
        with patch.object(runner.sys, "argv", ["CrossSectionalRelativeStrengthV1V9Runner.py"]), \
                patch.object(runner, "validate_static_wiring", return_value=(
                    {}, [], {"calendar_sha256": "calendar-hash"}, {"versions": "frozen"})), \
                patch.object(strategy, "simulate") as simulate:
            runner.main()
            simulate.assert_not_called()

    def test_v8_reader_binding_remains_unchanged(self):
        self.assertEqual("NSE-FREE-DEV-2015-2026-V8", v8_reader.V8)
        self.assertIn("SET ROLE nse_free_dev_v8_reader",
                      v8_reader.DevelopmentSeverityV8Reader.__init__.__code__.co_consts)
        self.assertEqual(
            "4586ab095b97b8d7f748079011ddab932b57611ca086168bb416062cd954d79f",
            hashlib.sha256((ROOT / "tools/DevelopmentSeverityV8Reader.py").read_bytes()).hexdigest())

    def test_machine_readable_diff_audit_has_only_v9_binding_differences(self):
        report = json.loads((ROOT / "docs/research-source-freezes/v8-v9-execution-adapter-diff.json").read_text())
        self.assertEqual("NO_SEMANTIC_DRIFT", report["status"])
        self.assertEqual([], report["forbidden_semantic_differences"])
        self.assertTrue(report["unchanged_execution_invariants"]["feed_iteration"]["same_implementation"])
        self.assertFalse(report["strategy_was_run"])


if __name__ == "__main__":
    unittest.main()
