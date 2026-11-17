import unittest
from datetime import date, datetime
from zoneinfo import ZoneInfo

from scheduler.gate import evaluate

IST = ZoneInfo("Asia/Kolkata")
SESSIONS = {
    date(2026, 11, 17): "NORMAL",
    date(2026, 11, 18): "NORMAL",
    date(2026, 11, 19): "NORMAL",
    # November 24 is omitted as the official NSE holiday.
    date(2026, 11, 25): "NORMAL",
    date(2026, 11, 26): "NORMAL",
}


def base_env():
    return {
        "GITHUB_REF": "refs/heads/main",
        "GITHUB_EVENT_NAME": "workflow_dispatch",
        "INPUT_OPERATION": "paper-cycle",
        "INPUT_EVALUATION_SESSION": "2026-11-17",
        "INPUT_ATTEMPT_SLOT": "0740",
        "GITHUB_ACTOR": "scheduler-app[bot]",
        "PAPER_SCHEDULER_ACTOR": "scheduler-app[bot]",
        "PAPER_SCHEDULER_ENABLED": "true",
        "GITHUB_RUN_ATTEMPT": "1",
    }


class SchedulerGateTests(unittest.TestCase):
    def test_eligible_preopen_dispatch(self):
        allowed, reason, session = evaluate(base_env(), SESSIONS, datetime(2026, 11, 18, 7, 45, tzinfo=IST))
        self.assertTrue(allowed)
        self.assertEqual(reason, "authorized_prospective_cycle")
        self.assertEqual(session, "2026-11-17")

    def test_workflow_must_not_start_before_its_trigger_slot(self):
        allowed, reason, _ = evaluate(base_env(), SESSIONS, datetime(2026, 11, 18, 7, 39, tzinfo=IST))
        self.assertFalse(allowed)
        self.assertEqual(reason, "trigger_arrived_outside_slot_window")

    def test_strict_0915_cutoff(self):
        allowed, reason, _ = evaluate(base_env(), SESSIONS, datetime(2026, 11, 18, 9, 15, tzinfo=IST))
        self.assertFalse(allowed)
        self.assertEqual(reason, "preopen_cutoff_passed")

    def test_weekend_is_skipped(self):
        env = base_env()
        env["INPUT_EVALUATION_SESSION"] = "2026-11-19"
        allowed, reason, _ = evaluate(env, SESSIONS, datetime(2026, 11, 21, 7, 45, tzinfo=IST))
        self.assertFalse(allowed)
        self.assertEqual(reason, "not_normal_nse_session")

    def test_official_holiday_is_skipped(self):
        env = base_env()
        env["INPUT_EVALUATION_SESSION"] = "2026-11-19"
        allowed, reason, _ = evaluate(env, SESSIONS, datetime(2026, 11, 24, 7, 45, tzinfo=IST))
        self.assertFalse(allowed)
        self.assertEqual(reason, "not_normal_nse_session")

    def test_wrong_previous_session_never_backfills(self):
        env = base_env()
        env["INPUT_EVALUATION_SESSION"] = "2026-11-16"
        allowed, reason, _ = evaluate(env, SESSIONS, datetime(2026, 11, 18, 7, 45, tzinfo=IST))
        self.assertFalse(allowed)
        self.assertEqual(reason, "evaluation_session_mismatch")

    def test_actor_or_scheduler_gate_must_match(self):
        env = base_env()
        env["GITHUB_ACTOR"] = "human-user"
        allowed, reason, _ = evaluate(env, SESSIONS, datetime(2026, 11, 18, 7, 45, tzinfo=IST))
        self.assertFalse(allowed)
        self.assertEqual(reason, "unauthorized_dispatch_actor")
        env = base_env()
        env["PAPER_SCHEDULER_ENABLED"] = "false"
        allowed, reason, _ = evaluate(env, SESSIONS, datetime(2026, 11, 18, 7, 45, tzinfo=IST))
        self.assertFalse(allowed)
        self.assertEqual(reason, "scheduler_disabled")

    def test_workflow_rerun_is_denied(self):
        env = base_env()
        env["GITHUB_RUN_ATTEMPT"] = "2"
        allowed, reason, _ = evaluate(env, SESSIONS, datetime(2026, 11, 18, 7, 45, tzinfo=IST))
        self.assertFalse(allowed)
        self.assertEqual(reason, "workflow_rerun_denied")

    def test_manual_dry_run_does_not_need_trading_authorization(self):
        env = base_env()
        env["INPUT_OPERATION"] = "dry-run"
        env["GITHUB_ACTOR"] = "human-user"
        env["PAPER_SCHEDULER_ENABLED"] = "false"
        allowed, reason, _ = evaluate(env, SESSIONS, datetime(2026, 11, 18, 12, 0, tzinfo=IST))
        self.assertTrue(allowed)
        self.assertEqual(reason, "read_only_dry_run")


if __name__ == "__main__":
    unittest.main()
