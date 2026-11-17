from __future__ import annotations

import sys
import unittest
from datetime import datetime, timezone
from pathlib import Path
from zoneinfo import ZoneInfo

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from first_paper_cycle_gate import GateError, decide  # noqa: E402

NSE = ZoneInfo("Asia/Kolkata")


def local_time(hour: int, minute: int, second: int = 0) -> datetime:
    return datetime(2026, 11, 17, hour, minute, second, tzinfo=NSE)


class FirstPaperCycleGateTest(unittest.TestCase):
    def test_workflow_is_dispatch_only_and_exposes_safe_dry_run(self):
        repository_root = Path(__file__).resolve().parents[3]
        workflow_path = repository_root / ".github/workflows/paper-cycle.yml"
        workflow = workflow_path.read_text(encoding="utf-8")
        self.assertIn("workflow_dispatch:", workflow)
        self.assertIn("- dry-run", workflow)
        self.assertIn("- paper-cycle", workflow)
        self.assertNotIn("schedule:\n", workflow)
        self.assertFalse((repository_root / ".github/workflows/first-paper-cycle-once.yml").exists())
        scheduler = (repository_root / "scheduler/wrangler.jsonc").read_text(encoding="utf-8")
        self.assertIn('"10 2 * * 1-5"', scheduler)
        self.assertIn('"40 2 * * 1-5"', scheduler)
        self.assertIn('"10 3 * * 1-5"', scheduler)

    def test_scheduled_authorized_cycle_is_allowed_at_0747_ist(self):
        decision = decide(
            event="schedule",
            branch="main",
            enabled="true",
            confirmed="",
            run_attempt="1",
            now=local_time(7, 40),
        )
        self.assertTrue(decision.allowed)

    def test_unset_or_false_activation_is_a_noop(self):
        for value in ("", "false", "TRUE"):
            with self.subTest(value=value):
                decision = decide(
                    event="schedule",
                    branch="main",
                    enabled=value,
                    confirmed="",
                    run_attempt="1",
                    now=local_time(7, 40),
                )
                self.assertFalse(decision.allowed)

    def test_manual_dispatch_without_confirmation_is_unsupported(self):
        decision = decide(
            event="workflow_dispatch",
            branch="main",
            enabled="true",
            confirmed="false",
            run_attempt="1",
            now=local_time(7, 40),
        )
        self.assertFalse(decision.allowed)
        self.assertEqual(decision.reason, "unsupported_trigger")

    def test_manual_dispatch_is_rejected_even_with_confirmation(self):
        decision = decide(
            event="workflow_dispatch",
            branch="main",
            enabled="true",
            confirmed="true",
            run_attempt="1",
            now=local_time(9, 14, 59),
        )
        self.assertFalse(decision.allowed)
        self.assertEqual(decision.reason, "unsupported_trigger")

    def test_exact_0915_cutoff_is_rejected(self):
        with self.assertRaisesRegex(GateError, "FIRST_CYCLE_LATE"):
            decide(
                event="schedule",
                branch="main",
                enabled="true",
                confirmed="",
                run_attempt="1",
                now=local_time(9, 15),
            )

    def test_later_date_is_rejected_even_if_cron_repeats_next_year(self):
        with self.assertRaisesRegex(GateError, "FIRST_CYCLE_WRONG_DATE"):
            decide(
                event="schedule",
                branch="main",
                enabled="true",
                confirmed="",
                run_attempt="1",
                now=datetime(2027, 11, 17, 2, 17, tzinfo=timezone.utc),
            )

    def test_wrong_branch_is_rejected(self):
        with self.assertRaisesRegex(GateError, "FIRST_CYCLE_WRONG_BRANCH"):
            decide(
                event="schedule",
                branch="build-with-ai",
                enabled="true",
                confirmed="true",
                run_attempt="1",
                now=local_time(7, 40),
            )

    def test_github_rerun_attempt_is_rejected(self):
        with self.assertRaisesRegex(GateError, "FIRST_CYCLE_RERUN_BLOCKED"):
            decide(
                event="schedule",
                branch="main",
                enabled="true",
                confirmed="",
                run_attempt="2",
                now=local_time(7, 40),
            )

    def test_target_time_is_interpreted_in_ist(self):
        utc = datetime(2026, 11, 17, 2, 17, tzinfo=timezone.utc)
        decision = decide(
            event="schedule",
            branch="main",
            enabled="true",
            confirmed="",
            run_attempt="1",
            now=utc,
        )
        self.assertTrue(decision.allowed)

    def test_naive_clock_is_rejected(self):
        with self.assertRaisesRegex(GateError, "FIRST_CYCLE_CLOCK_INVALID"):
            decide(
                event="schedule",
                branch="main",
                enabled="true",
                confirmed="",
                run_attempt="1",
                now=datetime(2026, 11, 16, 7, 40),
            )


if __name__ == "__main__":
    unittest.main()
