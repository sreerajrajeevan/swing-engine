#!/usr/bin/env python3
"""One-time V6 corrected-data replay of the frozen V1 strategy specification."""
import argparse
import datetime as dt
import hashlib
import json
import pathlib
import subprocess
import sys
from collections import defaultdict

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "tools"))

import CrossSectionalRelativeStrengthV1 as strategy
from DevelopmentSeverityV6Reader import DevelopmentSeverityV6Reader
from DevelopmentSeverityV6Adapter import adjusted_v6
from CorporateActionEvidencePolicyV2 import VERSION as EVIDENCE_POLICY_VERSION
from DevelopmentUniverse import canonical, digest, query_hash
from MechanicalEntitlementV1 import ACCOUNTING_VERSION, MechanicalAction
from NsedataSeedImport import connect

RUN_ID = "CROSS_SECTIONAL_RELATIVE_STRENGTH_V1_V6_RERUN_2"
DATASET = "NSE-FREE-DEV-2015-2026-V6"
DATASET_FP = "6aa717b04cb9ac7b891635ff4d10c904a8d77c40e0aa76a233a0941d494a35fc"
OUT = ROOT / "docs/research-runs/cross-sectional-relative-strength-v1-v6-rerun-2"
PROTOCOL_PATH = ROOT / "docs/cross-sectional-relative-strength-v1-protocol.json"
CORE_PATH = ROOT / "tools/CrossSectionalRelativeStrengthV1.py"
ACCOUNTING_PATH = ROOT / "tools/MechanicalEntitlementV1.py"
READER_PATH = ROOT / "tools/DevelopmentSeverityV6Reader.py"
POLICY_PATH = ROOT / "tools/CorporateActionEvidencePolicyV2.py"
PROTECTED_POLICY_PATH = ROOT / "tools/DevelopmentShield.py"
EVIDENCE_POLICY_JSON = ROOT / "docs/corporate-action-evidence-v2.json"
MANIFEST_PATH = ROOT / "docs/nse-free-dev-2015-2026-v6-manifest.json"
V1_TO_V6_TABLES = {
    "V1": "historical_universe_dataset",
    "V2": "historical_shield_dataset",
    "V3": "historical_severity_dataset",
    "V4_BASE": "historical_v4_base_dataset",
    "V4_SHIELD": "historical_v4_shield_dataset",
    "V4_SEVERITY": "historical_v4_severity_dataset",
    "V5": "historical_v5_dataset",
    "V6": "historical_v6_dataset",
}


def sha_file(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def tree_fingerprint(directory):
    h = hashlib.sha256()
    for path in sorted(p for p in directory.rglob("*") if p.is_file()):
        rel = path.relative_to(directory).as_posix()
        h.update(rel.encode() + b"\0" + bytes.fromhex(sha_file(path)) + b"\n")
    return h.hexdigest()


def safety_snapshot(properties):
    """Read-only hashes of paper/production tables and dataset manifests only."""
    c = connect(properties)
    try:
        with c.cursor() as q:
            q.execute("SET SESSION CHARACTERISTICS AS TRANSACTION READ ONLY")
            c.commit()
            snapshots = {}
            table_queries = {
                "daily_price": "SELECT * FROM daily_price ORDER BY id",
                "daily_indicator": "SELECT * FROM daily_indicator ORDER BY id",
                "paper_journal": "SELECT * FROM paper_journal ORDER BY id",
                "paper_signal": "SELECT * FROM paper_signal ORDER BY id",
                "paper_trade": "SELECT * FROM paper_trade ORDER BY id",
            }
            for name, query in table_queries.items():
                q.execute(f"SELECT count(*),min(id),max(id) FROM {name}")
                count, first_id, last_id = q.fetchone()
                snapshots[name] = {"rows": int(count), "first_id": first_id,
                                   "last_id": last_id, "sha256": query_hash(q, query)}

            manifests = {}
            for label, table in V1_TO_V6_TABLES.items():
                q.execute("SELECT dataset_version,dataset_tag,fingerprint,manifest_json "
                          f"FROM {table} ORDER BY dataset_version")
                rows = q.fetchall()
                manifests[label] = {
                    "rows": len(rows),
                    "sha256": query_hash(q, "SELECT dataset_version,dataset_tag,fingerprint,manifest_json "
                                           f"FROM {table} ORDER BY dataset_version"),
                    "fingerprints": [{"dataset_version": r[0], "dataset_tag": r[1],
                                      "fingerprint": r[2],
                                      "manifest_sha256": hashlib.sha256(r[3].encode()).hexdigest()}
                                     for r in rows],
                }
            snapshots["research_dataset_manifests_V1_to_V6"] = manifests
            local_files = [
                ROOT / f"docs/nse-free-dev-2015-2026-v{i}-manifest.json" for i in (1, 2, 3, 5, 6)
            ] + [ROOT / "docs/nse-free-dev-2015-2026-v4-report.json",
                 ROOT / "docs/nse-free-dev-2015-2026-v4-phase5a-audit.md"]
            snapshots["local_dataset_manifest_and_v4_audit_sha256"] = {
                str(path.relative_to(ROOT)): sha_file(path) for path in local_files if path.exists()
            }
            return snapshots
    finally:
        c.rollback()
        c.close()


def verify_static_inputs():
    protocol = json.loads(PROTOCOL_PATH.read_text())
    manifest = json.loads(MANIFEST_PATH.read_text())
    if digest(manifest) != DATASET_FP:
        raise ValueError("V6 on-disk manifest fingerprint mismatch")
    if manifest.get("dataset_version") != DATASET or manifest.get("dataset_tag") != "DEVELOPMENT_ONLY":
        raise ValueError("V6 dataset identity/tag mismatch")
    if protocol.get("parameters") != strategy.PARAMETERS or protocol.get("costs") != strategy.COSTS:
        raise ValueError("Frozen V1 parameters or costs differ from the current runner")
    if EVIDENCE_POLICY_VERSION != "CORPORATE_ACTION_EVIDENCE_V2":
        raise ValueError("Unexpected corporate-action evidence policy version")
    if protocol.get("dataset_fingerprint") != "b225b7a77798e3204929131d794c3efa6e7ca791a7a92b55648912ef9c98c37f":
        raise ValueError("Original V1 protocol dataset identity changed")
    sessions, calendar_manifest = strategy.calendar()
    if calendar_manifest["calendar_sha256"] != protocol["calendar_sha256"]:
        raise ValueError("Canonical calendar differs from the frozen V1 protocol")
    if ACCOUNTING_VERSION != "MECHANICAL_ENTITLEMENT_V1":
        raise ValueError("Unexpected execution/accounting version")
    original_sha = protocol["implementation_sha256"]
    current_sha = sha_file(CORE_PATH)
    if original_sha == current_sha:
        reconciliation = "EXACT_IMPLEMENTATION_HASH_MATCH"
    else:
        # Phase 5C deliberately added the separately versioned accounting
        # layer. Freeze both hashes rather than rewriting the V1 protocol.
        reconciliation = "ACCOUNTING_VERSIONED_IMPLEMENTATION_HASH_DIFFERS; frozen parameters/costs/calendar asserted"
    return protocol, manifest, sessions, calendar_manifest, original_sha, current_sha, reconciliation


class V6Feed:
    """V6-only guarded source adapter; no direct historical table access."""
    def __init__(self, reader, sessions, end_date):
        if reader.fingerprint != DATASET_FP:
            raise ValueError("Wrong frozen V6 fingerprint")
        self.reader = reader
        self.sessions = sessions
        with reader.connection.cursor() as q:
            q.execute("SELECT action_id,security_id,ex_date,first_observed_session,numerator,denominator,"
                      "evidence_tier,issuer_approval_date,knowledge_availability "
                      "FROM nse_free_development_v6_factors WHERE ex_date<=%s ORDER BY action_id", (end_date,))
            names = [d.name for d in q.description]
            all_factors = [dict(zip(names, row)) for row in q.fetchall()]
            self.factors = [f for f in all_factors if
                ((f["evidence_tier"] == "TIER_1_OFFICIAL_NSE_PR_BC" and f["first_observed_session"] is not None
                  and f["first_observed_session"] <= end_date)
                 or (f["evidence_tier"] == "TIER_2_PRIMARY_SOURCE_FALLBACK"
                     and f["knowledge_availability"] == "HISTORICAL_PRIMARY_SOURCE_CONFIRMED"
                     and f["issuer_approval_date"] is not None and f["issuer_approval_date"] < f["ex_date"]))]
        self.actions_by_day = defaultdict(list)
        for factor in self.factors:
            self.actions_by_day[factor["ex_date"]].append(MechanicalAction(
                action_id=str(factor["action_id"]), security_id=str(factor["security_id"]),
                ex_date=factor["ex_date"], first_observed_session=factor["first_observed_session"],
                action_type="COMBINED_MECHANICAL", canonical_status="CONFIRMED",
                adjustment_eligibility="MECHANICAL_ADJUSTABLE",
                price_factor_numerator=int(factor["numerator"]),
                price_factor_denominator=int(factor["denominator"]),
                evidence_tier=factor["evidence_tier"],
                issuer_approval_date=factor["issuer_approval_date"],
                knowledge_availability=factor["knowledge_availability"]))
        self.input_hash = hashlib.sha256()
        self.row_counts = defaultdict(int)
        self.quality_context = {}
        self.input_hash.update(canonical(self.factors).encode() + b"\n")

    def days(self, start, end):
        current = dt.date(start.year, start.month, 1)
        while current <= end:
            following = (current.replace(day=28) + dt.timedelta(days=4)).replace(day=1)
            a = max(start, current)
            b = min(end, following - dt.timedelta(days=1))
            strategy.validate_range(str(a), str(b))
            prices = self.reader.read(a, b, "prices")
            universe = self.reader.read(a, b, "universe")
            by_day, flags = defaultdict(dict), defaultdict(dict)
            for row in prices:
                day = row["trade_date"]
                key = str(row["security_id"])
                if day not in self.sessions:
                    raise ValueError(f"V6 price outside canonical NSE calendar: {day}")
                if key in by_day[day]:
                    raise ValueError(f"Duplicate V6 security/session: {key}/{day}")
                by_day[day][key] = strategy.Bar(key, day, row["symbol"],
                    *(strategy.D(row[col]) for col in ("open", "high", "low", "close")))
                self.input_hash.update(canonical(row).encode() + b"\n")
                self.row_counts["prices"] += 1
            for row in universe:
                flags[row["trade_date"]][str(row["security_id"])] = row
                self.quality_context[(str(row["trade_date"]), str(row["security_id"]))] = {
                    field: row.get(field) for field in (
                        "symbol", "isin", "action_evidence_quality", "data_quality_reason",
                        "action_quarantined", "quarantine_severities", "action_categories",
                        "source_conflict", "instrument_excluded", "development_research_eligible")
                }
                self.input_hash.update(canonical(row).encode() + b"\n")
                self.row_counts["universe"] += 1
            for day in self.sessions:
                if a <= day <= b:
                    yield day, by_day.get(day, {}), flags.get(day, {})
            current = following


def concentration(trades):
    pnl_by_security = defaultdict(float)
    for trade in trades:
        pnl_by_security[trade["security_id"]] += float(trade["pnl"])
    by_security = sorted(pnl_by_security.items(), key=lambda x: (-x[1], x[0]))
    best = sorted(trades, key=lambda t: (-float(t["r"]), t["security_id"], t["entry_date"]))
    worst = sorted(trades, key=lambda t: (float(t["r"]), t["security_id"], t["entry_date"]))
    total_pnl = sum(pnl_by_security.values())
    return {
        "best_5_trades": best[:5], "worst_5_trades": worst[:5],
        "best_5_trade_r_sum": sum(float(t["r"]) for t in best[:5]),
        "expectancy_after_removing_best_5": strategy.trade_metrics(best[5:]),
        "top_security_pnl": by_security[:1], "top_2_securities_pnl": by_security[:2],
        "top_5_securities_pnl": by_security[:5],
        "top_1_net_profit_share": by_security[0][1] / total_pnl if by_security and total_pnl else None,
        "top_2_net_profit_share": sum(x[1] for x in by_security[:2]) / total_pnl if total_pnl else None,
        "top_5_net_profit_share": sum(x[1] for x in by_security[:5]) / total_pnl if total_pnl else None,
    }


def enriched(result):
    details = {}
    for name, key in (("primary", "primary"), ("stress_10bp_per_side", "stress")):
        details[name] = concentration(result["trades"][key])
        curve = result["equity_curves"]["primary" if key == "primary" else "stress"]
        values = [strategy.D(row["equity"]) for row in curve]
        returns = [float(b / a - 1) for a, b in zip(values, values[1:]) if a > 0]
        if len(returns) > 1:
            mean = sum(returns) / len(returns)
            variance = sum((r - mean) ** 2 for r in returns) / len(returns)
            std = variance ** 0.5
            sharpe = mean / std * (252 ** 0.5) if std else None
        else:
            sharpe = None
        details[name]["annualized_sharpe_rf0"] = sharpe
        metrics_key = "primary" if key == "primary" else "stress_10bp_per_side"
        blocks = list(result[metrics_key]["sequential_blocks"].values())
        details[name]["positive_sequential_blocks"] = sum((b["expectancy_R"] or -1) > 0 for b in blocks)
        details[name]["sequential_block_count"] = len(blocks)
        details[name]["positive_sequential_block_fraction"] = (
            details[name]["positive_sequential_blocks"] / len(blocks) if blocks else 0)
    return details


def run_once(properties, sessions, end_date):
    reader = DevelopmentSeverityV6Reader(properties)
    try:
        feed = V6Feed(reader, sessions, end_date)
        # Keep the frozen strategy implementation untouched. Only its versioned
        # analytical-price provider is bound to V6's evidence-availability rule.
        strategy.adjusted_prices = adjusted_v6
        result = strategy.simulate(feed, sessions)
        stop_evidence = {}
        for portfolio_name, key in (("primary", "primary"), ("stress_10bp_per_side", "stress")):
            stop = result[portfolio_name]["data_quality_stop"]
            if stop:
                context_key = (str(stop.get("date")), str(stop.get("security_id")))
                factor = next((f for f in feed.factors if str(f["action_id"]) == str(stop.get("action_id"))), None)
                stop_evidence[portfolio_name] = {
                    "stop": stop,
                    "universe_evidence": feed.quality_context.get(context_key),
                    "factor_evidence": canonical(factor) if factor else None,
                }
        result["data_quality_stop_evidence"] = stop_evidence
        result["input_sha256"] = feed.input_hash.hexdigest()
        result["input_rows"] = dict(feed.row_counts)
        return result
    finally:
        reader.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--db-properties", default=str(ROOT / "src/main/resources/application.properties"))
    args = parser.parse_args()
    if OUT.exists():
        raise FileExistsError(f"Immutable claim/run path already exists: {OUT}")
    protocol, manifest, sessions, calendar_manifest, original_core_sha, current_core_sha, reconciliation = verify_static_inputs()
    start = dt.date.fromisoformat(protocol["parameters"]["start"])
    end = dt.date.fromisoformat(protocol["parameters"]["end"])
    strategy.validate_range("2015-01-01", str(end))
    before_safety = safety_snapshot(args.db_properties)
    reader = DevelopmentSeverityV6Reader(args.db_properties)
    try:
        try:
            reader.read("2023-01-03", "2023-01-03", "universe")
            raise AssertionError("Protected V6 date unexpectedly passed the development reader")
        except PermissionError:
            pass
    finally:
        reader.close()
    prior_runs = {}
    for name, path in {
        "V3_original": ROOT / "docs/research-runs/cross-sectional-relative-strength-v1",
        "V4_rerun_1": ROOT / "docs/research-runs/cross-sectional-relative-strength-v1-v4-rerun-1",
        "V4_replay_check_2": ROOT / "docs/research-runs/cross-sectional-relative-strength-v1-v4-replay-check-2",
        "V5_rerun_1": ROOT / "docs/research-runs/cross-sectional-relative-strength-v1-v5-rerun-1",
        "V6_rerun_1_failed_reporting": ROOT / "docs/research-runs/cross-sectional-relative-strength-v1-v6-rerun-1",
    }.items():
        if not path.exists():
            raise FileNotFoundError(f"Prior frozen run artifact missing: {name}")
        prior_runs[name] = tree_fingerprint(path)

    OUT.mkdir(parents=True, exist_ok=False)
    claim = {
        "run_identity": RUN_ID, "strategy": strategy.STRATEGY,
        "strategy_version": "CROSS_SECTIONAL_RELATIVE_STRENGTH_V1",
        "strategy_fingerprint": digest(protocol),
        "strategy_protocol_sha256": digest(protocol),
        "frozen_protocol_implementation_sha256": original_core_sha,
        "execution_strategy_module_sha256": current_core_sha,
        "implementation_hash_reconciliation": reconciliation,
        "strategy_rules_fingerprint": digest({k: protocol[k] for k in
            ("parameters", "costs", "execution_policy", "percentile_policy", "quality_policy", "volatility")}),
        "dataset": DATASET, "dataset_fingerprint": DATASET_FP,
        "execution_accounting_version": ACCOUNTING_VERSION,
        "execution_accounting_module_sha256": sha_file(ACCOUNTING_PATH),
        "corporate_action_evidence_policy_version": EVIDENCE_POLICY_VERSION,
        "corporate_action_evidence_policy_module_sha256": sha_file(POLICY_PATH),
        "corporate_action_evidence_policy_json_sha256": sha_file(EVIDENCE_POLICY_JSON),
        "protected_range_policy_module_sha256": sha_file(PROTECTED_POLICY_PATH),
        "runner_module_sha256": sha_file(pathlib.Path(__file__)),
        "guarded_reader_module_sha256": sha_file(READER_PATH),
        "protected_policy_module_sha256": sha_file(POLICY_PATH),
        "manifest_sha256": sha_file(MANIFEST_PATH),
        "partition": "V6_DEVELOPMENT; strategy trading dates 2016-01-01 through 2022-12-30; 2015 data used only for warm-up",
        "parameters": strategy.PARAMETERS, "cost_model": strategy.COSTS,
        "stress_definition": "Additional 10 basis points fee per side; existing entry/exit slippage unchanged",
        "canonical_calendar_sha256": calendar_manifest["calendar_sha256"],
        "protected_reader_policy": "nse_free_dev_v6_reader; RESERVED-DATES-AND-LOOKBACK-ISOLATION-V1; guarded V6 views; protected-date denial verified; no protected date/lookback reads",
        "unsupported_event_policy": "STOP portfolio if carried position has unsupported, ambiguous, unresolved, or fractional mechanical event; INSUFFICIENT EVIDENCE",
        "git_commit": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip(),
        "working_tree_dirty": True,
        "claimed_at": dt.datetime.now().astimezone().isoformat(),
        "pre_run_safety_fingerprints": before_safety,
        "prior_run_artifact_tree_sha256": prior_runs,
        "previous_v3_v4_v5_artifacts_preserved": True,
    }
    with (OUT / "claim.json").open("x") as f:
        f.write(json.dumps(claim, indent=2, sort_keys=True, default=str) + "\n")

    try:
        first = run_once(args.db_properties, sessions, end)
        first_fp = digest(first)
        first_enriched = enriched(first)
        (OUT / "result.json").write_text(json.dumps(first, indent=2, sort_keys=True, default=str) + "\n")
        (OUT / "robustness.json").write_text(json.dumps(first_enriched, indent=2, sort_keys=True, default=str) + "\n")

        replay = run_once(args.db_properties, sessions, end)
        replay_fp = digest(replay)
        replay_enriched = enriched(replay)
        (OUT / "replay-result.json").write_text(json.dumps(replay, indent=2, sort_keys=True, default=str) + "\n")
        (OUT / "replay-robustness.json").write_text(json.dumps(replay_enriched, indent=2, sort_keys=True, default=str) + "\n")
        replay_matches = (first_fp == replay_fp and first_enriched == replay_enriched
                          and first["input_sha256"] == replay["input_sha256"]
                          and first["trades"] == replay["trades"]
                          and first["equity_curves"] == replay["equity_curves"]
                          and first["decision"]["classification"] == replay["decision"]["classification"])

        after_safety = safety_snapshot(args.db_properties)
        prior_after = {name: tree_fingerprint(ROOT / rel) for name, rel in {
            "V3_original": "docs/research-runs/cross-sectional-relative-strength-v1",
            "V4_rerun_1": "docs/research-runs/cross-sectional-relative-strength-v1-v4-rerun-1",
            "V4_replay_check_2": "docs/research-runs/cross-sectional-relative-strength-v1-v4-replay-check-2",
            "V5_rerun_1": "docs/research-runs/cross-sectional-relative-strength-v1-v5-rerun-1",
            "V6_rerun_1_failed_reporting": "docs/research-runs/cross-sectional-relative-strength-v1-v6-rerun-1",
        }.items()}
        safety_unchanged = before_safety == after_safety and prior_runs == prior_after
        verification = {
            "first_result_fingerprint": first_fp, "replay_result_fingerprint": replay_fp,
            "first_trade_list_sha256": digest(first["trades"]),
            "replay_trade_list_sha256": digest(replay["trades"]),
            "first_equity_series_sha256": digest(first["equity_curves"]),
            "replay_equity_series_sha256": digest(replay["equity_curves"]),
            "same_input_sha256": first["input_sha256"] == replay["input_sha256"],
            "same_trades": first["trades"] == replay["trades"],
            "same_metrics": first["primary"] == replay["primary"] and first["stress_10bp_per_side"] == replay["stress_10bp_per_side"],
            "same_hashes": first_fp == replay_fp,
            "same_classification": first["decision"]["classification"] == replay["decision"]["classification"],
            "replay_identical": replay_matches,
            "before_after_safety_fingerprints_identical": safety_unchanged,
            "prior_v3_v4_v5_run_artifacts_unchanged": prior_runs == prior_after,
            "after_run_safety_fingerprints": after_safety,
            "prior_run_artifact_tree_sha256_after": prior_after,
        }
        (OUT / "verification.json").write_text(json.dumps(verification, indent=2, sort_keys=True, default=str) + "\n")
        final_classification = first["decision"]["classification"]
        if not replay_matches or not safety_unchanged:
            final_classification = "INSUFFICIENT EVIDENCE"
        manifest_out = dict(claim)
        manifest_out.update(result_fingerprint=first_fp, input_sha256=first["input_sha256"],
            trade_list_sha256=digest(first["trades"]), equity_series_sha256=digest(first["equity_curves"]),
            result_classification=first["decision"]["classification"], final_classification=final_classification,
            completed_positions=first["primary"]["completed"], replay_identical=replay_matches,
            safety_unchanged=safety_unchanged, completed_at=dt.datetime.now().astimezone().isoformat())
        (OUT / "manifest.json").write_text(json.dumps(manifest_out, indent=2, sort_keys=True, default=str) + "\n")
        print(json.dumps({"claim": str(OUT / "claim.json"), "manifest": str(OUT / "manifest.json"),
                          "verification": verification, "result_fingerprint": first_fp,
                          "classification": final_classification,
                          "primary": first["primary"], "stress_10bp_per_side": first["stress_10bp_per_side"],
                          "decision": first["decision"], "robustness": first_enriched},
                         indent=2, sort_keys=True, default=str))
        if not replay_matches or not safety_unchanged:
            raise RuntimeError("Replay or before/after safety verification failed")
    except Exception as error:
        failure = {"classification": "INSUFFICIENT EVIDENCE", "error_type": type(error).__name__,
                   "error": str(error), "claimed_at": claim["claimed_at"]}
        (OUT / "failure.json").write_text(json.dumps(failure, indent=2, sort_keys=True) + "\n")
        raise


if __name__ == "__main__":
    main()
