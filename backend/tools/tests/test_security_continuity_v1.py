import copy
import json
import sys
import unittest
from datetime import date
from decimal import Decimal as D
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from SecurityContinuityEvidenceV1 import (
    canonical_security_id, canonicalize_bar, canonicalize_position_keys,
    validate_continuity_evidence,
)
from MechanicalEntitlementV1 import MechanicalAction, apply_open_entitlements
import CrossSectionalRelativeStrengthV1 as engine
from CrossSectionalRelativeStrengthV1V7Adapter import V7Feed

ROOT = Path(__file__).resolve().parents[2]
EVIDENCE = json.loads((ROOT / "docs/security-continuity-evidence-v1.json").read_text())
OLD_ID = "bf2613a6-6cf4-47f5-ac27-f89fcaea3ccb"
NEW_ID = "d77ced34-c95a-41b0-aa78-e8735f5fc822"
ACTION_ID = "ba913463-5a14-53ce-b6e6-37343dd3e683"


class SecurityContinuityV1Test(unittest.TestCase):
    def test_verified_zensar_continuity_resolves_to_pre_identity_key(self):
        link = validate_continuity_evidence(EVIDENCE)
        self.assertEqual(link.canonical_security_id, OLD_ID)
        self.assertEqual(link.effective_session, date(2018, 9, 10))
        self.assertEqual(link.linked_canonical_action_id, ACTION_ID)
        self.assertEqual(link.evidence_status, "CONFIRMED")

    def test_symbol_alone_cannot_establish_continuity(self):
        evidence = copy.deepcopy(EVIDENCE)
        evidence["gates"]["same_issuer_name"] = False
        with self.assertRaisesRegex(ValueError, "strict continuity evidence gates"):
            validate_continuity_evidence(evidence)

    def test_every_strict_evidence_gate_is_required(self):
        for gate in ("same_issuer_name", "same_symbol", "temporally_contiguous",
                     "no_conflicting_identity_event", "official_old_identifier",
                     "official_new_identifier", "one_to_one_mapping"):
            evidence = copy.deepcopy(EVIDENCE)
            evidence["gates"][gate] = False
            with self.subTest(gate=gate), self.assertRaises(ValueError):
                validate_continuity_evidence(evidence)

    def test_merger_or_unresolved_action_never_links_identities(self):
        for action_type, status in (("MERGER", "CONFIRMED"), ("SPLIT", "AMBIGUOUS")):
            evidence = copy.deepcopy(EVIDENCE)
            evidence["action"]["action_type"] = action_type
            evidence["action"]["canonical_status"] = status
            with self.subTest(action_type=action_type, status=status), self.assertRaises(ValueError):
                validate_continuity_evidence(evidence)

    def test_post_identity_is_not_visible_before_effective_session(self):
        link = validate_continuity_evidence(EVIDENCE)
        self.assertEqual(canonical_security_id(NEW_ID, "2018-09-07", link), NEW_ID)
        self.assertEqual(canonical_security_id(NEW_ID, "2018-09-10", link), OLD_ID)
        self.assertEqual(canonical_security_id(OLD_ID, "2018-09-06", link), OLD_ID)

    def test_bar_retains_raw_identity_while_exposing_canonical_key(self):
        link = validate_continuity_evidence(EVIDENCE)
        bar = canonicalize_bar({"security_id": NEW_ID, "isin": "INE520A01027", "close": D("319.45")},
                               "2018-09-10", link)
        self.assertEqual((bar["security_id"], bar["raw_security_id"], bar["isin"]),
                         (OLD_ID, NEW_ID, "INE520A01027"))

    def test_zenar_carried_position_keeps_state_across_identifier_transition(self):
        link = validate_continuity_evidence(EVIDENCE)
        # State recorded in the immutable V6 interruption immediately before its
        # 2018-09-10 missing-bar stop, after the confirmed 10-to-2 entitlement.
        portfolio = engine.Portfolio()
        portfolio.positions[OLD_ID] = engine.Position(
            OLD_ID, "ZENSARTECH", date(2018, 9, 3), date(2018, 9, 4),
            D("338.76930000000000000"), D("268.6100000000000"), 100,
            D("33.8769300000000000000"), D("7015.9300000000000000"), held=4,
            mark=D("326.3"),
        )
        before = portfolio.positions[OLD_ID]
        state = (before.quantity, before.entry, before.stop, before.risk, before.held,
                 before.entry_fee, before.entry_cost_basis, set(before.applied_action_ids))
        post_bar = canonicalize_bar({"security_id": NEW_ID, "isin": "INE520A01027"},
                                    "2018-09-10", link)
        remapped_positions = canonicalize_position_keys(portfolio.positions, "2018-09-10", link)
        self.assertEqual(post_bar["security_id"], OLD_ID)
        self.assertEqual(list(remapped_positions), [OLD_ID])
        self.assertIs(remapped_positions[OLD_ID], before)
        self.assertEqual((before.quantity, before.entry, before.stop, before.risk, before.held,
                          before.entry_fee, before.entry_cost_basis, set(before.applied_action_ids)), state)
        self.assertEqual(len(portfolio.trades), 0)

    def test_real_split_is_applied_once_before_new_isin_bar(self):
        link = validate_continuity_evidence(EVIDENCE)
        p = engine.Position(OLD_ID, "ZENSARTECH", date(2018, 9, 3), date(2018, 9, 4),
                            D("1693.8465000000000"), D("1343.0500000000000"), 20,
                            D("33.8769300000000000000"), D("7015.9300000000000000"), held=4,
                            mark=D("1693.8465"))
        action = MechanicalAction(ACTION_ID, OLD_ID, date(2018, 9, 7), None, "SPLIT", "CONFIRMED",
                                  "MECHANICAL_ADJUSTABLE", 1, 5,
                                  evidence_tier="TIER_2_PRIMARY_SOURCE_FALLBACK",
                                  issuer_approval_date=date(2018, 8, 8),
                                  knowledge_availability="HISTORICAL_PRIMARY_SOURCE_CONFIRMED")
        ledger = []
        apply_open_entitlements({OLD_ID: p}, date(2018, 9, 7), [action], ledger)
        post_bar = canonicalize_bar({"security_id": NEW_ID, "isin": "INE520A01027"},
                                    "2018-09-10", link)
        self.assertEqual(post_bar["security_id"], p.security)
        self.assertEqual((p.quantity, p.entry, p.stop, p.risk, p.held),
                         (100, D("338.76930000000000000"), D("268.6100000000000"),
                          D("7015.9300000000000000"), 4))
        self.assertEqual(p.entry * p.quantity, D("33876.93000000000000000"))
        self.assertEqual(p.applied_action_ids, {ACTION_ID})
        self.assertEqual(len(ledger), 1)

    def test_position_rekey_collision_stops_instead_of_merging(self):
        link = validate_continuity_evidence(EVIDENCE)
        positions = {OLD_ID: object(), NEW_ID: object()}
        with self.assertRaisesRegex(ValueError, "Multiple open positions"):
            canonicalize_position_keys(positions, "2018-09-10", link)

    def test_v7_strategy_feed_blocks_confirmation_and_later_partitions(self):
        class Reader:
            fingerprint = "frozen"
            continuity = {"evidence_status": "CONFIRMED"}
            def factors(self, _): return []
        feed = V7Feed(Reader(), [])
        with self.assertRaises(PermissionError):
            list(feed.days(date(2023, 1, 3), date(2023, 1, 4)))

    def test_v7_strategy_feed_drops_action_not_known_by_development_end(self):
        class Reader:
            fingerprint = "frozen"
            continuity = {"evidence_status": "CONFIRMED"}
            def factors(self, _):
                return [{"action_id": "late", "security_id": OLD_ID,
                         "ex_date": date(2022, 12, 1), "first_observed_session": date(2023, 1, 3),
                         "numerator": 1, "denominator": 2,
                         "evidence_tier": "TIER_1_OFFICIAL_NSE_PR_BC"}]
        feed = V7Feed(Reader(), [])
        self.assertEqual(dict(feed.actions_by_day), {})


if __name__ == "__main__":
    unittest.main()
