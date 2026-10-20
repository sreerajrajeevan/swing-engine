"""Fail-closed evidence rules for confirming mechanical corporate actions."""
from datetime import date
from decimal import Decimal
from fractions import Fraction
import re

VERSION = "CORPORATE_ACTION_EVIDENCE_V2"
TIER_1 = "TIER_1_OFFICIAL_NSE_PR_BC"
TIER_2 = "TIER_2_PRIMARY_SOURCE_FALLBACK"


def _day(value):
    return value if isinstance(value, date) else date.fromisoformat(str(value))


def _rational(value):
    """Parse exact rational operands, including explicit ``numerator/denominator`` strings."""
    if isinstance(value, Fraction):
        return value
    text = str(value).strip()
    if "/" in text:
        numerator, denominator = text.split("/", 1)
        return Fraction(int(numerator.strip()), int(denominator.strip()))
    return Fraction(Decimal(text))


def _exchange_terms_match(purpose, event):
    action_type = event.get("action_type")
    if action_type in ("SPLIT", "REVERSE_SPLIT"):
        match = re.search(r"\b(?:from|frm)\s*rs\.?\s*([\d,.]+).*?\bto\s*rs\.?\s*([\d,.]+)", purpose, re.I)
        return bool(match and _rational(match.group(1).replace(",", "")) == _rational(event["old_face_value"])
                    and _rational(match.group(2).replace(",", "")) == _rational(event["new_face_value"]))
    if action_type == "BONUS":
        match = re.search(r"\bbonus\s*(\d+)\s*:\s*(\d+)\b", purpose, re.I)
        return bool(match and match.group(1) == str(event["bonus_new_shares"])
                    and match.group(2) == str(event["bonus_existing_shares"]))
    if action_type == "CONFIRMED_COMBINED_MECHANICAL":
        expected = event.get("exchange_purpose")
        return bool(expected and purpose.strip().casefold() == expected.strip().casefold())
    return False


def evaluate_tier2(evidence):
    """Validate the complete fallback evidence bundle, returning a normalized record.

    A retrospective primary document is accepted only when it states a dated
    issuer approval before ex-date. This is deliberately distinct from the
    Tier-1 observed-session rule; Tier-2 availability is explicitly labelled.
    """
    required_sources = {"issuer", "exchange", "nse_pre_ex_price", "nse_ex_date_price"}
    sources = evidence.get("sources", {})
    missing = required_sources - set(sources)
    if missing:
        raise ValueError("Tier-2 evidence is incomplete: " + ",".join(sorted(missing)))
    for name in required_sources:
        source = sources[name]
        if not (source.get("url") or source.get("source_url")) or source.get("source_class") not in {
            "ISSUER_PRIMARY", "REGULATED_EXCHANGE", "OFFICIAL_NSE_BHAVCOPY"
        }:
            raise ValueError(f"Tier-2 source is not an allowed primary source: {name}")
    if sources["issuer"].get("source_class") != "ISSUER_PRIMARY":
        raise ValueError("Issuer primary evidence is required")
    if sources["exchange"].get("source_class") != "REGULATED_EXCHANGE":
        raise ValueError("Regulated-exchange action evidence is required")
    for name in ("nse_pre_ex_price", "nse_ex_date_price"):
        if sources[name].get("source_class") != "OFFICIAL_NSE_BHAVCOPY":
            raise ValueError("Official NSE raw prices are required")

    event = evidence.get("event", {})
    ex_date = _day(event["ex_date"])
    record_date = _day(event["record_date"])
    approval_date = _day(sources["issuer"].get("approval_date"))
    if approval_date >= ex_date:
        raise ValueError("Issuer approval must precede the ex-date")
    action_type = event.get("action_type")
    if not event.get("security_id") or not event.get("isin") or not event.get("symbol"):
        raise ValueError("Resolved security identity is required")
    if action_type in ("SPLIT", "REVERSE_SPLIT"):
        old_face = _rational(event.get("old_face_value"))
        new_face = _rational(event.get("new_face_value"))
        if old_face <= 0 or new_face <= 0:
            raise ValueError("Face values must be positive")
        exact_multiplier = old_face / new_face
        exact_factor = new_face / old_face
    elif action_type == "BONUS":
        new_shares = _rational(event.get("bonus_new_shares"))
        existing_shares = _rational(event.get("bonus_existing_shares"))
        if new_shares <= 0 or existing_shares <= 0:
            raise ValueError("Bonus operands must be positive")
        exact_multiplier = (new_shares + existing_shares) / existing_shares
        exact_factor = existing_shares / (new_shares + existing_shares)
    elif action_type == "CONFIRMED_COMBINED_MECHANICAL":
        components = event.get("components") or []
        if not components:
            raise ValueError("Combined mechanical action requires deterministic components")
        exact_multiplier = Fraction(1)
        exact_factor = Fraction(1)
        for component in components:
            multiplier = _rational(component.get("share_multiplier"))
            factor = _rational(component.get("price_factor"))
            if multiplier <= 0 or factor <= 0 or factor * multiplier != 1:
                raise ValueError("Combined component is not exact reciprocal mechanics")
            exact_multiplier *= multiplier
            exact_factor *= factor
    else:
        raise ValueError("Tier-2 fallback is limited to deterministic mechanical actions")
    if (_rational(event.get("share_multiplier")) != exact_multiplier
            or _rational(event.get("price_factor")) != exact_factor):
        raise ValueError("Mechanical operands do not reconcile exactly")

    issuer_facts = sources["issuer"].get("verified_fields", {})
    exchange_facts = sources["exchange"].get("verified_fields", {})
    pre = sources["nse_pre_ex_price"].get("verified_fields", {})
    ex = sources["nse_ex_date_price"].get("verified_fields", {})
    if issuer_facts.get("shareholder_approval_date") != approval_date.isoformat():
        raise ValueError("Issuer approval date is not substantiated")
    issuer_excerpt = sources["issuer"].get("verified_excerpt", "").casefold()
    action_words = {"SPLIT": ("split", "sub-division", "subdivision"),
                    "REVERSE_SPLIT": ("reverse split", "consolidation"),
                    "BONUS": ("bonus",),
                    "CONFIRMED_COMBINED_MECHANICAL": ("split", "bonus")}[action_type]
    if (not all(word in issuer_excerpt for word in action_words)
            if action_type == "CONFIRMED_COMBINED_MECHANICAL"
            else not any(word in issuer_excerpt for word in action_words)):
        raise ValueError("Issuer primary document does not describe the mechanical action")
    if issuer_facts.get("record_date") != record_date.isoformat() or _rational(
            issuer_facts.get("share_multiplier")) != exact_multiplier:
        raise ValueError("Issuer evidence does not match the event operands")
    if action_type in ("SPLIT", "REVERSE_SPLIT") and (
            _rational(issuer_facts.get("old_face_value"))
            != _rational(event["old_face_value"])
            or _rational(issuer_facts.get("new_face_value"))
            != _rational(event["new_face_value"])):
        raise ValueError("Issuer face-value terms do not match the event")
    if action_type == "BONUS" and (issuer_facts.get("bonus_new_shares") != str(event["bonus_new_shares"])
                                    or issuer_facts.get("bonus_existing_shares") != str(event["bonus_existing_shares"])):
        raise ValueError("Issuer bonus terms do not match the event")
    if issuer_facts.get("price_factor") is not None and _rational(issuer_facts["price_factor"]) != exact_factor:
        raise ValueError("Issuer price-factor operand conflicts with exact mechanics")
    if (exchange_facts.get("symbol"), exchange_facts.get("ex_date"), exchange_facts.get("record_date"),
            ) != (event["symbol"], ex_date.isoformat(), record_date.isoformat()):
        raise ValueError("Exchange corporate-action record does not match")
    purpose = exchange_facts.get("purpose", "")
    if event.get("exchange_purpose"):
        if purpose.strip().casefold() != event["exchange_purpose"].strip().casefold():
            raise ValueError("Exchange purpose differs from the pinned event")
    elif not _exchange_terms_match(purpose, event):
        raise ValueError("Exchange purpose does not independently verify the mechanical terms")
    if (_day(pre.get("trade_date")) >= ex_date or pre.get("symbol") != event["symbol"]
            or pre.get("series") != event.get("series", "EQ") or pre.get("isin") != event["isin"]
            or not pre.get("close")):
        raise ValueError("Pre-ex official NSE price/identity anchor does not match")
    if (_day(ex.get("trade_date")) != ex_date or ex.get("symbol") != event["symbol"]
            or ex.get("series") != event.get("series", "EQ") or ex.get("isin") != event["isin"]
            or any(not ex.get(field) for field in ("open", "high", "low", "close", "prev_close"))):
        raise ValueError("Ex-date official NSE price/identity anchor does not match")
    if pre.get("isin") != ex.get("isin"):
        raise ValueError("Official historical ISIN continuity is unresolved")
    return {
        "policy_version": VERSION,
        "evidence_tier": TIER_2,
        "ex_date": ex_date.isoformat(),
        "record_date": record_date.isoformat(),
        "issuer_approval_date": approval_date.isoformat(),
        "first_observed_session": None,
        "knowledge_availability": "HISTORICAL_PRIMARY_SOURCE_CONFIRMED",
        "verification": {
            "issuer_terms_match": True,
            "exchange_terms_match": True,
            "official_raw_price_discontinuity_present": True,
            "official_isin_continuity_around_ex_date": True,
            "third_party_hint_used_as_confirmation": False,
            "price_ratio_used_to_infer_action": False,
        },
    }


def factor_is_active(factor, as_of):
    """Apply Tier-1 observation or Tier-2 historical-confirmation availability."""
    day = _day(as_of)
    ex_date = _day(factor["ex_date"])
    if day < ex_date:
        return False
    tier = factor.get("evidence_tier", TIER_1)
    if tier == TIER_1:
        first = factor.get("first_observed_session")
        return first is not None and day >= _day(first)
    if tier == TIER_2:
        approval = factor.get("issuer_approval_date")
        return factor.get("knowledge_availability") == "HISTORICAL_PRIMARY_SOURCE_CONFIRMED" and approval is not None and _day(approval) < ex_date
    return False
