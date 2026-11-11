#!/usr/bin/env python3
"""Fail-closed activation gate for the one-time 2026-11-13 paper cycle."""

from __future__ import annotations

import argparse
import os
import sys
from dataclasses import dataclass
from datetime import date, datetime, time, timezone
from pathlib import Path
from zoneinfo import ZoneInfo

NSE_ZONE = ZoneInfo("Asia/Kolkata")
TARGET_DATE = date(2026, 11, 13)
EXPECTED_EVALUATION_SESSION = date(2026, 11, 12)
OPEN_CUTOFF = time(9, 15)


class GateError(ValueError):
    """An authorized attempt is outside its allowed date/time/run boundary."""


@dataclass(frozen=True)
class Decision:
    allowed: bool
    reason: str


def decide(
    *,
    event: str,
    branch: str,
    enabled: str,
    confirmed: str,
    run_attempt: str,
    now: datetime,
) -> Decision:
    """Return a no-op decision when not authorized, otherwise fail closed."""
    if enabled != "true":
        return Decision(False, "explicit_activation_variable_not_true")
    if event not in {"schedule", "workflow_dispatch"}:
        return Decision(False, "unsupported_trigger")
    if branch != "main":
        raise GateError("FIRST_CYCLE_WRONG_BRANCH: execution is allowed from main only")
    if event == "workflow_dispatch" and confirmed != "true":
        return Decision(False, "manual_confirmation_not_true")
    if run_attempt != "1":
        raise GateError("FIRST_CYCLE_RERUN_BLOCKED: use a separately reviewed new dispatch")

    if now.tzinfo is None:
        raise GateError("FIRST_CYCLE_CLOCK_INVALID: an explicit timezone is required")
    local = now.astimezone(NSE_ZONE)
    if local.date() != TARGET_DATE:
        raise GateError("FIRST_CYCLE_WRONG_DATE: only 2026-11-13 is allowed")
    if local.time().replace(tzinfo=None) >= OPEN_CUTOFF:
        raise GateError("FIRST_CYCLE_LATE: execution must start strictly before 09:15 Asia/Kolkata")

    return Decision(True, "authorized_for_one_time_target")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--github-output", type=Path)
    args = parser.parse_args()

    try:
        decision = decide(
            event=os.environ.get("GITHUB_EVENT_NAME", ""),
            branch=os.environ.get("GITHUB_REF_NAME", ""),
            enabled=os.environ.get("PAPER_FIRST_CYCLE_ENABLED", ""),
            confirmed=os.environ.get("CONFIRM_PAPER_CYCLE", ""),
            run_attempt=os.environ.get("GITHUB_RUN_ATTEMPT", ""),
            now=datetime.now(timezone.utc),
        )
        if args.github_output:
            with args.github_output.open("a", encoding="utf-8") as output:
                output.write(f"allowed={'true' if decision.allowed else 'false'}\n")
                output.write(f"reason={decision.reason}\n")
        print(f"FIRST_PAPER_CYCLE_GATE={'ALLOW' if decision.allowed else 'SKIP'} reason={decision.reason}")
        return 0
    except (OSError, GateError):
        if args.github_output:
            with args.github_output.open("a", encoding="utf-8") as output:
                output.write("allowed=false\n")
                output.write("reason=guard_rejected\n")
        # Keep diagnostics stable and avoid leaking environment details.
        print("FIRST_PAPER_CYCLE_GATE=REJECT reason=guard_rejected", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
