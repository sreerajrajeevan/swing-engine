#!/usr/bin/env python3
"""Immutable first full V7 replay of frozen CROSS_SECTIONAL_RELATIVE_STRENGTH_V1."""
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
from CrossSectionalRelativeStrengthV1V7Adapter import V7Feed
from DevelopmentSeverityV6Adapter import adjusted_v6
from DevelopmentSeverityV7Reader import DevelopmentSeverityV7Reader
from CorporateActionEvidencePolicyV2 import VERSION as EVIDENCE_POLICY_VERSION
from DevelopmentUniverse import canonical, digest, query_hash
from MechanicalEntitlementV1 import ACCOUNTING_VERSION
from NsedataSeedImport import connect
from CrossSectionalRelativeStrengthV1V6Rerun import enriched, sha_file, tree_fingerprint

RUN_ID = "CROSS_SECTIONAL_RELATIVE_STRENGTH_V1_V7_RERUN_1"
DATASET = "NSE-FREE-DEV-2015-2026-V7"
DATASET_FP = "dc78840352d18f29011e13f19cc7af67415e61a446e1cf359c1b7648a467fe5e"
STRATEGY_FP = "298e702ac792c743375813c636e877bbcb5b0d49d4821617597d44b622060e0d"
OUT = ROOT / "docs/research-runs/cross-sectional-relative-strength-v1-v7-rerun-1"
PROTOCOL_PATH = ROOT / "docs/cross-sectional-relative-strength-v1-protocol.json"
MANIFEST_PATH = ROOT / "docs/nse-free-dev-2015-2026-v7-manifest.json"
V6_RUNNER = ROOT / "tools/CrossSectionalRelativeStrengthV1V6Rerun.py"
CORE_PATH = ROOT / "tools/CrossSectionalRelativeStrengthV1.py"
ACCOUNTING_PATH = ROOT / "tools/MechanicalEntitlementV1.py"
EVIDENCE_MODULE_PATH = ROOT / "tools/CorporateActionEvidencePolicyV2.py"
EVIDENCE_JSON_PATH = ROOT / "docs/corporate-action-evidence-v2.json"
CONTINUITY_MODULE_PATH = ROOT / "tools/SecurityContinuityEvidenceV1.py"
CONTINUITY_POLICY_PATH = ROOT / "docs/security-continuity-evidence-policy-v1.json"
CONTINUITY_EVIDENCE_PATH = ROOT / "docs/security-continuity-evidence-v1.json"
PROTECTED_POLICY_PATH = ROOT / "tools/DevelopmentShield.py"
READER_PATH = ROOT / "tools/DevelopmentSeverityV7Reader.py"
ADAPTER_PATH = ROOT / "tools/CrossSectionalRelativeStrengthV1V7Adapter.py"


def _manifest_query(q, table, version_column="dataset_version"):
    query = f"SELECT {version_column},dataset_tag,fingerprint,manifest_json FROM {table} ORDER BY {version_column}"
    q.execute(query)
    rows = q.fetchall()
    return {
        "rows": len(rows),
        "sha256": query_hash(q, query),
        "fingerprints": [{"dataset_version": r[0], "dataset_tag": r[1],
                           "fingerprint": r[2],
                           "manifest_sha256": hashlib.sha256(r[3].encode()).hexdigest()}
                          for r in rows],
    }


def safety_snapshot(properties):
    """Read-only operational and dataset fingerprints; no strategy writes."""
    c = connect(properties)
    try:
        with c.cursor() as q:
            q.execute("SET SESSION CHARACTERISTICS AS TRANSACTION READ ONLY")
            c.commit()
            snapshots = {}
            for name, query in {
                "daily_price": "SELECT * FROM daily_price ORDER BY id",
                "daily_indicator": "SELECT * FROM daily_indicator ORDER BY id",
                "paper_journal": "SELECT * FROM paper_journal ORDER BY id",
                "paper_signal": "SELECT * FROM paper_signal ORDER BY id",
                "paper_trade": "SELECT * FROM paper_trade ORDER BY id",
            }.items():
                q.execute(f"SELECT count(*),min(id),max(id) FROM {name}")
                count, first_id, last_id = q.fetchone()
                snapshots[name] = {"rows": int(count), "first_id": first_id,
                                   "last_id": last_id, "sha256": query_hash(q, query)}
            tables = {
                "V1": "historical_universe_dataset", "V2": "historical_shield_dataset",
                "V3": "historical_severity_dataset", "V4_BASE": "historical_v4_base_dataset",
                "V4_SHIELD": "historical_v4_shield_dataset", "V4_SEVERITY": "historical_v4_severity_dataset",
                "V5": "historical_v5_dataset", "V6": "historical_v6_dataset",
                "V7": "nse_free_development_v7_manifest",
            }
            snapshots["research_dataset_manifests_V1_to_V7"] = {
                label: _manifest_query(q, table) for label, table in tables.items()
            }
            protected = {}
            q.execute("SELECT to_regclass('nse_free_development_v7_manifest')")
            protected["v7_manifest_visible"] = q.fetchone()[0] is not None
            snapshots["protected_dataset_reference"] = protected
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
    if digest(manifest) != DATASET_FP:
        raise ValueError("V7 on-disk manifest fingerprint mismatch")
    if manifest.get("dataset_version") != DATASET or manifest.get("dataset_tag") != "DEVELOPMENT_ONLY":
        raise ValueError("V7 dataset identity/tag mismatch")
    if protocol.get("parameters") != strategy.PARAMETERS or protocol.get("costs") != strategy.COSTS:
        raise ValueError("Frozen V1 parameters or cost model differ")
    if digest(protocol) != STRATEGY_FP:
        raise ValueError("Frozen V1 strategy fingerprint mismatch")
    if protocol.get("dataset_fingerprint") != "b225b7a77798e3204929131d794c3efa6e7ca791a7a92b55648912ef9c98c37f":
        raise ValueError("Original frozen V1 protocol was changed")
    if ACCOUNTING_VERSION != "MECHANICAL_ENTITLEMENT_V1":
        raise ValueError("Unexpected accounting version")
    if EVIDENCE_POLICY_VERSION != "CORPORATE_ACTION_EVIDENCE_V2":
        raise ValueError("Unexpected corporate-action evidence policy")
    sessions, calendar_manifest = strategy.calendar()
    if calendar_manifest["calendar_sha256"] != protocol["calendar_sha256"]:
        raise ValueError("Frozen canonical calendar differs")
    return protocol, manifest, sessions, calendar_manifest


def run_once(properties, sessions, end):
    reader = DevelopmentSeverityV7Reader(properties)
    try:
        feed = V7Feed(reader, sessions)
        # The V7 factor view is guarded and as-of filtered; retain its exact rows
        # for both analytical prices and the separately versioned execution layer.
        feed.factors = reader.factors(end)
        strategy.adjusted_prices = adjusted_v6
        result = strategy.simulate(feed, sessions)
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
        raise FileExistsError(f"Immutable claim/run path already exists: {OUT}")
    protocol, manifest, sessions, calendar_manifest = static_inputs()
    start = dt.date.fromisoformat(protocol["parameters"]["start"])
    end = dt.date.fromisoformat(protocol["parameters"]["end"])
    strategy.validate_range("2015-01-01", str(end))

    before_safety = safety_snapshot(args.db_properties)
    prior_before = prior_artifact_fingerprints()
    OUT.mkdir(parents=True, exist_ok=False)
    claim = {
        "run_identity": RUN_ID, "strategy": strategy.STRATEGY,
        "strategy_version": "CROSS_SECTIONAL_RELATIVE_STRENGTH_V1",
        "strategy_fingerprint": STRATEGY_FP, "strategy_protocol_sha256": digest(protocol),
        "strategy_protocol_file_sha256": sha_file(PROTOCOL_PATH),
        "frozen_protocol_implementation_sha256": protocol["implementation_sha256"],
        "executed_strategy_module_sha256": sha_file(CORE_PATH),
        "dataset": DATASET, "dataset_fingerprint": DATASET_FP,
        "dataset_manifest_file_sha256": sha_file(MANIFEST_PATH),
        "execution_accounting_version": ACCOUNTING_VERSION,
        "execution_accounting_module_sha256": sha_file(ACCOUNTING_PATH),
        "corporate_action_evidence_policy_version": EVIDENCE_POLICY_VERSION,
        "corporate_action_evidence_policy_module_sha256": sha_file(EVIDENCE_MODULE_PATH),
        "corporate_action_evidence_policy_json_sha256": sha_file(EVIDENCE_JSON_PATH),
        "identity_continuity_policy_version": "SECURITY_CONTINUITY_EVIDENCE_V1",
        "identity_continuity_module_sha256": sha_file(CONTINUITY_MODULE_PATH),
        "identity_continuity_policy_sha256": sha_file(CONTINUITY_POLICY_PATH),
        "identity_continuity_evidence_sha256": sha_file(CONTINUITY_EVIDENCE_PATH),
        "protected_reader_policy": "nse_free_dev_v7_reader; RESERVED-DATES-AND-LOOKBACK-ISOLATION-V1; canonical identity continuity effective-dated; protected-range denial verified",
        "protected_reader_policy_module_sha256": sha_file(PROTECTED_POLICY_PATH),
        "guarded_reader_module_sha256": sha_file(READER_PATH),
        "v7_feed_adapter_sha256": sha_file(ADAPTER_PATH),
        "runner_module_sha256": sha_file(pathlib.Path(__file__)),
        "partition": "V7 DEVELOPMENT_ONLY; trading sessions 2016-01-01 through 2022-12-30; 2015 prices used only for 253-session warm-up",
        "parameters": strategy.PARAMETERS, "cost_model": strategy.COSTS,
        "stress_definition": "Additional 10 basis points fee per side; baseline fees and 5 bp per-side slippage unchanged",
        "canonical_calendar_sha256": calendar_manifest["calendar_sha256"],
        "unsupported_event_policy": "STOP shared portfolio on unresolved held-position action/identity/data quality, unsupported mechanical action, or fractional entitlement; classify INSUFFICIENT EVIDENCE",
        "git_commit": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip(),
        "working_tree_dirty": True,
        "claimed_at": dt.datetime.now().astimezone().isoformat(),
        "pre_run_safety_fingerprints": before_safety,
        "prior_run_artifact_tree_sha256": prior_before,
        "previous_run_artifacts_preserved": True,
    }
    with (OUT / "claim.json").open("x") as f:
        f.write(json.dumps(claim, indent=2, sort_keys=True, default=str) + "\n")

    try:
        first = run_once(args.db_properties, sessions, end)
        first_fp = digest(first)
        first_robustness = enriched(first)
        (OUT / "result.json").write_text(json.dumps(first, indent=2, sort_keys=True, default=str) + "\n")
        (OUT / "robustness.json").write_text(json.dumps(first_robustness, indent=2, sort_keys=True, default=str) + "\n")

        replay = run_once(args.db_properties, sessions, end)
        replay_fp = digest(replay)
        replay_robustness = enriched(replay)
        (OUT / "replay-result.json").write_text(json.dumps(replay, indent=2, sort_keys=True, default=str) + "\n")
        (OUT / "replay-robustness.json").write_text(json.dumps(replay_robustness, indent=2, sort_keys=True, default=str) + "\n")
        replay_identical = (first_fp == replay_fp and first_robustness == replay_robustness
                            and first["input_sha256"] == replay["input_sha256"]
                            and first["trades"] == replay["trades"]
                            and first["equity_curves"] == replay["equity_curves"]
                            and first["decision"]["classification"] == replay["decision"]["classification"])

        after_safety = safety_snapshot(args.db_properties)
        prior_after = prior_artifact_fingerprints()
        safety_unchanged = before_safety == after_safety and prior_before == prior_after
        verification = {
            "first_result_fingerprint": first_fp, "replay_result_fingerprint": replay_fp,
            "first_trade_list_sha256": digest(first["trades"]), "replay_trade_list_sha256": digest(replay["trades"]),
            "first_equity_series_sha256": digest(first["equity_curves"]), "replay_equity_series_sha256": digest(replay["equity_curves"]),
            "same_input_sha256": first["input_sha256"] == replay["input_sha256"],
            "same_trades": first["trades"] == replay["trades"],
            "same_primary_and_stress_metrics": first["primary"] == replay["primary"] and first["stress_10bp_per_side"] == replay["stress_10bp_per_side"],
            "same_hashes": first_fp == replay_fp,
            "same_classification": first["decision"]["classification"] == replay["decision"]["classification"],
            "replay_identical": replay_identical,
            "before_after_safety_fingerprints_identical": safety_unchanged,
            "prior_run_artifacts_unchanged": prior_before == prior_after,
            "after_run_safety_fingerprints": after_safety,
            "prior_run_artifact_tree_sha256_after": prior_after,
        }
        (OUT / "verification.json").write_text(json.dumps(verification, indent=2, sort_keys=True) + "\n")
        classification = first["decision"]["classification"]
        if not replay_identical or not safety_unchanged:
            classification = "INSUFFICIENT EVIDENCE"
        manifest_out = dict(claim)
        manifest_out.update(result_fingerprint=first_fp, input_sha256=first["input_sha256"],
                            trade_list_sha256=digest(first["trades"]), equity_series_sha256=digest(first["equity_curves"]),
                            result_classification=first["decision"]["classification"], final_classification=classification,
                            completed_positions=first["primary"]["completed"], replay_identical=replay_identical,
                            safety_unchanged=safety_unchanged, completed_at=dt.datetime.now().astimezone().isoformat())
        (OUT / "manifest.json").write_text(json.dumps(manifest_out, indent=2, sort_keys=True, default=str) + "\n")
        print(json.dumps({"claim": str(OUT / "claim.json"), "manifest": str(OUT / "manifest.json"),
                          "verification": verification, "result_fingerprint": first_fp,
                          "classification": classification, "primary": first["primary"],
                          "stress_10bp_per_side": first["stress_10bp_per_side"],
                          "decision": first["decision"], "robustness": first_robustness},
                         indent=2, sort_keys=True, default=str))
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
