"""Versioned accounting for confirmed mechanical corporate actions.

Raw market bars are never changed here.  A canonical action is applied only
to a carried position at the beginning of its ex-date session.
"""
from dataclasses import dataclass
from decimal import Decimal, localcontext
from fractions import Fraction


ACCOUNTING_VERSION = "MECHANICAL_ENTITLEMENT_V1"
MECHANICAL_TYPES = {"SPLIT", "REVERSE_SPLIT", "BONUS", "COMBINED_MECHANICAL"}


class UnsupportedCorporateAction(RuntimeError):
    def __init__(self, code, action_id=None):
        self.code = code
        self.action_id = action_id
        super().__init__(code if action_id is None else f"{code}:{action_id}")


@dataclass(frozen=True)
class MechanicalAction:
    action_id: str
    security_id: str
    ex_date: object
    first_observed_session: object
    action_type: str
    canonical_status: str
    adjustment_eligibility: str
    price_factor_numerator: int
    price_factor_denominator: int
    resolved: bool = True
    deterministic: bool = True
    evidence_tier: str = "TIER_1_OFFICIAL_NSE_PR_BC"
    issuer_approval_date: object = None
    knowledge_availability: str = "FIRST_OBSERVED_SESSION"

    @property
    def price_factor(self):
        return Fraction(self.price_factor_numerator, self.price_factor_denominator)

    @property
    def share_multiplier(self):
        return Fraction(1, 1) / self.price_factor


def _decimal_fraction(value):
    return Fraction(value) if isinstance(value, Decimal) else Fraction(Decimal(str(value)))


def _decimal_times_fraction(value, factor):
    """Return a high precision decimal view; the exact operands stay rational."""
    with localcontext() as ctx:
        ctx.prec = 50
        return (Decimal(factor.numerator) / Decimal(factor.denominator)) * value


def at_or_below(price, position, basis="stop"):
    """Compare a raw Decimal bar price to the exact transformed stop basis."""
    exact = getattr(position, f"{basis}_exact", None)
    return _decimal_fraction(price) <= exact if exact is not None else price <= getattr(position, basis)


def _validate_action(action, session):
    if action.ex_date != session:
        raise UnsupportedCorporateAction("UNSUPPORTED_CORPORATE_ACTION", action.action_id)
    if action.evidence_tier == "TIER_1_OFFICIAL_NSE_PR_BC":
        if action.first_observed_session is None or action.first_observed_session > session:
            raise UnsupportedCorporateAction("UNSUPPORTED_CORPORATE_ACTION", action.action_id)
    elif action.evidence_tier == "TIER_2_PRIMARY_SOURCE_FALLBACK":
        # Tier-2 historical confirmation deliberately has no fabricated PR
        # observation date. Its dated issuer approval is the source-availability
        # evidence; entitlement still activates only on the real ex-date.
        if (action.first_observed_session is not None
                or action.knowledge_availability != "HISTORICAL_PRIMARY_SOURCE_CONFIRMED"
                or action.issuer_approval_date is None
                or action.issuer_approval_date >= action.ex_date):
            raise UnsupportedCorporateAction("UNSUPPORTED_CORPORATE_ACTION", action.action_id)
    else:
        raise UnsupportedCorporateAction("UNSUPPORTED_CORPORATE_ACTION", action.action_id)
    if action.canonical_status != "CONFIRMED" or not action.resolved:
        raise UnsupportedCorporateAction("UNSUPPORTED_AMBIGUOUS_CORPORATE_ACTION", action.action_id)
    if action.action_type not in MECHANICAL_TYPES or action.adjustment_eligibility != "MECHANICAL_ADJUSTABLE":
        raise UnsupportedCorporateAction("UNSUPPORTED_CORPORATE_ACTION", action.action_id)
    if not action.deterministic:
        raise UnsupportedCorporateAction("UNSUPPORTED_AMBIGUOUS_CORPORATE_ACTION", action.action_id)
    factor = action.price_factor
    if factor <= 0:
        raise UnsupportedCorporateAction("UNSUPPORTED_CORPORATE_ACTION", action.action_id)
    multiplier = action.share_multiplier
    if factor * multiplier != Fraction(1, 1):
        raise UnsupportedCorporateAction("UNSUPPORTED_CORPORATE_ACTION", action.action_id)
    return factor, multiplier


def apply_open_entitlements(positions, session, actions, ledger):
    """Transform only positions carried into ``session``; return applied ledger rows.

    ``positions`` is keyed by security ID.  New entries are added later in the
    daily execution step and therefore cannot receive today's entitlement.
    """
    applied = []
    seen = {}
    day_actions = []
    for action in actions:
        if action.ex_date != session:
            continue
        signature=(action.security_id,action.action_type,action.canonical_status,
                   action.adjustment_eligibility,action.price_factor_numerator,
                   action.price_factor_denominator,action.resolved,action.deterministic)
        previous=seen.get(action.action_id)
        if previous is not None and previous != signature:
            raise UnsupportedCorporateAction("UNSUPPORTED_CORPORATE_ACTION", action.action_id)
        if previous is None:
            seen[action.action_id]=signature
            day_actions.append(action)
    for action in sorted(day_actions, key=lambda a: a.action_id):
        if (not action.security_id or not action.resolved) and positions:
            raise UnsupportedCorporateAction("UNSUPPORTED_AMBIGUOUS_CORPORATE_ACTION", action.action_id)
        position = positions.get(action.security_id)
        if position is None:
            continue
        if action.action_id in position.applied_action_ids:
            continue
        factor, multiplier = _validate_action(action, session)
        exact_quantity = Fraction(position.quantity, 1) * multiplier
        if exact_quantity.denominator != 1:
            raise UnsupportedCorporateAction("UNSUPPORTED_FRACTIONAL_CORPORATE_ACTION", action.action_id)

        old = dict(quantity=position.quantity, entry=position.entry, stop=position.stop,
                   mark=position.mark, risk=position.risk, held=position.held,
                   entry_fee=position.entry_fee)
        # Keep exact rational per-share bases alongside Decimal execution views;
        # this avoids losing exactness for factors such as 2/3.
        entry_exact = getattr(position, "entry_exact", None) or _decimal_fraction(position.entry)
        stop_exact = getattr(position, "stop_exact", None) or _decimal_fraction(position.stop)
        mark_exact = getattr(position, "mark_exact", None)
        if mark_exact is None and position.mark is not None:
            mark_exact = _decimal_fraction(position.mark)
        economic_basis_before = entry_exact * old["quantity"]
        if economic_basis_before != (entry_exact * factor) * exact_quantity:
            raise UnsupportedCorporateAction("UNSUPPORTED_CORPORATE_ACTION", action.action_id)
        position.entry_exact = entry_exact * factor
        position.stop_exact = stop_exact * factor
        position.mark_exact = mark_exact * factor if mark_exact is not None else None
        position.entry = _decimal_times_fraction(position.entry, factor)
        position.stop = _decimal_times_fraction(position.stop, factor)
        if position.mark is not None:
            position.mark = _decimal_times_fraction(position.mark, factor)
        position.quantity = exact_quantity.numerator
        # risk is an original cash amount and is deliberately not recalculated.
        position.applied_action_ids.add(action.action_id)
        record = dict(accounting_version=ACCOUNTING_VERSION, action_id=action.action_id,
                      security_id=action.security_id, session=str(session),
                      old_quantity=old["quantity"], new_quantity=position.quantity,
                      price_factor=f"{factor.numerator}/{factor.denominator}",
                      share_multiplier=f"{multiplier.numerator}/{multiplier.denominator}",
                      entry_before=str(old["entry"]), entry_after=str(position.entry),
                      stop_before=str(old["stop"]), stop_after=str(position.stop),
                      risk_before=str(old["risk"]), risk_after=str(position.risk),
                      held_before=old["held"], held_after=position.held,
                      entry_fee_before=str(old["entry_fee"]), entry_fee_after=str(position.entry_fee),
                      economic_entry_basis_before=f"{economic_basis_before.numerator}/{economic_basis_before.denominator}",
                      economic_entry_basis_after=f"{(position.entry_exact * position.quantity).numerator}/{(position.entry_exact * position.quantity).denominator}")
        ledger.append(record)
        applied.append(record)
    return applied
