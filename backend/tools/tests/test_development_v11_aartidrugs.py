import json
import pathlib
import sys
import unittest
from datetime import date

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))

from CorporateActionEvidencePolicyV2 import evaluate_tier2, factor_is_active
from DevelopmentSeverityV11Reader import V11_FINGERPRINT, validate_range, verify_manifest_record


class AartidrugsV11Test(unittest.TestCase):
    def setUp(self):
        self.evidence = json.loads((ROOT / "docs/aartidrugs-2020-bonus-evidence/aartidrugs-2020-bonus-evidence.json").read_text())

    def test_existing_policy_confirms_exact_bonus(self):
        result = evaluate_tier2(self.evidence)
        self.assertEqual("2020-09-30", result["ex_date"])
        self.assertEqual("2020-10-01", result["record_date"])
        self.assertEqual("TIER_2_PRIMARY_SOURCE_FALLBACK", result["evidence_tier"])
        self.assertTrue(result["verification"]["official_isin_continuity_around_ex_date"])

    def test_factor_is_causal_and_exact(self):
        factor = {"ex_date": "2020-09-30", "evidence_tier": "TIER_2_PRIMARY_SOURCE_FALLBACK",
                  "issuer_approval_date": "2020-09-20", "knowledge_availability": "HISTORICAL_PRIMARY_SOURCE_CONFIRMED"}
        self.assertFalse(factor_is_active(factor, date(2020, 9, 29)))
        self.assertTrue(factor_is_active(factor, date(2020, 9, 30)))
        self.assertEqual("1/4", self.evidence["event"]["price_factor"])
        self.assertEqual("4", self.evidence["event"]["share_multiplier"])

    def test_official_prices_keep_same_isin_and_raw_ex_date_bar(self):
        rows = self.evidence["official_price_evidence"]
        self.assertEqual(["INE767A01016"] * 3, [row["fields"]["ISIN"] for row in rows])
        self.assertEqual({"OPEN": "771.3", "HIGH": "771.3", "LOW": "745.75", "CLOSE": "771.3"},
                         self.evidence["validation"]["ex_date_raw_ohlc"])
        self.assertEqual("734.6", self.evidence["validation"]["pre_ex_adjusted_close"])

    def test_v11_manifest_fingerprint_and_protected_reader(self):
        manifest = json.loads((ROOT / "docs/nse-free-dev-2015-2026-v11-manifest.json").read_text())
        record = (manifest["dataset_version"], manifest["dataset_tag"], V11_FINGERPRINT, json.dumps(manifest))
        verify_manifest_record(record)
        with self.assertRaises(PermissionError):
            validate_range("2023-01-03", "2023-12-29")
        with self.assertRaises(PermissionError):
            validate_range("2022-12-30", "2023-01-03")


if __name__ == "__main__":
    unittest.main()
