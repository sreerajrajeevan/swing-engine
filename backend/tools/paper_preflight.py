#!/usr/bin/env python3
"""Fail-closed GitHub Actions preflight for one prospective paper cycle."""

from __future__ import annotations

import argparse
import sys
from datetime import date, datetime, time
from pathlib import Path
from zoneinfo import ZoneInfo

NSE_ZONE = ZoneInfo("Asia/Kolkata")
OPEN_CUTOFF = time(9, 15)


def load_sessions(path: Path) -> dict[date, str]:
    lines = path.read_text(encoding="utf-8").splitlines()
    if not lines or lines[0] != "trading_date,session_type,source_reference":
        raise ValueError("Canonical NSE calendar schema is unknown")
    sessions = {}
    for line in lines[1:]:
        if not line.strip():
            continue
        parts = line.split(",", 2)
        if len(parts) != 3:
            raise ValueError("Malformed canonical NSE calendar row")
        session_date = date.fromisoformat(parts[0])
        session_type = parts[1]
        if session_type not in {"NORMAL", "SPECIAL"} or not parts[2].strip() or session_date in sessions:
            raise ValueError("Canonical NSE calendar contains an invalid session row")
        sessions[session_date] = session_type
    if not sessions or list(sessions) != sorted(sessions):
        raise ValueError("Canonical NSE calendar is empty or non-deterministic")
    return sessions


def prospective_evaluation_session(sessions: dict[date, str], now: datetime) -> date:
    local = now.astimezone(NSE_ZONE)
    if local.time().replace(tzinfo=None) >= OPEN_CUTOFF:
        raise ValueError("PAPER_CUTOFF: current time is not strictly before 09:15 Asia/Kolkata")
    if local.date() not in sessions:
        raise ValueError("NSE_NON_TRADING_DAY: today is not a canonical NSE session")
    if sessions[local.date()] != "NORMAL":
        raise ValueError("NSE_SPECIAL_SESSION_UNSUPPORTED: official session open is not frozen")
    earlier = [session for session in sessions if session < local.date()]
    if not earlier:
        raise ValueError("NSE_CALENDAR_COVERAGE: no prior completed session is available")
    previous_session = earlier[-1]
    if sessions[previous_session] != "NORMAL":
        raise ValueError("NSE_PREVIOUS_SPECIAL_SESSION_UNSUPPORTED: latest prior session has no frozen open-time policy")
    return previous_session


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--calendar", type=Path, required=True)
    parser.add_argument("--write-env", type=Path)
    parser.add_argument("--expect-session")
    args = parser.parse_args()
    try:
        expected = prospective_evaluation_session(load_sessions(args.calendar), datetime.now(NSE_ZONE))
        if args.expect_session:
            if expected.isoformat() != args.expect_session:
                raise ValueError("PAPER_SESSION_CHANGED: selected safe evaluation session changed during preflight")
            print(f"PAPER_PREOPEN_PREFLIGHT=PASS session={expected.isoformat()}")
            return 0
        if args.write_env:
            with args.write_env.open("a", encoding="utf-8") as env_file:
                env_file.write(f"PAPER_EVALUATION_SESSION={expected.isoformat()}\n")
        print(f"PAPER_EVALUATION_SESSION={expected.isoformat()}")
        return 0
    except (OSError, ValueError) as error:
        print(str(error), file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
