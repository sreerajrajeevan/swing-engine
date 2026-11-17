#!/usr/bin/env python3
"""Fail-closed dispatch gate for paper-cycle workflow_dispatch runs."""
from __future__ import annotations

import argparse
import os
import sys
from datetime import date, datetime, time
from pathlib import Path
from zoneinfo import ZoneInfo

IST = ZoneInfo("Asia/Kolkata")
CUTOFF = time(9, 15)
SLOT_MINUTES = {"0740": 7 * 60 + 40, "0810": 8 * 60 + 10, "0840": 8 * 60 + 40}


def load_sessions(path: Path) -> dict[date, str]:
    lines = path.read_text(encoding="utf-8").splitlines()
    if not lines or lines[0] != "trading_date,session_type,source_reference":
        raise ValueError("unsupported NSE calendar schema")
    result: dict[date, str] = {}
    for line in lines[1:]:
        if not line.strip():
            continue
        parts = line.split(",", 2)
        if len(parts) != 3 or parts[1] not in {"NORMAL", "SPECIAL"}:
            raise ValueError("invalid NSE calendar row")
        day = date.fromisoformat(parts[0])
        if day in result:
            raise ValueError("duplicate NSE calendar date")
        result[day] = parts[1]
    if not result:
        raise ValueError("empty NSE calendar")
    return result


def evaluate(env: dict[str, str], sessions: dict[date, str], now: datetime) -> tuple[bool, str, str]:
    operation = env.get("INPUT_OPERATION", "")
    if env.get("GITHUB_REF") != "refs/heads/main":
        return False, "wrong_branch", ""
    if env.get("GITHUB_EVENT_NAME") != "workflow_dispatch":
        return False, "wrong_event", ""
    if operation == "dry-run":
        return True, "read_only_dry_run", ""
    if operation != "paper-cycle":
        return False, "unsupported_operation", ""
    if env.get("PAPER_SCHEDULER_ENABLED", "").lower() != "true":
        return False, "scheduler_disabled", ""
    expected_actor = env.get("PAPER_SCHEDULER_ACTOR", "").strip()
    if not expected_actor or env.get("GITHUB_ACTOR") != expected_actor:
        return False, "unauthorized_dispatch_actor", ""
    if env.get("GITHUB_RUN_ATTEMPT") != "1":
        return False, "workflow_rerun_denied", ""
    local = now.astimezone(IST)
    if local.time().replace(tzinfo=None) >= CUTOFF:
        return False, "preopen_cutoff_passed", ""
    today = local.date()
    if sessions.get(today) != "NORMAL":
        return False, "not_normal_nse_session", ""
    prior = sorted(day for day in sessions if day < today)
    if not prior or sessions[prior[-1]] != "NORMAL":
        return False, "previous_session_unsupported", ""
    selected = prior[-1]
    requested = env.get("INPUT_EVALUATION_SESSION", "")
    if requested != selected.isoformat():
        return False, "evaluation_session_mismatch", ""
    slot = env.get("INPUT_ATTEMPT_SLOT", "")
    slot_minute = SLOT_MINUTES.get(slot)
    if slot_minute is None:
        return False, "invalid_trigger_slot", ""
    current_minute = local.hour * 60 + local.minute
    if current_minute < slot_minute or current_minute > slot_minute + 20:
        return False, "trigger_arrived_outside_slot_window", ""
    return True, "authorized_prospective_cycle", selected.isoformat()


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--calendar", required=True, type=Path)
    parser.add_argument("--github-output", required=True, type=Path)
    args = parser.parse_args()
    try:
        allowed, reason, selected = evaluate(dict(os.environ), load_sessions(args.calendar), datetime.now(IST))
        with args.github_output.open("a", encoding="utf-8") as output:
            output.write(f"allowed={'true' if allowed else 'false'}\n")
            output.write(f"reason={reason}\n")
            output.write(f"evaluation_session={selected}\n")
        print(f"PAPER_SCHEDULER_GATE={'PASS' if allowed else 'SKIP'} reason={reason}")
        return 0
    except (OSError, ValueError):
        print("PAPER_SCHEDULER_GATE=DENY reason=calendar_or_configuration_error", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
