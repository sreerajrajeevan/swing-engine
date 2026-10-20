#!/usr/bin/env python3
"""Wire the frozen V1 simulator to the guarded V9 dataset; never runs on import."""
import argparse
import json
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "tools"))

import CrossSectionalRelativeStrengthV1 as strategy
from CorporateActionEvidencePolicyV2 import VERSION as EVIDENCE_POLICY_VERSION
from CrossSectionalRelativeStrengthV1V9Adapter import V9Feed
from DevelopmentSeverityV6Adapter import adjusted_v6
from DevelopmentSeverityV9Reader import DevelopmentSeverityV9Reader, V9, V9_FINGERPRINT
from ElectiveCorporateActionPolicyV1 import STRATEGY_ELECTION, VERSION as ELECTIVE_POLICY_VERSION
from MechanicalEntitlementV1 import ACCOUNTING_VERSION
from SecurityContinuityEvidenceV1 import POLICY_VERSION as CONTINUITY_POLICY_VERSION
from DevelopmentUniverse import digest

PROTOCOL_PATH = ROOT / "docs/cross-sectional-relative-strength-v1-protocol.json"
CONTINUITY_POLICY_PATH = ROOT / "docs/security-continuity-evidence-policy-v1.json"
ELECTIVE_POLICY_PATH = ROOT / "docs/elective-corporate-action-policy-v1.json"
PROTOCOL_FINGERPRINT = "298e702ac792c743375813c636e877bbcb5b0d49d4821617597d44b622060e0d"


def validate_static_wiring():
    protocol = json.loads(PROTOCOL_PATH.read_text())
    if digest(protocol) != PROTOCOL_FINGERPRINT:
        raise ValueError("Frozen V1 strategy protocol fingerprint mismatch")
    if protocol.get("parameters") != strategy.PARAMETERS or protocol.get("costs") != strategy.COSTS:
        raise ValueError("Frozen V1 parameters or cost model differ")
    sessions, calendar_manifest = strategy.calendar()
    if calendar_manifest["calendar_sha256"] != protocol["calendar_sha256"]:
        raise ValueError("Frozen canonical NSE calendar differs")
    versions = {
        "execution_accounting": ACCOUNTING_VERSION,
        "corporate_action_evidence": EVIDENCE_POLICY_VERSION,
        "identity_continuity": CONTINUITY_POLICY_VERSION,
        "elective_corporate_action": ELECTIVE_POLICY_VERSION,
    }
    if versions != {
            "execution_accounting": "MECHANICAL_ENTITLEMENT_V1",
            "corporate_action_evidence": "CORPORATE_ACTION_EVIDENCE_V2",
            "identity_continuity": "SECURITY_CONTINUITY_EVIDENCE_V1",
            "elective_corporate_action": "ELECTIVE_CORPORATE_ACTION_POLICY_V1"}:
        raise ValueError("Frozen V1 execution policy versions differ")
    if STRATEGY_ELECTION != "DO_NOT_TENDER":
        raise ValueError("Frozen V1 elective-event election differs")
    continuity_policy = json.loads(CONTINUITY_POLICY_PATH.read_text())
    elective_policy = json.loads(ELECTIVE_POLICY_PATH.read_text())
    if continuity_policy.get("version") != CONTINUITY_POLICY_VERSION:
        raise ValueError("Frozen security-continuity policy data differs")
    if (elective_policy.get("version") != ELECTIVE_POLICY_VERSION
            or elective_policy.get("portfolio", {}).get("cross_sectional_relative_strength_v1_election")
            != STRATEGY_ELECTION):
        raise ValueError("Frozen elective-event policy data differs")
    return protocol, sessions, calendar_manifest, versions


def open_v9_feed(db_properties, end_date=None):
    """Open the verified V9 reader/feed without starting the simulator."""
    protocol, sessions, calendar_manifest, versions = validate_static_wiring()
    end_date = end_date or protocol["parameters"]["end"]
    strategy.validate_range("2015-01-01", str(end_date))
    reader = DevelopmentSeverityV9Reader(db_properties)
    try:
        if reader.fingerprint != V9_FINGERPRINT:
            raise ValueError("Database V9 fingerprint differs from the frozen dataset")
        feed = V9Feed(reader, sessions, end_date)
        return reader, feed, sessions
    except Exception:
        reader.close()
        raise


def run_once(db_properties):
    """Run the unchanged simulator only when called explicitly by an operator."""
    reader, feed, sessions = open_v9_feed(db_properties)
    try:
        strategy.adjusted_prices = adjusted_v6
        return strategy.simulate(feed, sessions)
    finally:
        reader.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--db-properties", default=str(ROOT / "src/main/resources/application.properties"))
    parser.add_argument("--execute", action="store_true",
                        help="Explicitly start the frozen V1 simulator against V9")
    args = parser.parse_args()
    if not args.execute:
        protocol, sessions, calendar_manifest, versions = validate_static_wiring()
        print(json.dumps({"dataset": V9, "dataset_fingerprint": V9_FINGERPRINT,
                          "strategy_fingerprint": PROTOCOL_FINGERPRINT,
                          "calendar_sha256": calendar_manifest["calendar_sha256"],
                          "execution_versions": versions,
                          "ranking_sessions": len(sessions),
                          "status": "WIRED_NOT_EXECUTED",
                          "elective_event_election": STRATEGY_ELECTION}, indent=2, sort_keys=True))
        return
    result = run_once(args.db_properties)
    print(json.dumps(result, indent=2, sort_keys=True, default=str))


if __name__ == "__main__":
    main()
