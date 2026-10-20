#!/usr/bin/env python3
"""One-time V4 rerun of the frozen V1 strategy; no strategy-rule changes."""
import hashlib
import importlib.util
import json
import pathlib
import sys
import argparse
from datetime import date, datetime, timezone

import CrossSectionalRelativeStrengthV1 as strategy
from DevelopmentSeverityV4Reader import DevelopmentSeverityV4Reader
from DevelopmentUniverse import digest

ROOT = pathlib.Path(__file__).resolve().parent.parent
VERSION = "NSE-FREE-DEV-2015-2026-V4"
V4_FP = "924ea305f626cb63b8ede8c8d82b3b3c5b0d8d7e63ee5e79b880068fb1c51f32"
OUT = ROOT / "docs/research-runs/cross-sectional-relative-strength-v1-v4-rerun-1"
REPLAY_OUT = ROOT / "docs/research-runs/cross-sectional-relative-strength-v1-v4-replay-check-2"
PROTOCOL = ROOT / "docs/cross-sectional-relative-strength-v1-protocol.json"


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--replay-check", action="store_true")
    args = parser.parse_args()
    out = REPLAY_OUT if args.replay_check else OUT
    protocol = json.loads(PROTOCOL.read_text())
    strategy_path = ROOT / "tools/CrossSectionalRelativeStrengthV1.py"
    calendar_path = ROOT / "tools/research-calendar/manifest.json"
    calendar_manifest = json.loads(calendar_path.read_text())
    if protocol["dataset_fingerprint"] != "b225b7a77798e3204929131d794c3efa6e7ca791a7a92b55648912ef9c98c37f":
        raise ValueError("Original V3 strategy protocol changed")
    if protocol["parameters"] != strategy.PARAMETERS or protocol["costs"] != strategy.COSTS:
        raise ValueError("Frozen strategy parameters/costs do not match")
    strategy_hash = sha(strategy_path)
    if strategy_hash != protocol["implementation_sha256"]:
        raise ValueError("Frozen strategy implementation hash changed")
    if calendar_manifest["calendar_sha256"] != protocol["calendar_sha256"]:
        raise ValueError("Frozen canonical research calendar changed")
    if out.exists():
        raise FileExistsError("The V4 one-time research claim/artifact already exists")
    prior_manifest = None
    if args.replay_check:
        prior_manifest = json.loads((OUT / "manifest.json").read_text())

    reader = DevelopmentSeverityV4Reader(str(ROOT / "src/main/resources/application.properties"))
    if reader.fingerprint != V4_FP:
        reader.close()
        raise ValueError("Pinned V4 dataset fingerprint mismatch")
    sessions, cm = strategy.calendar()
    if cm["calendar_sha256"] != protocol["calendar_sha256"]:
        reader.close()
        raise ValueError("Calendar differs from the original frozen protocol")
    # Runtime inputs remain bounded to the original 2016-2022 DEVELOPMENT run.
    strategy.FP = V4_FP
    strategy.adjusted_prices = __import__("DevelopmentSeverityV4Reader", fromlist=["adjusted_prices"]).adjusted_prices

    class GuardedPortfolio(strategy.Portfolio):
        def step(self, day, bars, quality, ranking, stops):
            for factor in feed.factors:
                if str(factor["ex_date"]) == str(day):
                    security = str(factor["security_id"])
                    if security in self.positions:
                        self.abort = {
                            "date": str(day),
                            "security_id": security,
                            "action_id": str(factor["action_id"]),
                            "reason": "UNSUPPORTED_CORPORATE_ACTION_PORTFOLIO_ACCOUNTING",
                            "share_multiplier": str(factor["denominator"]) + "/" + str(factor["numerator"]),
                        }
                        return False
            return super().step(day, bars, quality, ranking, stops)

    strategy.Portfolio = GuardedPortfolio

    class V4Feed(strategy.GuardedFeed):
        def __init__(self, v4_reader, calendar_sessions):
            if v4_reader.fingerprint != V4_FP:
                raise ValueError("Wrong frozen V4 fingerprint")
            self.reader = v4_reader
            self.sessions = calendar_sessions
            with v4_reader.connection.cursor() as q:
                q.execute("SELECT * FROM nse_free_development_v4_factors "
                          "WHERE ex_date<='2022-12-30' AND first_observed_session<='2022-12-30' "
                          "ORDER BY action_id")
                self.factors = [dict(zip([d.name for d in q.description], row))
                                for row in q.fetchall()]
            self.input_hash = hashlib.sha256()
            from collections import defaultdict
            self.row_counts = defaultdict(int)

    feed = V4Feed(reader, sessions)
    out.mkdir(parents=True, exist_ok=False)
    claim = {
        "strategy": "CROSS_SECTIONAL_RELATIVE_STRENGTH_V1",
        "strategy_implementation_sha256": strategy_hash,
        "strategy_protocol_sha256": digest(protocol),
        "dataset": VERSION,
        "dataset_fingerprint": V4_FP,
        "partition": "DEVELOPMENT_2016-01-01_to_2022-12-30",
        "parameters": protocol["parameters"],
        "costs": protocol["costs"],
        "calendar_sha256": cm["calendar_sha256"],
        "protected_access": "DENIED_BY_V4_READER_AND_DATE_GUARD",
        "unsupported_action_policy": "STOP_IF_OPEN_POSITION_CROSSES_CONFIRMED_MECHANICAL_EX_DATE",
        "V3_claim_preserved": True,
        "run_identity": "CROSS_SECTIONAL_RELATIVE_STRENGTH_V1_V4_RERUN_1",
        "replay_verification": bool(args.replay_check),
        "claimed_at": datetime.now(timezone.utc).isoformat(),
    }
    # Claim creation is exclusive and precedes any strategy evaluation.
    with (out / "claim.json").open("x") as f:
        f.write(json.dumps(claim, indent=2, sort_keys=True) + "\n")

    try:
        result = strategy.simulate(feed, sessions)
        partial = any(not m["portfolio_reporting_valid"] for m in
                      (result["primary"], result["stress_10bp_per_side"]))
        manifest = dict(claim)
        manifest.update(
            result_fingerprint=digest(result),
            result_status="INSUFFICIENT_EVIDENCE_STOPPED" if partial else "COMPLETE",
            input_sha256=result["input_sha256"],
            input_rows=result["input_rows"],
            completed_positions=result["primary"]["completed"],
            final_classification=("INSUFFICIENT EVIDENCE" if partial
                                  else result["decision"]["classification"]),
            completed_at=datetime.now(timezone.utc).isoformat(),
        )
        if args.replay_check:
            expected = prior_manifest["result_fingerprint"]
            actual = digest(result)
            verification = {"first_result_fingerprint": expected,
                            "replay_result_fingerprint": actual,
                            "exact_match": expected == actual,
                            "same_input_sha256": prior_manifest["input_sha256"] == result["input_sha256"],
                            "same_status": prior_manifest["result_status"] == manifest["result_status"]}
            (out / "verification.json").write_text(json.dumps(verification, indent=2, sort_keys=True) + "\n")
            if not verification["exact_match"] or not verification["same_input_sha256"] or not verification["same_status"]:
                manifest["result_status"] = "NONDETERMINISTIC_REPLAY"
        (out / "result.json").write_text(json.dumps(result, indent=2, sort_keys=True, default=str) + "\n")
        (out / "manifest.json").write_text(json.dumps(manifest, indent=2, sort_keys=True, default=str) + "\n")
        print(json.dumps({k: v for k, v in result.items() if k not in ("trades", "equity_curves")},
                         indent=2, sort_keys=True, default=str))
    except Exception as error:
        failure = {"status": "STOPPED_WITH_ERROR", "error_type": type(error).__name__,
                   "error": str(error), "claimed_at": claim["claimed_at"]}
        (out / "failure.json").write_text(json.dumps(failure, indent=2, sort_keys=True) + "\n")
        raise
    finally:
        reader.close()


if __name__ == "__main__":
    main()
