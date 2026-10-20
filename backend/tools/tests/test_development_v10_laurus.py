import csv
import hashlib
import io
import json
import sys
import unittest
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))

from BuildDevelopmentV10 import load_and_validate_evidence
from CorporateActionEvidencePolicyV2 import evaluate_tier2
from DevelopmentSeverityV10Reader import validate_range


class LaurusV10EvidenceTest(unittest.TestCase):
    def test_split_and_continuity_pass_frozen_policies(self):
        _, action, _, continuity = load_and_validate_evidence()
        self.assertEqual(action["ex_date"], "2020-09-29")
        self.assertEqual(action["record_date"], "2020-09-30")
        self.assertEqual(action["evidence_tier"], "TIER_2_PRIMARY_SOURCE_FALLBACK")
        self.assertEqual(continuity.effective_session.isoformat(), "2020-09-30")
        self.assertEqual(continuity.old_isin, "INE947Q01010")
        self.assertEqual(continuity.new_isin, "INE947Q01028")

    def test_exact_split_factor_and_raw_bhavcopy_rows(self):
        policy = json.loads((ROOT / "docs/corporate-action-evidence-v2/lauruslabs-2020-split-policy-evidence.json").read_text())
        validated = evaluate_tier2(policy)
        self.assertEqual(policy["event"]["share_multiplier"], "5")
        self.assertEqual(policy["event"]["price_factor"], "1/5")
        self.assertEqual(validated["verification"]["price_ratio_used_to_infer_action"], False)
        evidence = json.loads((ROOT / "docs/lauruslabs-2020-split-evidence/lauruslabs-2020-split-evidence.json").read_text())
        for item in evidence["official_price_evidence"]:
            archive = ROOT / "docs/lauruslabs-2020-split-evidence/official-bhavcopies" / item["archive_filename"]
            self.assertEqual(hashlib.sha256(archive.read_bytes()).hexdigest(), item["archive_sha256"])
            with zipfile.ZipFile(archive) as zf:
                member = zf.read(item["member_filename"])
                self.assertEqual(hashlib.sha256(member).hexdigest(), item["member_sha256"])
                rows = list(csv.DictReader(io.StringIO(member.decode("utf-8-sig"))))
                matches = [r for r in rows if r["SYMBOL"] == "LAURUSLABS" and r["SERIES"] == "EQ"]
                self.assertEqual(len(matches), 1)
                raw = item["raw_row"]
                self.assertEqual(hashlib.sha256(raw.encode()).hexdigest(), item["row_sha256"])
                self.assertEqual(matches[0]["ISIN"], item["fields"]["ISIN"])
                self.assertEqual(matches[0]["OPEN"], item["fields"]["OPEN"])

    def test_v10_guard_rejects_protected_and_future_ranges(self):
        with self.assertRaises(PermissionError):
            validate_range("2023-01-03", "2023-01-03")
        with self.assertRaises(PermissionError):
            validate_range("2025-03-28", "2025-03-28")


if __name__ == "__main__":
    unittest.main()
