"""Conservative event policy for elective tender-offer buybacks.

This policy changes only cross-sectional development cleanliness. It never
adjusts prices or models an election, settlement, or share cancellation.
"""
import re

VERSION = "ELECTIVE_CORPORATE_ACTION_POLICY_V1"
EVENT_CATEGORY = "BUYBACK_TENDER_OFFER"
WINDOW_SEVERITY = "NON_MECHANICAL_OPTIONAL_EVENT"
PORTFOLIO_EFFECT = "OPTIONAL_NO_ACTION_BY_DEFAULT"
STRATEGY_ELECTION = "DO_NOT_TENDER"

_TYPE_VALUES = {
    "BUYBACK", "TENDERBUYBACK", "BUYBACKTENDER", "BUYBACKOFFER",
    "TENDERBUYBACKOFFER",
}
_BUYBACK_PURPOSE = re.compile(r"\b(?:TENDER\s+)?BUY\s*[- ]?\s*BACK\b", re.IGNORECASE)
_STRONGER_EVENT = re.compile(
    r"\b(?:RIGHTS?|RHTS|MERGER|AMALGAMATION|DEMERGER|DEMERG|SPLIT|SPLT|BONUS|"
    r"CONSOLIDATION|CAPITAL\s*REDUCTION|SCHEME|RESTRUCTURING)\b",
    re.IGNORECASE,
)


def normalize_action_type(value):
    return re.sub(r"[^A-Z0-9]", "", (value or "").upper())


def is_unambiguous_buyback(action_type, purpose_raw):
    """True only for explicitly typed and worded tender/buyback observations.

    Price-changing or complex terms take precedence when a purpose combines
    them with buyback wording. Rights remains contaminating under prior policy.
    """
    purpose = purpose_raw or ""
    return (normalize_action_type(action_type) in _TYPE_VALUES
            and bool(_BUYBACK_PURPOSE.search(purpose))
            and not bool(_STRONGER_EVENT.search(purpose)))


def event_record(*, status, source_reported_ex_date=None, record_date=None):
    """Return non-mechanical accounting semantics shared by all buybacks."""
    return {
        "event_category": EVENT_CATEGORY,
        "event_status": status,
        "source_reported_ex_date": source_reported_ex_date,
        "mechanical_effective_date": None,
        "record_date": record_date,
        "portfolio_effect": PORTFOLIO_EFFECT,
        "strategy_election": STRATEGY_ELECTION,
        "price_adjustment_factor": None,
        "share_multiplier": None,
        "quantity_change": None,
        "cash_movement": None,
        "realized_pnl": None,
    }
