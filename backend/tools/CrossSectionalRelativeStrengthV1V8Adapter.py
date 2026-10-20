"""Read-only V8 feed for the unchanged Cross-Sectional Relative Strength V1."""
import hashlib
from collections import defaultdict
from datetime import date, timedelta
from decimal import Decimal

import CrossSectionalRelativeStrengthV1 as strategy
from DevelopmentShield import protected_window
from MechanicalEntitlementV1 import MechanicalAction


class V8Feed:
    def __init__(self, reader, sessions, end_date):
        if not reader.fingerprint:
            raise ValueError("V8 guarded reader is not frozen/verified")
        self.reader = reader
        self.sessions = sessions
        self.input_hash = hashlib.sha256()
        self.row_counts = defaultdict(int)
        self.quality_context = {}
        self.actions_by_day = defaultdict(list)
        self.factors = reader.factors(end_date)
        self.input_hash.update(strategy.canonical(self.factors).encode() + b"\n")
        for factor in self.factors:
            tier = factor.get("evidence_tier", "TIER_1_OFFICIAL_NSE_PR_BC")
            if tier == "TIER_1_OFFICIAL_NSE_PR_BC":
                if factor.get("first_observed_session") is None or factor["first_observed_session"] > end_date:
                    continue
            elif tier == "TIER_2_PRIMARY_SOURCE_FALLBACK":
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
                evidence_tier=tier, issuer_approval_date=factor.get("issuer_approval_date"),
                knowledge_availability=factor.get("knowledge_availability", "FIRST_OBSERVED_SESSION"))
            self.actions_by_day[factor["ex_date"]].append(action)

    def days(self, start, end):
        if protected_window(start, end) or end > date.fromisoformat("2022-12-30"):
            raise PermissionError("V8 strategy feed cannot access protected/future partitions")
        current = date(start.year, start.month, 1)
        while current <= end:
            following = (current.replace(day=28) + timedelta(days=4)).replace(day=1)
            begin, finish = max(start, current), min(end, following - timedelta(days=1))
            if protected_window(begin, finish) or finish > date.fromisoformat("2022-12-30"):
                raise PermissionError("V8 monthly query overlaps protected or later data")
            prices = self.reader.read(begin, finish, "prices")
            universe = self.reader.read(begin, finish, "universe")
            by_day, flags = defaultdict(dict), defaultdict(dict)
            for row in prices:
                day, key = row["trade_date"], str(row["security_id"])
                if day not in self.sessions:
                    raise ValueError(f"V8 price row outside canonical NSE calendar: {day}")
                if key in by_day[day]:
                    raise ValueError(f"Duplicate canonical security/session in V8 prices: {key}/{day}")
                by_day[day][key] = strategy.Bar(
                    key, day, row["symbol"],
                    *(Decimal(row[column]) for column in ("open", "high", "low", "close")))
                self.input_hash.update(strategy.canonical(row).encode() + b"\n")
                self.row_counts["prices"] += 1
            for row in universe:
                day, key = row["trade_date"], str(row["security_id"])
                if key in flags[day]:
                    raise ValueError(f"Duplicate canonical security/session in V8 eligibility: {key}/{day}")
                source_row = row
                # The frozen V1 quality gate already stops source conflicts.
                # Route unresolved identity conflicts through that same fail-closed
                # path without changing candidate ranking or adding a strategy filter.
                if row.get("identity_conflict") and not row.get("source_conflict"):
                    row = dict(row)
                    row["source_conflict"] = True
                    self.row_counts["identity_conflicts_failed_closed"] += 1
                flags[day][key] = row
                self.quality_context[(str(day), key)] = {
                    field: row.get(field) for field in (
                        "symbol", "isin", "action_evidence_quality", "data_quality_reason",
                        "action_quarantined", "quarantine_severities", "action_categories",
                        "source_conflict", "instrument_excluded", "development_research_eligible")}
                self.input_hash.update(strategy.canonical(source_row).encode() + b"\n")
                self.row_counts["universe"] += 1
            for day in self.sessions:
                if begin <= day <= finish:
                    yield day, by_day.get(day, {}), flags.get(day, {})
            current = following
