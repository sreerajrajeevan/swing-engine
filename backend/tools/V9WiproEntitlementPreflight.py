#!/usr/bin/env python3
"""Diagnostic-only V9 state checkpoint before the 2019-03-06 WIPRO bonus."""
import argparse
import hashlib
import importlib
import importlib.metadata
import json
import pathlib
import subprocess
import sys
from datetime import date
from decimal import Decimal
from fractions import Fraction

from V9DiagnosticStopReader import (
    DiagnosticStopBeforeSession,
    V9DiagnosticStopFeed,
    V9DiagnosticStopReader,
)

ROOT = pathlib.Path(__file__).resolve().parent.parent
REPO_ROOT = ROOT.parent
SOURCE_FREEZE_COMMIT = "4caef38147d82db9508e677b1b391b1163a7a7cf"
SOURCE_MANIFEST_COMMIT = "18265890704410caa7f0e7c3f8d1ee4ca1ec4b36"
SOURCE_MANIFEST_PATH = "backend/docs/research-source-freezes/v9-execution-source-freeze.json"
EXPECTED_DATASET_FINGERPRINT = "0241a110d87d4ad5d3bb667cd0fae3c1b927af0d53d68ab4cce87626318f7ef9"
STOP_BEFORE_SESSION = date(2019, 3, 6)
REQUIRED_DRIVER = "psycopg2-binary==2.9.12"


class V9PreflightRuntimeUnavailable(RuntimeError):
    def __init__(self, runtime):
        self.runtime = runtime
        super().__init__("V9_PREFLIGHT_RUNTIME_UNAVAILABLE")


def _git(repoRoot, *args):
    return subprocess.check_output(["git"] + list(args), cwd=str(repoRoot))


def verify_source_freeze(repoRoot=REPO_ROOT):
    """Verify pinned source and working bytes for all 38 frozen inputs."""
    sourceManifestRaw = _git(
        repoRoot, "show", SOURCE_MANIFEST_COMMIT + ":" + SOURCE_MANIFEST_PATH)
    manifest = json.loads(sourceManifestRaw.decode("utf-8"))
    names = _git(repoRoot, "diff", "--name-only",
                 SOURCE_FREEZE_COMMIT, SOURCE_MANIFEST_COMMIT).decode().splitlines()
    if names != [SOURCE_MANIFEST_PATH]:
        raise ValueError("Manifest commit contains changes beyond the source manifest")
    entries = []
    for section in ("execution_files", "runtime_and_validation_inputs", "validation_files"):
        entries.extend((entry["path"], entry["sha256"]) for entry in manifest[section])
    if len(entries) != 38:
        raise ValueError("Expected 38 frozen source/input hashes, found {}".format(len(entries)))
    verified = []
    for path, expected in entries:
        frozen = _git(repoRoot, "show", SOURCE_FREEZE_COMMIT + ":" + path)
        working = (repoRoot / path).read_bytes()
        frozenSha = hashlib.sha256(frozen).hexdigest()
        workingSha = hashlib.sha256(working).hexdigest()
        if frozenSha != expected or workingSha != expected:
            raise ValueError("Frozen source hash mismatch: {}".format(path))
        verified.append({"path": path, "sha256": expected})
    return {"source_freeze_commit": SOURCE_FREEZE_COMMIT,
            "source_manifest_commit": SOURCE_MANIFEST_COMMIT,
            "manifest_commit_changed_only_manifest": True,
            "frozen_input_count": len(verified), "files": verified}


def inspect_runtime():
    """Describe the existing interpreter and required database driver."""
    runtime = {"sys_executable": sys.executable,
               "python_version": sys.version,
               "required_database_driver": REQUIRED_DRIVER,
               "database_driver_available": False,
               "database_driver_version": None}
    try:
        driver = importlib.import_module("psycopg2")
    except ImportError as exc:
        runtime["database_driver_error"] = str(exc)
        return runtime
    runtime["database_driver_available"] = True
    runtime["database_driver_version"] = getattr(driver, "__version__", None)
    try:
        runtime["database_distribution_version"] = importlib.metadata.version("psycopg2-binary")
    except importlib.metadata.PackageNotFoundError:
        runtime["database_distribution_version"] = "unknown"
    return runtime


def _simulate_frame(exc, simulateFunction):
    tb = exc.__traceback__
    while tb is not None:
        if tb.tb_frame.f_code is simulateFunction.__code__:
            return tb.tb_frame
        tb = tb.tb_next
    raise RuntimeError("V9_CHECKPOINT_OBSERVABILITY_UNAVAILABLE")


def _text(value):
    return None if value is None else str(value)


def _position_record(position, metadata):
    return {
        "canonicalSecurityId": position.security,
        "rawSecurityId": metadata.get("raw_security_id"),
        "symbol": metadata.get("symbol") or position.symbol,
        "ISIN": metadata.get("isin"),
        "quantity": position.quantity,
        "entryDate": str(position.entry_day),
        "entryPrice": _text(position.entry),
        "stopPrice": _text(position.stop),
        "initialRiskAmount": _text(position.risk),
        "entryCostBasis": _text(position.entry_cost_basis),
        "holdingSessionCount": position.held,
    }


def _portfolio_checkpoint(portfolio, rankingWeeks, lastDate, metadata):
    from CrossSectionalRelativeStrengthV1 import canonical

    positions = [_position_record(portfolio.positions[key], metadata.get(key, {}))
                 for key in sorted(portfolio.positions)]
    return {
        "rankingWeeks": rankingWeeks,
        "signals": portfolio.signals,
        "fills": portfolio.fills,
        "completedTrades": len(portfolio.trades),
        "openPositionCount": len(positions),
        "cash": _text(portfolio.cash),
        "portfolioEquity": _text(portfolio.equity()),
        "realizedPnL": _text(portfolio.realized),
        "lastProcessedSession": lastDate,
        "tradeListThroughLastProcessedSessionSha256": hashlib.sha256(
            canonical(portfolio.trades).encode("utf-8")).hexdigest(),
        "equitySeriesThroughLastProcessedSessionSha256": hashlib.sha256(
            canonical(portfolio.curve).encode("utf-8")).hexdigest(),
        "positions": positions,
    }


def _checkpoint_from_exception(exc, strategy, reader):
    frame = _simulate_frame(exc, strategy.simulate)
    local = frame.f_locals
    portfolios = local.get("portfolios")
    if not isinstance(portfolios, list) or len(portfolios) != 2:
        raise RuntimeError("V9_CHECKPOINT_OBSERVABILITY_UNAVAILABLE")
    processed = portfolios[0].curve[-1]["date"] if portfolios[0].curve else None
    if processed != "2019-03-05":
        raise RuntimeError("Checkpoint did not end on 2019-03-05: {}".format(processed))
    lastDate = date.fromisoformat(processed)
    rows = reader.read(lastDate, lastDate, "universe")
    metadata = {str(row["security_id"]): row for row in rows}
    actionId = "169dc532-be65-5345-80d5-7ca359b71436"
    output = {
        "boundarySession": processed,
        "rankingWeeks": local.get("weeks"),
        "primary": _portfolio_checkpoint(portfolios[0], local.get("weeks"), processed, metadata),
        "stress10bpPerSide": _portfolio_checkpoint(portfolios[1], local.get("weeks"), processed, metadata),
        "wiproActionAppliedBeforeBoundary": any(
            entry.get("action_id") == actionId
            for portfolio in portfolios for entry in portfolio.entitlement_ledger),
    }
    if output["wiproActionAppliedBeforeBoundary"]:
        raise RuntimeError("WIPRO ex-date action was applied before its session")
    return output


def _wipro_preflight(checkpoint):
    primary = checkpoint["primary"]
    positions = [p for p in primary["positions"]
                 if p["ISIN"] == "INE075A01022" or p["symbol"] == "WIPRO"]
    if len(positions) != 1:
        return {"classification": "NO_OPEN_WIPRO_POSITION", "quantity": None,
                "exact_entitlement": None}
    position = positions[0]
    quantity = position["quantity"]
    entitlement = Fraction(quantity * 4, 3)
    result = {"symbol": "WIPRO", "ISIN": "INE075A01022", "old_quantity": quantity,
              "exact_entitlement": "{}/{}".format(entitlement.numerator, entitlement.denominator),
              "share_multiplier": "4/3", "price_factor": "3/4"}
    if entitlement.denominator != 1:
        result["classification"] = "UNSUPPORTED_FRACTIONAL_CORPORATE_ACTION"
        return result
    result.update({"classification": "SUPPORTED", "new_quantity": entitlement.numerator,
                   "entry_price_after": str(Decimal(position["entryPrice"]) * Decimal(3) / Decimal(4)),
                   "stop_price_after": str(Decimal(position["stopPrice"]) * Decimal(3) / Decimal(4))})
    return result


def run_preflight(dbProperties, artifactPath=None):
    sourceVerification = verify_source_freeze()
    runtime = inspect_runtime()
    if not runtime["database_driver_available"]:
        raise V9PreflightRuntimeUnavailable(runtime)

    import CrossSectionalRelativeStrengthV1V9Runner as frozenRunner
    protocol, sessions, calendarManifest, versions = frozenRunner.validate_static_wiring()
    reader = frozenRunner.DevelopmentSeverityV9Reader(dbProperties)
    try:
        if reader.fingerprint != EXPECTED_DATASET_FINGERPRINT:
            raise ValueError("V9 dataset fingerprint mismatch")
        runtime["reader_initialization"] = "PASS"
        runtime["database_driver_version"] = importlib.import_module("psycopg2").__version__
        guarded = V9DiagnosticStopReader(reader, STOP_BEFORE_SESSION)
        baseFeed = frozenRunner.V9Feed(
            guarded, sessions, date(2019, 3, 5).isoformat())
        feed = V9DiagnosticStopFeed(baseFeed, guarded, STOP_BEFORE_SESSION)
        frozenRunner.strategy.adjusted_prices = frozenRunner.adjusted_v6
        try:
            frozenRunner.strategy.simulate(feed, sessions)
        except DiagnosticStopBeforeSession as exc:
            if (exc.requestedSession != STOP_BEFORE_SESSION
                    or exc.stopBeforeSession != STOP_BEFORE_SESSION):
                raise
            checkpoint = _checkpoint_from_exception(exc, frozenRunner.strategy, guarded)
        else:
            raise RuntimeError("Frozen simulator did not reach the diagnostic stop boundary")
        result = {
            "notice": "THIS IS A DIAGNOSTIC STATE RECONSTRUCTION, NOT A BACKTEST OR RESEARCH RESULT.",
            "source_verification": sourceVerification,
            "dataset_fingerprint": reader.fingerprint,
            "strategy_fingerprint": frozenRunner.PROTOCOL_FINGERPRINT,
            "execution_versions": versions,
            "runtime": runtime,
            "stopBeforeSession": STOP_BEFORE_SESSION.isoformat(),
            "boundary_diagnostics": checkpoint,
            "wipro_entitlement_preflight": _wipro_preflight(checkpoint),
        }
        if artifactPath is not None:
            target = pathlib.Path(artifactPath)
            target.parent.mkdir(parents=True, exist_ok=True)
            with target.open("x") as stream:
                json.dump(result, stream, indent=2, sort_keys=True)
                stream.write("\n")
        return result
    finally:
        reader.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--db-properties", default=str(ROOT / "src/main/resources/application.properties"))
    parser.add_argument("--output", default=str(ROOT / "docs/research-preflights/v9-wipro-entitlement-preflight-1.json"))
    parser.add_argument("--execute", action="store_true",
                        help="Run the read-only, bounded V9 diagnostic replay")
    args = parser.parse_args()
    if not args.execute:
        print(json.dumps({"status": "HARNESS_ONLY_NOT_EXECUTED",
                          "source_verification": verify_source_freeze(),
                          "runtime": inspect_runtime()}, indent=2, sort_keys=True))
        return
    try:
        print(json.dumps(run_preflight(args.db_properties, args.output),
                         indent=2, sort_keys=True))
    except V9PreflightRuntimeUnavailable as exc:
        print(json.dumps({"status": "V9_PREFLIGHT_RUNTIME_UNAVAILABLE",
                          "runtime": exc.runtime}, indent=2, sort_keys=True))
        raise SystemExit(2)


if __name__ == "__main__":
    main()
