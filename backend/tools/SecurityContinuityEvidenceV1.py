"""Strict, versioned security-identity continuity policy for historical research."""
from dataclasses import dataclass
from datetime import date

POLICY_VERSION = "SECURITY_CONTINUITY_EVIDENCE_V1"
ALLOWED_ACTIONS = {"SPLIT", "REVERSE_SPLIT", "BONUS"}
FORBIDDEN_ACTIONS = {
    "MERGER", "DEMERGER", "RIGHTS", "SCHEME", "CAPITAL_REDUCTION", "SPIN_OFF", "UNKNOWN"
}


@dataclass(frozen=True)
class SecurityContinuity:
    canonical_security_id: str
    pre_identity_id: str
    post_identity_id: str
    old_isin: str
    new_isin: str
    symbol: str
    effective_session: date
    reason: str
    linked_canonical_action_id: str
    evidence_status: str
    policy_version: str = POLICY_VERSION


def validate_continuity_evidence(evidence):
    """Return the single canonical mapping or fail closed on any missing gate."""
    if evidence.get("policy_version") != POLICY_VERSION:
        raise ValueError("Unknown security-continuity policy version")
    action = evidence.get("action", {})
    gates = evidence.get("gates", {})
    if evidence.get("pre_identity_id") == evidence.get("post_identity_id"):
        raise ValueError("Continuity requires two distinct raw identities")
    if not all((evidence.get("pre_identity_id"), evidence.get("post_identity_id"),
                evidence.get("old_isin"), evidence.get("new_isin"), evidence.get("symbol"))):
        raise ValueError("Continuity identity tuple is incomplete")
    if evidence["old_isin"] == evidence["new_isin"]:
        raise ValueError("An ISIN change is required for this continuity policy")
    if action.get("action_type") not in ALLOWED_ACTIONS or action.get("action_type") in FORBIDDEN_ACTIONS:
        raise ValueError("Corporate action is not an allowed deterministic mechanical event")
    if action.get("canonical_status") != "CONFIRMED" or not action.get("exact_operands"):
        raise ValueError("Corporate action must be confirmed with exact deterministic operands")
    if not action.get("action_id") or action.get("action_id") != evidence.get("linked_canonical_action_id"):
        raise ValueError("Continuity is not linked to the confirmed canonical action")
    if not all(gates.get(name) is True for name in (
        "same_issuer_name", "same_symbol", "temporally_contiguous", "no_conflicting_identity_event",
        "official_old_identifier", "official_new_identifier", "one_to_one_mapping")):
        raise ValueError("One or more strict continuity evidence gates failed")
    forbidden = gates.get("conflicting_action_types", [])
    if any(kind in FORBIDDEN_ACTIONS for kind in forbidden):
        raise ValueError("Conflicting economic-identity action evidence prohibits continuity")
    effective = date.fromisoformat(evidence["effective_session"])
    ex_date = date.fromisoformat(action["ex_date"])
    if effective <= ex_date:
        raise ValueError("Identifier continuity cannot begin before the verified post-event session")
    return SecurityContinuity(
        canonical_security_id=evidence["pre_identity_id"],
        pre_identity_id=evidence["pre_identity_id"],
        post_identity_id=evidence["post_identity_id"],
        old_isin=evidence["old_isin"],
        new_isin=evidence["new_isin"],
        symbol=evidence["symbol"],
        effective_session=effective,
        reason="CONFIRMED_MECHANICAL_ACTION_ISIN_TRANSITION",
        linked_canonical_action_id=action["action_id"],
        evidence_status="CONFIRMED",
    )


def canonical_security_id(raw_security_id, as_of, continuity):
    """Map only on/after the evidence-backed effective session; preserve raw IDs."""
    raw_id = str(raw_security_id)
    day = date.fromisoformat(str(as_of)) if not isinstance(as_of, date) else as_of
    if raw_id == continuity.post_identity_id and day >= continuity.effective_session:
        return continuity.canonical_security_id
    return raw_id


def canonicalize_bar(raw_bar, as_of, continuity):
    result = dict(raw_bar)
    raw_id = str(raw_bar.get("raw_security_id", raw_bar["security_id"]))
    result["raw_security_id"] = raw_id
    result["security_id"] = canonical_security_id(raw_id, as_of, continuity)
    return result


def canonicalize_position_keys(positions, as_of, continuity):
    """Rekey open-position mappings without changing position objects or their state."""
    result = {}
    for raw_id, position in positions.items():
        canonical_id = canonical_security_id(raw_id, as_of, continuity)
        if canonical_id in result:
            raise ValueError("Multiple open positions resolve to one canonical security")
        result[canonical_id] = position
    return result
