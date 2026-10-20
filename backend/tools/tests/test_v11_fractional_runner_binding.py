import pathlib
import sys
import unittest
from datetime import date

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))

import CrossSectionalRelativeStrengthV1V10Adapter as v10_adapter
import CrossSectionalRelativeStrengthV1V11Adapter as v11_adapter
import DevelopmentSeverityV11Reader as v11_reader
from DevelopmentSeverityV11Reader import ACCESS_END, V11, V11_FINGERPRINT


class V11BindingTest(unittest.TestCase):
    def test_v11_feed_reuses_v10_transformations(self):
        self.assertIs(v11_adapter.V11Feed.days, v10_adapter.V10Feed.days)
        self.assertIs(v11_adapter.V11Feed.__mro__[1], v10_adapter.V10Feed.__mro__[1])
        normalized = pathlib.Path(v11_adapter.__file__).read_text().replace("V11", "V10")
        self.assertEqual(pathlib.Path(v10_adapter.__file__).read_text(), normalized)

    def test_v11_runner_differs_from_v10_only_by_dataset_and_claim_binding(self):
        v10_path = ROOT / "tools/CrossSectionalRelativeStrengthV1V10FractionalRunner.py"
        v11_path = ROOT / "tools/CrossSectionalRelativeStrengthV1V11FractionalRunner.py"
        normalized = v11_path.read_text().replace("V11", "V10")
        normalized = normalized.replace("v11-fractional-rerun-1", "v10-fractional-rerun-1")
        normalized = normalized.replace("v11-fractional-runner-freeze.json", "v10-fractional-runner-freeze.json")
        normalized = normalized.replace("v11-fractional-runner-semantic-diff.json", "v10-fractional-runner-semantic-diff.json")
        normalized = normalized.replace("DevelopmentSeverityV11Reader", "DevelopmentSeverityV10Reader")
        normalized = normalized.replace("V11Feed", "V10Feed")
        normalized = normalized.replace("V11_FINGERPRINT", "V10_FINGERPRINT")
        self.assertEqual(v10_path.read_text(), normalized)

    def test_v11_fingerprint_is_frozen_and_reader_fail_closes(self):
        self.assertEqual("NSE-FREE-DEV-2015-2026-V11", V11)
        self.assertEqual("bd49af4f03d0e1b3f7c22145bd5dab9487004f87afbb317b83e44f62aafbf818",
                         V11_FINGERPRINT)
        v11_reader.validate_range("2015-01-01", ACCESS_END)
        with self.assertRaises(PermissionError):
            v11_reader.validate_range("2023-01-03", "2023-01-03")
        with self.assertRaises(PermissionError):
            v11_reader.validate_range("2025-03-28", "2025-03-28")

    def test_feed_rejects_other_fingerprints(self):
        class Reader:
            fingerprint = "0" * 64

        with self.assertRaises(ValueError):
            v11_adapter.V11Feed(Reader(), [], date(2022, 12, 30))


if __name__ == "__main__":
    unittest.main()
