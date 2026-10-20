#!/usr/bin/env python3
"""Create and execute the immutable V8 replay of frozen V1 once, then replay it."""
import argparse
import datetime as dt
import hashlib
import json
import pathlib
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "tools"))

import CrossSectionalRelativeStrengthV1 as strategy
from CrossSectionalRelativeStrengthV1V8Adapter import V8Feed
from CrossSectionalRelativeStrengthV1V6Rerun import enriched, sha_file, tree_fingerprint
from CorporateActionEvidencePolicyV2 import VERSION as EVIDENCE_POLICY_VERSION
from DevelopmentSeverityV6Adapter import adjusted_v6
from DevelopmentSeverityV8Reader import DevelopmentSeverityV8Reader
from DevelopmentUniverse import canonical, digest, query_hash
from ElectiveCorporateActionPolicyV1 import VERSION as ELECTIVE_POLICY_VERSION, STRATEGY_ELECTION
from MechanicalEntitlementV1 import ACCOUNTING_VERSION
from NsedataSeedImport import connect

RUN_ID = "CROSS_SECTIONAL_RELATIVE_STRENGTH_V1_V8_RERUN_1"
DATASET = "NSE-FREE-DEV-2015-2026-V8"
DATASET_FP = "087786663347ee94929f0f07de31f6e9c8af352c5e1ccb415a7795984dd2109a"
STRATEGY_FP = "298e702ac792c743375813c636e877bbcb5b0d49d4821617597d44b622060e0d"
OUT = ROOT / "docs/research-runs/cross-sectional-relative-strength-v1-v8-rerun-1"
PROTOCOL_PATH = ROOT / "docs/cross-sectional-relative-strength-v1-protocol.json"
MANIFEST_PATH = ROOT / "docs/nse-free-dev-2015-2026-v8-manifest.json"
REPORT_PATH = ROOT / "docs/nse-free-dev-2015-2026-v8-report.json"
CORE_PATH = ROOT / "tools/CrossSectionalRelativeStrengthV1.py"
ACCOUNTING_PATH = ROOT / "tools/MechanicalEntitlementV1.py"
EVIDENCE_MODULE_PATH = ROOT / "tools/CorporateActionEvidencePolicyV2.py"
EVIDENCE_JSON_PATH = ROOT / "docs/corporate-action-evidence-v2.json"
CONTINUITY_MODULE_PATH = ROOT / "tools/SecurityContinuityEvidenceV1.py"
CONTINUITY_POLICY_PATH = ROOT / "docs/security-continuity-evidence-policy-v1.json"
CONTINUITY_EVIDENCE_PATH = ROOT / "docs/security-continuity-evidence-v1.json"
ELECTIVE_MODULE_PATH = ROOT / "tools/ElectiveCorporateActionPolicyV1.py"
ELECTIVE_POLICY_PATH = ROOT / "docs/elective-corporate-action-policy-v1.json"
TECHM_EVIDENCE_PATH = ROOT / "docs/techm-buyback-primary-evidence-v1.json"
PROTECTED_POLICY_PATH = ROOT / "tools/DevelopmentShield.py"
READER_PATH = ROOT / "tools/DevelopmentSeverityV8Reader.py"
ADAPTER_PATH = ROOT / "tools/CrossSectionalRelativeStrengthV1V8Adapter.py"


def manifest_fingerprint(manifest):
    """V8 fingerprint is the deterministic digest of its manifest payload."""
    return digest(manifest)


def _manifest_query(q, table):
    query = f"SELECT dataset_version,dataset_tag,fingerprint,manifest_json FROM {table} ORDER BY dataset_version"
    q.execute(query)
    rows = q.fetchall()
    return {
        "rows": len(rows), "sha256": query_hash(q, query),
        "fingerprints": [{"dataset_version": r[0], "dataset_tag": r[1], "fingerprint": r[2],
                           "manifest_sha256": hashlib.sha256(r[3].encode()).hexdigest()} for r in rows],
    }


def safety_snapshot(properties):
    """Read-only before/after hashes for operational data and frozen artifacts."""
    c = connect(properties)
    try:
        with c.cursor() as q:
            q.execute("SET SESSION CHARACTERISTICS AS TRANSACTION READ ONLY")
            c.commit()
            snapshots = {}
            for name in ("daily_price", "daily_indicator", "paper_journal", "paper_signal", "paper_trade"):
                query = f"SELECT * FROM {name} ORDER BY id"
                q.execute(f"SELECT count(*),min(id),max(id) FROM {name}")
                count, first_id, last_id = q.fetchone()
                snapshots[name] = {"rows": int(count), "first_id": first_id, "last_id": last_id,
                                   "sha256": query_hash(q, query)}
            tables = {
                "V1": "historical_universe_dataset", "V2": "historical_shield_dataset",
                "V3": "historical_severity_dataset", "V4_BASE": "historical_v4_base_dataset",
                "V4_SHIELD": "historical_v4_shield_dataset", "V4_SEVERITY": "historical_v4_severity_dataset",
                "V5": "historical_v5_dataset", "V6": "historical_v6_dataset",
                "V7": "nse_free_development_v7_manifest", "V8": "historical_v8_dataset",
            }
            snapshots["research_dataset_manifests_V1_to_V8"] = {
                label: _manifest_query(q, table) for label, table in tables.items()
            }
            q.execute("SELECT to_regclass('nse_free_development_v8_manifest')")
            snapshots["protected_dataset_reference"] = {"v8_guarded_manifest_visible": q.fetchone()[0] is not None}
            local_manifests = [ROOT / f"docs/nse-free-dev-2015-2026-v{i}-manifest.json" for i in (1, 2, 3, 5, 6, 7, 8)]
            local_manifests += [ROOT / "docs/nse-free-dev-2015-2026-v4-report.json", REPORT_PATH]
            snapshots["local_dataset_manifest_sha256"] = {
                str(path.relative_to(ROOT)): sha_file(path) for path in local_manifests if path.exists()
            }
            return snapshots
    finally:
        c.rollback()
        c.close()


def prior_artifact_fingerprints():
    runs = ROOT / "docs/research-runs"
    return {path.name: tree_fingerprint(path) for path in sorted(runs.glob("cross-sectional-relative-strength-v1*"))
            if path.is_dir() and path != OUT}


def static_inputs():
    protocol = json.loads(PROTOCOL_PATH.read_text())
    manifest = json.loads(MANIFEST_PATH.read_text())
    report = json.loads(REPORT_PATH.read_text())
    if manifest_fingerprint(manifest) != DATASET_FP or report.get("fingerprint") != DATASET_FP:
        raise ValueError("V8 on-disk manifest/report fingerprint mismatch")
    if manifest.get("dataset_version") != DATASET or manifest.get("dataset_tag") != "DEVELOPMENT_ONLY":
        raise ValueError("V8 dataset identity/tag mismatch")
    if manifest.get("parent_dataset_fingerprint") != "dc78840352d18f29011e13f19cc7af67415e61a446e1cf359c1b7648a467fe5e":
        raise ValueError("V8 parent V7 fingerprint mismatch")
    if manifest.get("development_accessible_through") != "2023-01-02":
        raise ValueError("V8 accessible range differs from the pinned development cutoff")
    if manifest.get("delta_scope", {}).get("protected_rows_accessed") != 0:
        raise ValueError("V8 delta manifest reports protected data access")
    if protocol.get("parameters") != strategy.PARAMETERS or protocol.get("costs") != strategy.COSTS:
        raise ValueError("Frozen V1 parameters or cost model differ")
    if digest(protocol) != STRATEGY_FP or protocol.get("dataset_fingerprint") != "b225b7a77798e3204929131d794c3efa6e7ca791a7a92b55648912ef9c98c37f":
        raise ValueError("Original frozen V1 strategy protocol changed")
    if ACCOUNTING_VERSION != "MECHANICAL_ENTITLEMENT_V1" or EVIDENCE_POLICY_VERSION != "CORPORATE_ACTION_EVIDENCE_V2":
        raise ValueError("Unexpected execution or corporate-action evidence policy")
    if ELECTIVE_POLICY_VERSION != "ELECTIVE_CORPORATE_ACTION_POLICY_V1":
        raise ValueError("Unexpected elective-event policy")
    if digest(json.loads(ELECTIVE_POLICY_PATH.read_text())) != manifest.get("elective_corporate_action_policy_sha256"):
        raise ValueError("V8 elective-event policy fingerprint differs from the frozen dataset")
    sessions, calendar_manifest = strategy.calendar()
    if calendar_manifest["calendar_sha256"] != protocol["calendar_sha256"]:
        raise ValueError("Frozen canonical NSE calendar differs")
    core_sha = sha_file(CORE_PATH)
    return protocol, manifest, report, sessions, calendar_manifest, core_sha


def run_once(properties, sessions, end):
    reader = DevelopmentSeverityV8Reader(properties)
    try:
        if reader.fingerprint != DATASET_FP:
            raise ValueError("Database V8 fingerprint differs from the frozen claim")
        feed = V8Feed(reader, sessions, end)
        # V8 leaves confirmed mechanical factors unchanged; buybacks are DO_NOT_TENDER
        # and deliberately create no MechanicalAction/accounting transaction.
        strategy.adjusted_prices = adjusted_v6
        result = strategy.simulate(feed, sessions)
        stop_evidence = {}
        for label in ("primary", "stress_10bp_per_side"):
            stop = result[label]["data_quality_stop"]
            if stop:
                key = (str(stop.get("date")), str(stop.get("security_id")))
                factor = next((f for f in feed.factors if str(f["action_id"]) == str(stop.get("action_id"))), None)
                stop_evidence[label] = {"stop": stop, "universe_evidence": feed.quality_context.get(key),
                                        "factor_evidence": canonical(factor) if factor else None}
        result["data_quality_stop_evidence"] = stop_evidence
        result["input_sha256"] = feed.input_hash.hexdigest()
        result["input_rows"] = dict(feed.row_counts)
        result["factor_rows"] = len(feed.factors)
        return result
    finally:
        reader.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--db-properties", default=str(ROOT / "src/main/resources/application.properties"))
    args = parser.parse_args()
    if OUT.exists():
        raise FileExistsError(f"Immutable V8 claim/run already exists: {OUT}")
    protocol, manifest, v8_report, sessions, calendar_manifest, core_sha = static_inputs()
    end = dt.date.fromisoformat(protocol["parameters"]["end"])
    strategy.validate_range("2015-01-01", str(end))
    preflight_reader = DevelopmentSeverityV8Reader(args.db_properties)
    try:
        if preflight_reader.fingerprint != DATASET_FP:
            raise ValueError("Database V8 fingerprint differs before claim creation")
    finally:
        preflight_reader.close()
    before_safety = safety_snapshot(args.db_properties)
    prior_before = prior_artifact_fingerprints()
    OUT.mkdir(parents=True, exist_ok=False)
    claim = {
        "run_identity": RUN_ID, "strategy": strategy.STRATEGY,
        "strategy_version": "CROSS_SECTIONAL_RELATIVE_STRENGTH_V1", "strategy_fingerprint": STRATEGY_FP,
        "strategy_protocol_sha256": digest(protocol), "strategy_protocol_file_sha256": sha_file(PROTOCOL_PATH),
        "frozen_protocol_implementation_sha256": protocol["implementation_sha256"],
        "executed_strategy_module_sha256": core_sha,
        "strategy_module_hash_reconciliation": {
            "exact_match": core_sha == protocol["implementation_sha256"],
            "parameters_costs_calendar_asserted": True,
            "note": "The protocol fingerprint and parameter/cost/calendar assertions are authoritative; both the original implementation hash and the current accounting-integrated module hash are recorded.",
        },
        "dataset": DATASET, "dataset_fingerprint": DATASET_FP,
        "dataset_manifest_file_sha256": sha_file(MANIFEST_PATH), "dataset_report_file_sha256": sha_file(REPORT_PATH),
        "execution_accounting_version": ACCOUNTING_VERSION, "execution_accounting_module_sha256": sha_file(ACCOUNTING_PATH),
        "corporate_action_evidence_policy_version": EVIDENCE_POLICY_VERSION,
        "corporate_action_evidence_policy_module_sha256": sha_file(EVIDENCE_MODULE_PATH),
        "corporate_action_evidence_policy_json_sha256": sha_file(EVIDENCE_JSON_PATH),
        "identity_continuity_policy_version": "SECURITY_CONTINUITY_EVIDENCE_V1",
        "identity_continuity_module_sha256": sha_file(CONTINUITY_MODULE_PATH),
        "identity_continuity_policy_sha256": sha_file(CONTINUITY_POLICY_PATH),
        "identity_continuity_evidence_sha256": sha_file(CONTINUITY_EVIDENCE_PATH),
        "elective_event_policy_version": ELECTIVE_POLICY_VERSION,
        "elective_event_policy_module_sha256": sha_file(ELECTIVE_MODULE_PATH),
        "elective_event_policy_json_sha256": sha_file(ELECTIVE_POLICY_PATH),
        "techm_primary_evidence_json_sha256": sha_file(TECHM_EVIDENCE_PATH),
        "elective_event_election": STRATEGY_ELECTION,
        "protected_reader_policy": "nse_free_dev_v8_reader; RESERVED-DATES-AND-LOOKBACK-ISOLATION-V1; exact end cutoff 2022-12-30 for strategy feed; guarded V8 views only",
        "protected_reader_policy_module_sha256": sha_file(PROTECTED_POLICY_PATH),
        "guarded_reader_module_sha256": sha_file(READER_PATH), "v8_feed_adapter_sha256": sha_file(ADAPTER_PATH),
        "runner_module_sha256": sha_file(pathlib.Path(__file__)),
        "input_period": "2015-01-01 onward used only for frozen 253-session warm-up; strategy evaluation 2016-01-01 through 2022-12-30 per original V1 protocol",
        "parameters": strategy.PARAMETERS, "cost_model": strategy.COSTS,
        "stress_definition": "Additional 10 basis points fee per side; frozen baseline fees and 5 bp per-side slippage unchanged",
        "canonical_calendar_sha256": calendar_manifest["calendar_sha256"],
        "unsupported_event_policy": "STOP on unresolved execution-relevant event/identity/data quality affecting an open position; no fabricated settlement",
        "git_commit": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip(),
        "working_tree_dirty": True, "claimed_at": dt.datetime.now().astimezone().isoformat(),
        "pre_run_safety_fingerprints": before_safety, "prior_run_artifact_tree_sha256": prior_before,
        "previous_run_artifacts_preserved": True,
    }
    with (OUT / "claim.json").open("x") as handle:
        handle.write(json.dumps(claim, indent=2, sort_keys=True, default=str) + "\n")
    try:
        first = run_once(args.db_properties, sessions, end)
        first_hash = digest(first)
        first_robustness = enriched(first)
        (OUT / "result.json").write_text(json.dumps(first, indent=2, sort_keys=True, default=str) + "\n")
        (OUT / "robustness.json").write_text(json.dumps(first_robustness, indent=2, sort_keys=True, default=str) + "\n")

        replay = run_once(args.db_properties, sessions, end)
        replay_hash = digest(replay)
        replay_robustness = enriched(replay)
        (OUT / "replay-result.json").write_text(json.dumps(replay, indent=2, sort_keys=True, default=str) + "\n")
        (OUT / "replay-robustness.json").write_text(json.dumps(replay_robustness, indent=2, sort_keys=True, default=str) + "\n")
        replay_identical = (first_hash == replay_hash and first_robustness == replay_robustness
                            and first["input_sha256"] == replay["input_sha256"]
                            and first["trades"] == replay["trades"] and first["equity_curves"] == replay["equity_curves"]
                            and first["decision"]["classification"] == replay["decision"]["classification"])
        after_safety = safety_snapshot(args.db_properties)
        prior_after = prior_artifact_fingerprints()
        safety_unchanged = before_safety == after_safety and prior_before == prior_after
        verification = {
            "first_result_fingerprint": first_hash, "replay_result_fingerprint": replay_hash,
            "first_trade_list_sha256": digest(first["trades"]), "replay_trade_list_sha256": digest(replay["trades"]),
            "first_equity_series_sha256": digest(first["equity_curves"]), "replay_equity_series_sha256": digest(replay["equity_curves"]),
            "same_input_sha256": first["input_sha256"] == replay["input_sha256"],
            "same_trades": first["trades"] == replay["trades"],
            "same_metrics": first["primary"] == replay["primary"] and first["stress_10bp_per_side"] == replay["stress_10bp_per_side"],
            "same_hashes": first_hash == replay_hash, "same_classification": first["decision"]["classification"] == replay["decision"]["classification"],
            "replay_identical": replay_identical, "before_after_safety_fingerprints_identical": safety_unchanged,
            "prior_run_artifacts_unchanged": prior_before == prior_after,
            "after_run_safety_fingerprints": after_safety, "prior_run_artifact_tree_sha256_after": prior_after,
        }
        (OUT / "verification.json").write_text(json.dumps(verification, indent=2, sort_keys=True) + "\n")
        final_classification = first["decision"]["classification"]
        if not replay_identical or not safety_unchanged:
            final_classification = "INSUFFICIENT EVIDENCE"
        final_manifest = dict(claim)
        final_manifest.update(
            result_fingerprint=first_hash, input_sha256=first["input_sha256"],
            trade_list_sha256=digest(first["trades"]), equity_series_sha256=digest(first["equity_curves"]),
            result_classification=first["decision"]["classification"], final_classification=final_classification,
            completed_positions=first["primary"]["completed"], replay_identical=replay_identical,
            safety_unchanged=safety_unchanged, completed_at=dt.datetime.now().astimezone().isoformat())
        (OUT / "manifest.json").write_text(json.dumps(final_manifest, indent=2, sort_keys=True, default=str) + "\n")
        summary = {"claim": str(OUT / "claim.json"), "manifest": str(OUT / "manifest.json"),
                   "verification": verification, "classification": final_classification,
                   "primary": first["primary"], "stress_10bp_per_side": first["stress_10bp_per_side"],
                   "decision": first["decision"], "robustness": first_robustness,
                   "data_quality_stop_evidence": first.get("data_quality_stop_evidence")}
        print(json.dumps(summary, indent=2, sort_keys=True, default=str))
        if not replay_identical or not safety_unchanged:
            raise RuntimeError("Replay or before/after safety verification failed")
    except Exception as error:
        if not (OUT / "failure.json").exists():
            (OUT / "failure.json").write_text(json.dumps({
                "classification": "INSUFFICIENT EVIDENCE", "error_type": type(error).__name__,
                "error": str(error), "claimed_at": claim["claimed_at"]}, indent=2, sort_keys=True) + "\n")
        raise


if __name__ == "__main__":
    main()
