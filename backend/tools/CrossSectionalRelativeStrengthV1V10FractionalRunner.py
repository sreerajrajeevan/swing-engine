#!/usr/bin/env python3
"""New immutable V10 runner binding the frozen fractional policy to the guarded V10 dataset."""
import argparse
import contextlib
import hashlib
import json
import pathlib
import subprocess
import sys
from datetime import date
import importlib.metadata
import platform
from decimal import Decimal
from fractions import Fraction

ROOT = pathlib.Path(__file__).resolve().parent.parent
REPO_ROOT = ROOT.parent
sys.path.insert(0, str(ROOT / "tools"))

import CrossSectionalRelativeStrengthV1V9Runner as frozen_v9
import FractionalMechanicalEntitlementV1 as fractional_accounting
from DevelopmentSeverityV10Reader import DevelopmentSeverityV10Reader, V10, V10_FINGERPRINT
from CrossSectionalRelativeStrengthV1V10Adapter import V10Feed
from DevelopmentUniverse import digest

RUN_ID = "CROSS_SECTIONAL_RELATIVE_STRENGTH_V1_V10_FRACTIONAL_RERUN_1"
CLAIM_DIR = ROOT / "docs/research-runs/cross-sectional-relative-strength-v1-v10-fractional-rerun-1"
CLAIM_PATH = CLAIM_DIR / "claim.json"
RESULT_PATH = CLAIM_DIR / "result.json"
REPLAY_PATH = CLAIM_DIR / "replay-verification.json"
EXPECTED_STRATEGY_FINGERPRINT = "298e702ac792c743375813c636e877bbcb5b0d49d4821617597d44b622060e0d"
EXPECTED_POLICY_SHA256 = "c22aa2b51b2b4c352152a8575a680de5f464327b9fbd0927f2aa1c4264e06bce"
EXPECTED_EXECUTION_SHA256 = "7faf5083115e0c6699c22af679aa6b1c3ccaa8b91cb48eb1b559eed81c9e14b3"
SOURCE_FREEZE_COMMIT = "4caef38147d82db9508e677b1b391b1163a7a7cf"
SOURCE_MANIFEST_COMMIT = "18265890704410caa7f0e7c3f8d1ee4ca1ec4b36"
FRACTIONAL_POLICY_COMMIT = "7405808db165aeb3db6725920ee6c5fed23beaec"
RUNNER_FREEZE_MANIFEST = ROOT / "docs/research-source-freezes/v10-fractional-runner-freeze.json"
RUNNER_SEMANTIC_DIFF = ROOT / "docs/research-source-freezes/v10-fractional-runner-semantic-diff.json"


def _sha(data):
    return hashlib.sha256(data).hexdigest()


def _git(*args):
    return subprocess.check_output(["git"] + list(args), cwd=str(REPO_ROOT))


def validate_runtime():
    import psycopg2
    version = importlib.metadata.version("psycopg2-binary")
    if sys.version_info[:3] != (3, 9, 6):
        raise ValueError("Expected frozen CPython 3.9.6 runtime")
    if version != "2.9.12" or not psycopg2.__version__.startswith("2.9.12"):
        raise ValueError("Expected psycopg2-binary 2.9.12")
    return {"python": sys.version, "executable": sys.executable,
            "platform": platform.platform(), "architecture": platform.machine(),
            "psycopg2_binary": version, "psycopg2": psycopg2.__version__}


def validate_static_wiring():
    protocol, sessions, calendar_manifest, base_versions = frozen_v9.validate_static_wiring()
    validate_runtime()
    if protocol.get("dataset_fingerprint") != frozen_v9.strategy.FP:
        raise ValueError("Frozen V1 strategy protocol fingerprint input differs")
    if frozen_v9.PROTOCOL_FINGERPRINT != EXPECTED_STRATEGY_FINGERPRINT:
        raise ValueError("Frozen V1 strategy fingerprint mismatch")
    if base_versions.get("execution_accounting") != "MECHANICAL_ENTITLEMENT_V1":
        raise ValueError("Base V9 runner accounting source changed")
    if fractional_accounting.ACCOUNTING_VERSION != "FRACTIONAL_MECHANICAL_ENTITLEMENT_V1":
        raise ValueError("Fractional accounting version mismatch")
    if _sha(pathlib.Path(fractional_accounting.__file__).read_bytes()) != EXPECTED_EXECUTION_SHA256:
        raise ValueError("Frozen fractional execution source hash mismatch")
    policy_path = ROOT / "docs/fractional-mechanical-entitlement-v1.json"
    if _sha(policy_path.read_bytes()) != EXPECTED_POLICY_SHA256:
        raise ValueError("Frozen fractional policy hash mismatch")
    versions = dict(base_versions)
    versions["execution_accounting"] = fractional_accounting.ACCOUNTING_VERSION
    return protocol, sessions, calendar_manifest, versions


def _position_checkpoint(position, quality):
    context = quality.get((str(position.entry_day), position.security), {})
    return {
        "canonicalSecurityId": position.security,
        "rawSecurityId": context.get("raw_security_id"),
        "symbol": context.get("symbol") or position.symbol,
        "ISIN": context.get("isin"),
        "quantity": position.quantity,
        "entryDate": str(position.entry_day),
        "entryPrice": str(position.entry),
        "stopPrice": str(position.stop),
        "initialRiskAmount": str(position.risk),
        "entryCostBasis": str(position.entry_cost_basis),
        "holdingSessionCount": position.held,
        "appliedActionIds": sorted(position.applied_action_ids),
    }


def _checkpoint(portfolio, day, feed, actions, variant):
    quality = feed.quality_context
    positions = []
    for key in sorted(portfolio.positions):
        position = portfolio.positions[key]
        context = quality.get((str(day), key), {})
        positions.append({
            "canonicalSecurityId": position.security,
            "rawSecurityId": context.get("raw_security_id"),
            "symbol": context.get("symbol") or position.symbol,
            "ISIN": context.get("isin"),
            "quantity": position.quantity,
            "entryDate": str(position.entry_day),
            "entryPrice": str(position.entry),
            "stopPrice": str(position.stop),
            "initialRiskAmount": str(position.risk),
            "entryCostBasis": str(position.entry_cost_basis),
            "mark": str(position.mark),
            "entryFee": str(position.entry_fee),
            "holdingSessionCount": position.held,
            "appliedActionIds": sorted(position.applied_action_ids),
        })
    stop = portfolio.abort or {}
    stop_key = (str(day), str(stop.get("security_id", "")))
    return {
        "boundarySession": str(day),
        "portfolio": variant,
        "stop": stop,
        "stopDataQualityContext": quality.get(stop_key, {}),
        "actionEvidence": [
            {"action_id": action.action_id, "security_id": action.security_id,
             "action_type": action.action_type, "ex_date": str(action.ex_date),
             "canonical_status": action.canonical_status,
             "price_factor": "{}/{}".format(action.price_factor_numerator, action.price_factor_denominator)}
            for action in actions if action.action_id == stop.get("action_id")],
        "cash": str(portfolio.cash),
        "portfolioEquity": str(portfolio.equity()),
        "realizedPnL": str(portfolio.realized),
        "signals": portfolio.signals,
        "fills": portfolio.fills,
        "completedTrades": len(portfolio.trades),
        "openPositionCount": len(positions),
        "positions": positions,
    }


def _rational_market_value(fraction_text, price):
    fraction = Fraction(fraction_text)
    value = fraction * Fraction(Decimal(str(price)))
    return "{}/{}".format(value.numerator, value.denominator)


def _add_fractional_diagnostics(reader, result):
    """Enrich diagnostics only after simulation; the values never enter execution."""
    ledger_sets = result.get("entitlement_ledgers", {})
    requests = set()
    for rows in ledger_sets.values():
        for row in rows:
            if row.get("fractionalEntitlementDiscarded"):
                requests.add((row["session"], row["security_id"]))
    bars = {}
    for session_text, security_id in sorted(requests):
        session = date.fromisoformat(session_text)
        rows = reader.read(session, session, "prices")
        match = next((row for row in rows if str(row["security_id"]) == str(security_id)), None)
        if match is not None:
            bars[(session_text, security_id)] = match
    for rows in ledger_sets.values():
        for row in rows:
            if not row.get("fractionalEntitlementDiscarded"):
                continue
            bar = bars.get((row["session"], row["security_id"]))
            row["fractionalEstimatedOpenValueDiagnosticOnly"] = (
                None if bar is None else _rational_market_value(row["fractionalQuantity"], bar["open"]))
            row["fractionalEstimatedCloseValueDiagnosticOnly"] = (
                None if bar is None else _rational_market_value(row["fractionalQuantity"], bar["close"]))
            row["fractionalDiagnosticBarAvailable"] = bar is not None
            row["fractionalEstimatedValueEntersCashOrPnl"] = False


def _concentration(trades):
    by_security = {}
    for trade in trades:
        by_security[trade["security_id"]] = by_security.get(trade["security_id"], Decimal(0)) + Decimal(str(trade["pnl"]))
    ordered = sorted(by_security.items(), key=lambda item: (-item[1], str(item[0])))
    total = sum((value for _, value in ordered), Decimal(0))
    def group(n):
        amount = sum((value for _, value in ordered[:n]), Decimal(0))
        return {"net_pnl": str(amount), "share_of_total_net_pnl": (str(amount / total) if total else None),
                "securities": [key for key, _ in ordered[:n]]}
    return {"top_1": group(1), "top_2": group(2), "top_5": group(5)}


def _sharpe(curve):
    values = [Decimal(str(row["equity"])) for row in curve]
    if len(values) < 3:
        return None
    returns = [float(current / previous - 1) for previous, current in zip(values, values[1:]) if previous]
    if len(returns) < 2:
        return None
    import statistics
    deviation = statistics.stdev(returns)
    return None if deviation == 0 else statistics.mean(returns) / deviation * (252 ** 0.5)


@contextlib.contextmanager
def _bind_fractional_accounting(reader, feed):
    """Temporarily replace only the simulator's accounting function/version.

    Stop capture is observational. Fractional open/close market values are read
    back after simulation and never exposed to the simulator before decisions.
    """
    strategy = frozen_v9.strategy
    old_apply = strategy.apply_open_entitlements
    old_version = strategy.ACCOUNTING_VERSION
    old_step = strategy.Portfolio.step
    checkpoints = []
    variants = {}

    def observed_step(portfolio, day, bars, quality, ranking=None, stops=None, actions=()):
        if id(portfolio) not in variants:
            variants[id(portfolio)] = "primary" if not variants else "stress_10bp_per_side"
        ok = old_step(portfolio, day, bars, quality, ranking, stops, actions)
        if not ok:
            checkpoints.append(_checkpoint(portfolio, day, feed, actions, variants[id(portfolio)]))
        return ok

    strategy.apply_open_entitlements = fractional_accounting.apply_open_entitlements
    strategy.ACCOUNTING_VERSION = fractional_accounting.ACCOUNTING_VERSION
    strategy.Portfolio.step = observed_step
    try:
        yield checkpoints
    finally:
        strategy.apply_open_entitlements = old_apply
        strategy.ACCOUNTING_VERSION = old_version
        strategy.Portfolio.step = old_step


def _augment_result(reader, result, checkpoints, claim):
    _add_fractional_diagnostics(reader, result)
    for metric_name, trades_name in (
            ("primary", "primary"),
            ("stress_10bp_per_side", "stress")):
        metrics = result[metric_name]
        trades = result["trades"][trades_name]
        curve = result["equity_curves"][trades_name]
        metrics["sharpe_annualized_252_sessions"] = _sharpe(curve)
        metrics["security_profit_concentration"] = _concentration(trades)
    result["full_open_position_checkpoint"] = checkpoints or None
    result["run_claim_id"] = RUN_ID
    result["run_claim_sha256"] = _sha(CLAIM_PATH.read_bytes())
    result["runner_freeze_manifest_sha256"] = _sha(RUNNER_FREEZE_MANIFEST.read_bytes())
    result["dataset_fingerprint"] = V10_FINGERPRINT
    result["strategy_fingerprint"] = EXPECTED_STRATEGY_FINGERPRINT
    result["execution_accounting_version"] = fractional_accounting.ACCOUNTING_VERSION
    result["cost_model"] = claim["cost_model"]
    result["classification"] = result["decision"]["classification"]
    return result


def _execution_hashes(result):
    strategy = frozen_v9.strategy
    return {
        "trade_list_sha256": _sha(strategy.canonical(result["trades"]).encode("utf-8")),
        "equity_series_sha256": _sha(strategy.canonical(result["equity_curves"]).encode("utf-8")),
        "metrics_sha256": _sha(strategy.canonical({
            "primary": result["primary"], "stress_10bp_per_side": result["stress_10bp_per_side"],
            "decision": result["decision"]}).encode("utf-8")),
        "input_sha256": result["input_sha256"],
        "result_sha256": _sha(strategy.canonical(result).encode("utf-8")),
        "classification": result["decision"]["classification"],
    }


def _verify_frozen_files(claim):
    manifest_bytes = RUNNER_FREEZE_MANIFEST.read_bytes()
    if _sha(manifest_bytes) != claim["runner_freeze_manifest_sha256"]:
        raise ValueError("Runner source-freeze manifest differs from immutable claim")
    manifest = json.loads(manifest_bytes)
    for entry in manifest["execution_files"]:
        path = REPO_ROOT / entry["path"]
        working_hash = _sha(path.read_bytes())
        stored = _git("show", manifest["runner_freeze_commit"] + ":" + entry["path"])
        if working_hash != entry["sha256"] or _sha(stored) != entry["sha256"]:
            raise ValueError("Execution source is not byte-recoverable: " + entry["path"])
    return manifest


def load_claim():
    claim = json.loads(CLAIM_PATH.read_text())
    if claim.get("run_id") != RUN_ID or claim.get("status") != "FROZEN_PRE_RUN_CLAIM":
        raise ValueError("Missing or invalid immutable V10 fractional run claim")
    manifest = _verify_frozen_files(claim)
    protocol, _, _, versions = validate_static_wiring()
    if claim["dataset_fingerprint"] != V10_FINGERPRINT or claim["strategy_fingerprint"] != EXPECTED_STRATEGY_FINGERPRINT:
        raise ValueError("Run claim strategy/dataset fingerprint mismatch")
    if claim["runner_freeze_commit"] != manifest["runner_freeze_commit"]:
        raise ValueError("Run claim points to another runner source freeze")
    if claim["fractional_execution_sha256"] != EXPECTED_EXECUTION_SHA256:
        raise ValueError("Run claim fractional execution hash mismatch")
    if claim["fractional_policy_sha256"] != EXPECTED_POLICY_SHA256:
        raise ValueError("Run claim fractional policy hash mismatch")
    if versions["execution_accounting"] != claim["execution_accounting_version"]:
        raise ValueError("Run claim accounting binding mismatch")
    if claim["parameters"] != protocol["parameters"] or claim["cost_model"] != protocol["costs"]:
        raise ValueError("Run claim parameters/costs differ from frozen V1 protocol")
    return claim


def run_fresh(db_properties, claim):
    protocol, sessions, _, _ = validate_static_wiring()
    end_day = date.fromisoformat(protocol["parameters"]["end"])
    frozen_v9.strategy.validate_range("2015-01-01", end_day.isoformat())
    reader = DevelopmentSeverityV10Reader(db_properties)
    try:
        if reader.fingerprint != claim["dataset_fingerprint"]:
            raise ValueError("Live V10 fingerprint differs from the pre-run claim")
        # Pass a datetime.date to the unchanged V8 feed comparator; the old CLI
        # path supplied a string and failed before simulation on date-valued actions.
        feed = V10Feed(reader, sessions, end_day)
        frozen_v9.strategy.adjusted_prices = frozen_v9.adjusted_v6
        with _bind_fractional_accounting(reader, feed) as checkpoints:
            result = frozen_v9.strategy.simulate(feed, sessions)
        return _augment_result(reader, result, checkpoints, claim)
    finally:
        reader.close()


def _write_new(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("x") as stream:
        json.dump(value, stream, indent=2, sort_keys=True, default=str)
        stream.write("\n")


def execute(db_properties):
    claim = load_claim()
    if RESULT_PATH.exists() or REPLAY_PATH.exists():
        raise FileExistsError("Run artifacts already exist; claims are one-time")
    result = run_fresh(db_properties, claim)
    hashes = _execution_hashes(result)
    result["reproducibility"] = hashes
    _write_new(RESULT_PATH, result)
    return result


def replay(db_properties):
    claim = load_claim()
    baseline = json.loads(RESULT_PATH.read_text())
    current = run_fresh(db_properties, claim)
    hashes = _execution_hashes(current)
    expected = baseline["reproducibility"]
    comparisons = {key: hashes.get(key) == expected.get(key) for key in expected}
    if not all(comparisons.values()):
        _write_new(REPLAY_PATH, {"status": "MISMATCH", "comparisons": comparisons,
                                 "expected": expected, "actual": hashes})
        raise RuntimeError("V10 fractional deterministic replay mismatch")
    report = {"status": "IDENTICAL_REPLAY", "comparisons": comparisons,
              "expected": expected, "actual": hashes,
              "dataset_fingerprint": claim["dataset_fingerprint"],
              "strategy_fingerprint": claim["strategy_fingerprint"]}
    _write_new(REPLAY_PATH, report)
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--db-properties", default=str(ROOT / "src/main/resources/application.properties"))
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--execute", action="store_true")
    mode.add_argument("--replay", action="store_true")
    args = parser.parse_args()
    result = execute(args.db_properties) if args.execute else replay(args.db_properties)
    if args.execute:
        print(json.dumps({"run_id": RUN_ID, "classification": result["classification"],
                          "reproducibility": result["reproducibility"],
                          "primary": result["primary"],
                          "stress_10bp_per_side": result["stress_10bp_per_side"],
                          "full_open_position_checkpoint": result["full_open_position_checkpoint"]},
                         indent=2, sort_keys=True, default=str))
    else:
        print(json.dumps(result, indent=2, sort_keys=True))


if __name__ == "__main__":
    main()
