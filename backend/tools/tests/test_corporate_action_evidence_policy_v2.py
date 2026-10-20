import copy
import unittest

from CorporateActionEvidencePolicyV2 import evaluate_tier2, factor_is_active


def evidence():
    return {
        "event": {
            "security_id": "bf2613a6-6cf4-47f5-ac27-f89fcaea3ccb",
            "symbol": "ZENSARTECH", "isin": "INE520A01019", "action_type": "SPLIT",
            "old_face_value": "10", "new_face_value": "2", "share_multiplier": "5",
            "price_factor": "0.2", "ex_date": "2018-09-07", "record_date": "2018-09-10",
            "exchange_purpose": "Sub-division from Rs. 10/- to Rs. 2/- per share",
        },
        "sources": {
            "issuer": {"source_class": "ISSUER_PRIMARY", "url": "https://issuer.test/doc",
                "approval_date": "2018-08-08", "verified_fields": {
                    "action_type": "SPLIT", "shareholder_approval_date": "2018-08-08", "old_face_value": "10",
                    "new_face_value": "2", "record_date": "2018-09-10", "share_multiplier": "5", "price_factor": "0.2"},
                "verified_excerpt": "Shareholders approved the share split from face value Rs. 10 to Rs. 2."},
            "exchange": {"source_class": "REGULATED_EXCHANGE", "url": "https://exchange.test/action",
                "verified_fields": {"symbol": "ZENSARTECH", "ex_date": "2018-09-07",
                    "record_date": "2018-09-10", "purpose": "Sub-division from Rs. 10/- to Rs. 2/- per share"}},
            "nse_pre_ex_price": {"source_class": "OFFICIAL_NSE_BHAVCOPY", "url": "https://nse.test/pre",
                "verified_fields": {"trade_date": "2018-09-06", "symbol": "ZENSARTECH", "series": "EQ",
                    "isin": "INE520A01019", "close": "1676.15"}},
            "nse_ex_date_price": {"source_class": "OFFICIAL_NSE_BHAVCOPY", "url": "https://nse.test/ex",
                "verified_fields": {"trade_date": "2018-09-07", "symbol": "ZENSARTECH", "series": "EQ",
                    "isin": "INE520A01019", "open": "343", "high": "349.7", "low": "320",
                    "close": "326.3", "prev_close": "1676.15"}},
        },
    }


class CorporateActionEvidencePolicyV2Test(unittest.TestCase):
    def test_full_primary_fallback_bundle_passes_and_does_not_forge_first_seen(self):
        result = evaluate_tier2(evidence())
        self.assertEqual("TIER_2_PRIMARY_SOURCE_FALLBACK", result["evidence_tier"])
        self.assertIsNone(result["first_observed_session"])
        self.assertEqual("HISTORICAL_PRIMARY_SOURCE_CONFIRMED", result["knowledge_availability"])

    def test_general_rule_accepts_a_different_exact_face_value_split(self):
        e = copy.deepcopy(evidence())
        e["event"].update(symbol="OTHERCO", isin="INE999A01011", old_face_value="20", new_face_value="4",
                          exchange_purpose="Sub-division from Rs. 20/- to Rs. 4/- per share")
        del e["event"]["exchange_purpose"]
        e["sources"]["issuer"]["verified_fields"].update(old_face_value="20", new_face_value="4")
        e["sources"]["issuer"]["verified_excerpt"] = "Shareholders approved the sub-division from face value Rs. 20 to Rs. 4."
        e["sources"]["exchange"]["verified_fields"].update(symbol="OTHERCO", purpose="Sub-division from Rs. 20/- to Rs. 4/- per share")
        for name in ("nse_pre_ex_price", "nse_ex_date_price"):
            e["sources"][name]["verified_fields"].update(symbol="OTHERCO", isin="INE999A01011")
        self.assertEqual("TIER_2_PRIMARY_SOURCE_FALLBACK", evaluate_tier2(e)["evidence_tier"])

    def test_exact_bonus_thirds_are_supported_without_decimal_approximation(self):
        e = evidence()
        e["event"].update(
            symbol="WIPRO", isin="INE075A01022", action_type="BONUS",
            bonus_new_shares="1", bonus_existing_shares="3",
            share_multiplier="4/3", price_factor="3/4",
            ex_date="2019-03-06", record_date="2019-03-07",
        )
        e["event"].pop("exchange_purpose", None)
        e["sources"]["issuer"].update(approval_date="2019-02-22")
        e["sources"]["issuer"]["verified_fields"].update(
            shareholder_approval_date="2019-02-22", record_date="2019-03-07",
            bonus_new_shares="1", bonus_existing_shares="3",
            share_multiplier="4/3", price_factor="3/4",
        )
        e["sources"]["issuer"]["verified_excerpt"] = "Members approved the bonus shares."
        e["sources"]["exchange"]["verified_fields"].update(
            symbol="WIPRO", ex_date="2019-03-06", record_date="2019-03-07",
            purpose="Bonus 1:3",
        )
        e["sources"]["nse_pre_ex_price"]["verified_fields"].update(
            trade_date="2019-03-05", symbol="WIPRO", isin="INE075A01022", close="363.6",
        )
        e["sources"]["nse_ex_date_price"]["verified_fields"].update(
            trade_date="2019-03-06", symbol="WIPRO", isin="INE075A01022",
            open="274.4", high="285.9", low="273.1", close="277.45", prev_close="363.6",
        )
        result = evaluate_tier2(e)
        self.assertEqual("TIER_2_PRIMARY_SOURCE_FALLBACK", result["evidence_tier"])
        self.assertIsNone(result["first_observed_session"])

    def test_missing_any_evidence_tier_fails_closed(self):
        e = evidence()
        del e["sources"]["exchange"]
        with self.assertRaisesRegex(ValueError, "incomplete"):
            evaluate_tier2(e)

    def test_vendor_hint_cannot_replace_issuer_or_exchange_evidence(self):
        e = evidence()
        e["sources"]["exchange"]["source_class"] = "THIRD_PARTY_VENDOR"
        with self.assertRaisesRegex(ValueError, "not an allowed primary source"):
            evaluate_tier2(e)

    def test_issuer_approval_must_precede_ex_date(self):
        e = evidence()
        e["sources"]["issuer"]["approval_date"] = "2018-09-07"
        with self.assertRaisesRegex(ValueError, "must precede"):
            evaluate_tier2(e)

    def test_unresolved_or_changed_isin_fails(self):
        e = evidence()
        e["sources"]["nse_ex_date_price"]["verified_fields"]["isin"] = "INE520A01027"
        with self.assertRaisesRegex(ValueError, "does not match|continuity"):
            evaluate_tier2(e)

    def test_no_action_effect_before_ex_date(self):
        factor = {"ex_date": "2018-09-07", "first_observed_session": None,
                  "evidence_tier": "TIER_2_PRIMARY_SOURCE_FALLBACK",
                  "knowledge_availability": "HISTORICAL_PRIMARY_SOURCE_CONFIRMED",
                  "issuer_approval_date": "2018-08-08"}
        self.assertFalse(factor_is_active(factor, "2018-09-06"))
        self.assertTrue(factor_is_active(factor, "2018-09-07"))

    def test_tier1_requires_observed_session_and_ex_date(self):
        factor = {"ex_date": "2018-09-07", "first_observed_session": "2018-09-10",
                  "evidence_tier": "TIER_1_OFFICIAL_NSE_PR_BC"}
        self.assertFalse(factor_is_active(factor, "2018-09-07"))
        self.assertFalse(factor_is_active(factor, "2018-09-09"))
        self.assertTrue(factor_is_active(factor, "2018-09-10"))


if __name__ == "__main__":
    unittest.main()
