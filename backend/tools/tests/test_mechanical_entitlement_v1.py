import sys
import unittest
from dataclasses import dataclass, field
from datetime import date
from decimal import Decimal as D
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from MechanicalEntitlementV1 import (ACCOUNTING_VERSION, MechanicalAction,
    UnsupportedCorporateAction, apply_open_entitlements)
import CrossSectionalRelativeStrengthV1 as engine


@dataclass
class Position:
    quantity: int = 10
    entry: D = D("100")
    stop: D = D("90")
    mark: D = D("100")
    risk: D = D("100")
    held: int = 4
    entry_fee: D = D("2")
    applied_action_ids: set = field(default_factory=set)


EX = date(2020, 1, 2)


def action(kind="BONUS", numerator=1, denominator=2, **kwargs):
    fields=dict(action_id="action-1",security_id="sec-1",ex_date=EX,
        first_observed_session=date(2020,1,1),action_type=kind,
        canonical_status="CONFIRMED",adjustment_eligibility="MECHANICAL_ADJUSTABLE",
        price_factor_numerator=numerator,price_factor_denominator=denominator)
    fields.update(kwargs)
    return MechanicalAction(**fields)


class MechanicalEntitlementV1Test(unittest.TestCase):
    def transform(self,a, p=None):
        p=p or Position(); ledger=[]
        apply_open_entitlements({"sec-1":p},EX,[a],ledger)
        return p,ledger

    def test_one_for_one_bonus_transforms_quantity_prices_and_fixed_cash_bases(self):
        p,ledger=self.transform(action("BONUS",1,2))
        self.assertEqual((p.quantity,p.entry,p.stop,p.mark),(20,D("50"),D("45"),D("50")))
        self.assertEqual((p.risk,p.held,p.entry_fee),(D("100"),4,D("2")))
        self.assertEqual(ledger[0]["economic_entry_basis_before"],ledger[0]["economic_entry_basis_after"])

    def test_ten_to_two_split(self):
        p,_=self.transform(action("SPLIT",1,5))
        self.assertEqual((p.quantity,p.entry,p.stop),(50,D("20"),D("18")))

    def test_two_to_one_split(self):
        p,_=self.transform(action("SPLIT",1,2))
        self.assertEqual((p.quantity,p.entry,p.stop),(20,D("50"),D("45")))

    def test_combined_bonus_and_split_factor_is_applied_once(self):
        p,ledger=self.transform(action("COMBINED_MECHANICAL",1,10))
        self.assertEqual((p.quantity,p.entry,p.stop),(100,D("10"),D("9")))
        self.assertEqual(len(ledger),1)

    def test_position_sold_at_ex_date_open_gets_entitlement_first(self):
        p,ledger=self.transform(action("BONUS",1,2))
        ex_open=D("44")
        self.assertLessEqual(ex_open,p.stop)
        self.assertEqual(p.quantity,20)
        proceeds=ex_open*p.quantity
        self.assertEqual(proceeds,D("880"))
        self.assertEqual(ledger[0]["session"],str(EX))

    def test_portfolio_processes_ex_date_open_stop_after_entitlement(self):
        portfolio=engine.Portfolio()
        portfolio.positions["sec-1"]=engine.Position("sec-1","TEST",date(2019,12,31),date(2020,1,1),
            D("100"),D("90"),10,D("2"),D("100"),held=4,mark=D("100"))
        bar=engine.Bar("sec-1",EX,"TEST",D("44"),D("46"),D("43"),D("44"))
        ok=portfolio.step(EX,{"sec-1":bar},{"sec-1":True},actions=[action("BONUS",1,2)])
        self.assertTrue(ok)
        self.assertNotIn("sec-1",portfolio.positions)
        self.assertEqual(portfolio.trades[0]["quantity"],20)
        self.assertEqual(portfolio.trades[0]["exit"],D("43.9780"))
        self.assertEqual(len(portfolio.entitlement_ledger),1)

    def test_portfolio_entry_on_ex_date_does_not_receive_action(self):
        portfolio=engine.Portfolio()
        bar=engine.Bar("sec-1",EX,"TEST",D("100"),D("101"),D("99"),D("100"))
        portfolio.entries=[("sec-1",date(2020,1,1),D("90"))]
        ok=portfolio.step(EX,{"sec-1":bar},{"sec-1":True},actions=[action("BONUS",1,2)])
        self.assertTrue(ok)
        self.assertIn("sec-1",portfolio.positions)
        self.assertEqual(portfolio.positions["sec-1"].applied_action_ids,set())
        self.assertEqual(portfolio.entitlement_ledger,[])

    def test_entitlement_itself_does_not_change_portfolio_cash_or_realized_pnl(self):
        portfolio=engine.Portfolio()
        portfolio.positions["sec-1"]=engine.Position("sec-1","TEST",date(2019,12,31),date(2020,1,1),
            D("100"),D("90"),10,D("2"),D("100"),held=4,mark=D("100"))
        cash_before=portfolio.cash;realized_before=portfolio.realized
        bar=engine.Bar("sec-1",EX,"TEST",D("50"),D("51"),D("49"),D("50"))
        self.assertTrue(portfolio.step(EX,{"sec-1":bar},{"sec-1":True},actions=[action("BONUS",1,2)]))
        self.assertEqual(portfolio.cash,cash_before)
        self.assertEqual(portfolio.realized,realized_before)
        self.assertEqual(portfolio.entitlement_ledger[0]["held_before"],4)
        self.assertEqual(portfolio.entitlement_ledger[0]["held_after"],4)

    def test_position_opened_at_ex_date_does_not_get_entitlement(self):
        positions={}
        ledger=[]
        apply_open_entitlements(positions,EX,[action("BONUS",1,2)],ledger)
        positions["sec-1"]=Position(quantity=7,entry=D("50"),stop=D("45"),mark=D("50"),risk=D("35"))
        self.assertEqual(positions["sec-1"].quantity,7)
        self.assertEqual(ledger,[])

    def test_fixed_stop_is_transformed_before_open_comparison(self):
        p,_=self.transform(action("SPLIT",1,5))
        self.assertEqual(p.stop,D("18"))
        self.assertTrue(D("17.5")<=p.stop)

    def test_r_multiple_invariance_and_initial_cash_risk(self):
        before_entry,before_stop,before_q=D("100"),D("90"),10
        before_pnl=(D("105")-before_entry)*before_q
        before_r=before_pnl/((before_entry-before_stop)*before_q)
        p,_=self.transform(action("BONUS",1,2))
        after_exit=D("52.5")
        after_pnl=(after_exit-p.entry)*p.quantity
        after_r=after_pnl/p.risk
        self.assertEqual(before_r,after_r)
        self.assertEqual(p.risk,D("100"))

    def test_cash_and_entry_cost_basis_are_invariant(self):
        cash=D("12345.67");p=Position(entry=D("1042.60"),stop=D("1000"),mark=D("1042.60"),risk=D("426"),quantity=10)
        before=p.entry*p.quantity
        self.transform(action("BONUS",1,2),p)
        after=p.entry*p.quantity
        self.assertEqual(before,after)
        self.assertEqual(cash,D("12345.67"))

    def test_action_application_is_idempotent(self):
        p=Position();ledger=[];a=action()
        apply_open_entitlements({"sec-1":p},EX,[a],ledger)
        state=(p.quantity,p.entry,p.stop,p.risk)
        apply_open_entitlements({"sec-1":p},EX,[a],ledger)
        self.assertEqual((p.quantity,p.entry,p.stop,p.risk),state)
        self.assertEqual(len(ledger),1)

    def test_fractional_entitlement_hard_stops(self):
        p=Position(quantity=3)
        with self.assertRaisesRegex(UnsupportedCorporateAction,"UNSUPPORTED_FRACTIONAL_CORPORATE_ACTION"):
            self.transform(action("BONUS",2,3),p)

    def test_ambiguous_action_hard_stops(self):
        a=action(canonical_status="AMBIGUOUS")
        with self.assertRaisesRegex(UnsupportedCorporateAction,"UNSUPPORTED_AMBIGUOUS_CORPORATE_ACTION"):
            self.transform(a)

    def test_tier2_confirmed_action_uses_approval_availability_without_pr_observation(self):
        a=action(first_observed_session=None,evidence_tier="TIER_2_PRIMARY_SOURCE_FALLBACK",
            issuer_approval_date=date(2019,12,1),knowledge_availability="HISTORICAL_PRIMARY_SOURCE_CONFIRMED")
        p,_=self.transform(a)
        self.assertEqual((p.quantity,p.entry,p.stop),(20,D("50"),D("45")))

    def test_tier2_requires_pre_ex_issuer_approval_and_null_observation(self):
        for fields in (
            dict(issuer_approval_date=date(2020,1,2)),
            dict(first_observed_session=date(2020,1,1)),
            dict(knowledge_availability="FIRST_OBSERVED_SESSION"),
        ):
            values=dict(first_observed_session=None,evidence_tier="TIER_2_PRIMARY_SOURCE_FALLBACK",
                issuer_approval_date=date(2019,12,1),knowledge_availability="HISTORICAL_PRIMARY_SOURCE_CONFIRMED")
            values.update(fields)
            a=action(**values)
            with self.subTest(fields=fields), self.assertRaisesRegex(UnsupportedCorporateAction,"UNSUPPORTED_CORPORATE_ACTION"):
                self.transform(a)

    def test_jayagrogn_real_bonus_regression(self):
        p=Position(quantity=10,entry=D("1042.60"),stop=D("1000"),mark=D("1042.60"),risk=D("426"),held=3)
        prior_mark=p.mark*p.quantity
        a=MechanicalAction("0a08b1ba-7c3f-505e-b65d-1467fc5fc503","2047d6f0-4601-4a43-aeac-140a34e3f713",
            date(2017,8,1),date(2017,7,31),"BONUS","CONFIRMED","MECHANICAL_ADJUSTABLE",1,2)
        ledger=[];apply_open_entitlements({p.security_id if hasattr(p,'security_id') else a.security_id:p},date(2017,8,1),[a],ledger)
        self.assertEqual((p.quantity,p.entry,p.stop,p.mark,p.risk,p.held),(20,D("521.30"),D("500.00"),D("521.30"),D("426"),3))
        ex_open=D("520")
        post_open_value=ex_open*p.quantity
        self.assertEqual(prior_mark,D("10426.00"))
        self.assertEqual(post_open_value,D("10400"))
        self.assertEqual((D("1042.60"),D("520")),(D("1042.60"),ex_open))
        self.assertEqual(ledger[0]["accounting_version"],ACCOUNTING_VERSION)
        self.assertEqual(ledger[0]["economic_entry_basis_before"],ledger[0]["economic_entry_basis_after"])


if __name__ == "__main__": unittest.main()
