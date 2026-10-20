"""V7-only canonical-identity feed adapter; this module does not run the strategy."""
from collections import defaultdict
from datetime import date, timedelta
from decimal import Decimal

import CrossSectionalRelativeStrengthV1 as strategy
from DevelopmentShield import protected_window
from MechanicalEntitlementV1 import MechanicalAction


class V7Feed:
    def __init__(self, reader, sessions):
        if not reader.fingerprint or reader.continuity["evidence_status"] != "CONFIRMED":
            raise ValueError("V7 continuity-aware reader is not frozen/confirmed")
        self.reader = reader
        self.sessions = sessions
        self.input_hash = __import__("hashlib").sha256()
        self.row_counts = defaultdict(int)
        self.actions_by_day = defaultdict(list)
        for factor in reader.factors("2022-12-30"):
            evidence_tier = factor.get("evidence_tier", "TIER_1_OFFICIAL_NSE_PR_BC")
            if evidence_tier == "TIER_1_OFFICIAL_NSE_PR_BC":
                if factor.get("first_observed_session") is None or factor["first_observed_session"] > date(2022, 12, 30):
                    continue
            elif evidence_tier == "TIER_2_PRIMARY_SOURCE_FALLBACK":
                if (factor.get("knowledge_availability") != "HISTORICAL_PRIMARY_SOURCE_CONFIRMED"
                        or factor.get("issuer_approval_date") is None
                        or factor["issuer_approval_date"] >= factor["ex_date"]):
                    continue
            else:
                continue
            action = MechanicalAction(
                action_id=str(factor["action_id"]), security_id=str(factor["security_id"]),
                ex_date=factor["ex_date"], first_observed_session=factor["first_observed_session"],
                action_type="COMBINED_MECHANICAL", canonical_status="CONFIRMED",
                adjustment_eligibility="MECHANICAL_ADJUSTABLE",
                price_factor_numerator=int(factor["numerator"]),
                price_factor_denominator=int(factor["denominator"]),
                evidence_tier=evidence_tier,
                issuer_approval_date=factor.get("issuer_approval_date"),
                knowledge_availability=factor.get("knowledge_availability", "FIRST_OBSERVED_SESSION"),
            )
            self.actions_by_day[factor["ex_date"]].append(action)

    def days(self, start, end):
        if protected_window(start, end) or end > date.fromisoformat("2022-12-30"):
            raise PermissionError("V7 strategy feeds cannot access protected/future partitions")
        current = date(start.year, start.month, 1)
        while current <= end:
            following = (current.replace(day=28) + timedelta(days=4)).replace(day=1)
            begin, finish = max(start, current), min(end, following - timedelta(days=1))
            if protected_window(begin, finish):
                raise PermissionError("V7 monthly query overlaps a protected partition")
            prices = self.reader.read(begin, finish, "prices")
            universe = self.reader.read(begin, finish, "universe")
            by_day, flags = defaultdict(dict), defaultdict(dict)
            for record in prices:
                day, key = record["trade_date"], str(record["security_id"])
                if day not in self.sessions:
                    raise ValueError("V7 price row is outside the canonical NSE calendar")
                if key in by_day[day]:
                    raise ValueError("Multiple raw identities resolve to the same security/session")
                bar = strategy.Bar(key, day, record["symbol"],
                                   *(Decimal(record[name]) for name in ("open", "high", "low", "close")))
                by_day[day][key] = bar
                self.input_hash.update(strategy.canonical(record).encode() + b"\n")
                self.row_counts["prices"] += 1
            for record in universe:
                key = str(record["security_id"])
                if key in flags[record["trade_date"]]:
                    raise ValueError("Duplicate canonical security/session eligibility row")
                flags[record["trade_date"]][key] = record
                self.input_hash.update(strategy.canonical(record).encode() + b"\n")
                self.row_counts["universe"] += 1
            for day in self.sessions:
                if begin <= day <= finish:
                    yield day, by_day.get(day, {}), flags.get(day, {})
            current = following
