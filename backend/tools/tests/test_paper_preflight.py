import importlib.util
import unittest
from datetime import date, datetime
from pathlib import Path
from zoneinfo import ZoneInfo

SCRIPT = Path(__file__).parents[1] / "paper_preflight.py"
spec = importlib.util.spec_from_file_location("paper_preflight", SCRIPT)
paper_preflight = importlib.util.module_from_spec(spec)
spec.loader.exec_module(paper_preflight)


class PaperPreflightTest(unittest.TestCase):
    def setUp(self):
        self.sessions = {date(2026, 10, 19): "NORMAL", date(2026, 10, 20): "NORMAL", date(2026, 10, 22): "NORMAL"}

    def test_prior_completed_session_is_selected_before_open(self):
        now = datetime(2026, 10, 20, 9, 14, 59, tzinfo=ZoneInfo("Asia/Kolkata"))
        self.assertEqual(date(2026, 10, 19), paper_preflight.prospective_evaluation_session(self.sessions, now))

    def test_cutoff_is_strict_at_0915(self):
        now = datetime(2026, 10, 20, 9, 15, tzinfo=ZoneInfo("Asia/Kolkata"))
        with self.assertRaisesRegex(ValueError, "PAPER_CUTOFF"):
            paper_preflight.prospective_evaluation_session(self.sessions, now)

    def test_nse_holiday_is_rejected(self):
        now = datetime(2026, 10, 21, 8, 0, tzinfo=ZoneInfo("Asia/Kolkata"))
        with self.assertRaisesRegex(ValueError, "NSE_NON_TRADING_DAY"):
            paper_preflight.prospective_evaluation_session(self.sessions, now)

    def test_special_session_without_frozen_open_is_rejected(self):
        sessions = {**self.sessions, date(2026, 10, 21): "SPECIAL"}
        now = datetime(2026, 10, 21, 8, 0, tzinfo=ZoneInfo("Asia/Kolkata"))
        with self.assertRaisesRegex(ValueError, "NSE_SPECIAL_SESSION_UNSUPPORTED"):
            paper_preflight.prospective_evaluation_session(sessions, now)

    def test_november_9_blocks_muhurat_but_november_11_uses_november_9(self):
        sessions = {
            date(2026, 11, 6): "NORMAL",
            date(2026, 11, 8): "SPECIAL",
            date(2026, 11, 9): "NORMAL",
            date(2026, 11, 11): "NORMAL",
        }
        monday = datetime(2026, 11, 9, 8, 30, tzinfo=ZoneInfo("Asia/Kolkata"))
        with self.assertRaisesRegex(ValueError, "NSE_PREVIOUS_SPECIAL_SESSION_UNSUPPORTED"):
            paper_preflight.prospective_evaluation_session(sessions, monday)

        wednesday = datetime(2026, 11, 11, 8, 30, tzinfo=ZoneInfo("Asia/Kolkata"))
        self.assertEqual(date(2026, 11, 9),
                         paper_preflight.prospective_evaluation_session(sessions, wednesday))

if __name__ == "__main__":
    unittest.main()
