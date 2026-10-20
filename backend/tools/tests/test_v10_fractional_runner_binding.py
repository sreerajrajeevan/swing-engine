import pathlib
import sys
import unittest
from datetime import date
from unittest.mock import patch

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))

import CrossSectionalRelativeStrengthV1V8Adapter as v8_adapter
import CrossSectionalRelativeStrengthV1V9Adapter as v9_adapter
import CrossSectionalRelativeStrengthV1V10Adapter as v10_adapter
import DevelopmentSeverityV10Reader as v10_reader
from DevelopmentSeverityV10Reader import ACCESS_END, V10, V10_FINGERPRINT


class V10BindingTest(unittest.TestCase):
    def test_v10_adapter_has_same_feed_transformations_as_v9(self):
        self.assertIs(v10_adapter.V10Feed.days, v8_adapter.V8Feed.days)
        self.assertIs(v10_adapter.V10Feed.__mro__[1], v8_adapter.V8Feed)
        v10_source = pathlib.Path(v10_adapter.__file__).read_text().replace("V10", "V9")
        self.assertEqual(pathlib.Path(v9_adapter.__file__).read_text(), v10_source)

    def test_v10_runner_matches_v9_after_only_dataset_binding_normalization(self):
        v9_path = ROOT / "tools/CrossSectionalRelativeStrengthV1V9FractionalRunner.py"
        v10_path = ROOT / "tools/CrossSectionalRelativeStrengthV1V10FractionalRunner.py"
        v9 = v9_path.read_text()
        v10 = v10_path.read_text().replace("V10", "V9")
        v10 = v10.replace(
            "from CrossSectionalRelativeStrengthV1V9Adapter import V9Feed\n", "")
        v10 = v10.replace(
            "feed = V9Feed(reader, sessions, end_day)",
            "feed = frozen_v9.V9Feed(reader, sessions, end_day)")
        v10 = v10.replace(
            "New immutable V9 runner binding the frozen fractional policy to the guarded V9 dataset.",
            "New immutable V9 runner binding only the frozen fractional accounting policy.")
        v10 = v10.replace(
            "cross-sectional-relative-strength-v1-v10-fractional-rerun-1",
            "cross-sectional-relative-strength-v1-v9-fractional-rerun-1")
        v10 = v10.replace("v10-fractional-runner-freeze.json", "v9-fractional-runner-freeze.json")
        v10 = v10.replace("v10-fractional-runner-semantic-diff.json", "v9-fractional-runner-semantic-diff.json")
        self.assertEqual(v9, v10)

    def test_v10_feed_requires_exact_dataset_fingerprint(self):
        class Reader:
            fingerprint = "0" * 64

        with self.assertRaises(ValueError):
            v10_adapter.V10Feed(Reader(), [], date(2022, 12, 30))

    def test_v10_range_keeps_protected_and_end_cutoff_guards(self):
        v10_reader.validate_range("2016-01-01", ACCESS_END)
        with self.assertRaises(PermissionError):
            v10_reader.validate_range("2023-01-03", "2023-01-03")
        with self.assertRaises(PermissionError):
            v10_reader.validate_range("2024-10-30", "2024-10-30")

    def test_v10_fingerprint_and_dataset_identity_are_frozen(self):
        self.assertEqual("NSE-FREE-DEV-2015-2026-V10", V10)
        self.assertEqual("4d25a3d792b934a71f49ba2f81aa8ed7c2392002189df1fc8bf664cd4374cb44",
                         V10_FINGERPRINT)


if __name__ == "__main__":
    unittest.main()
