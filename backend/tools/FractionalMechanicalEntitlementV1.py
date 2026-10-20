"""Conservative accounting for fractional entitlements from confirmed mechanics.

Only whole shares remain tradable. A fractional remainder is discarded at zero
portfolio value; open/close valuations are recorded for diagnostics only.
"""
from decimal import Decimal, localcontext
from fractions import Fraction

from MechanicalEntitlementV1 import (
    ACCOUNTING_VERSION as WHOLE_SHARE_ACCOUNTING_VERSION,
    UnsupportedCorporateAction,
    _decimal_fraction,
    _decimal_times_fraction,
    _validate_action,
    apply_open_entitlements as apply_whole_share_entitlements,
)


ACCOUNTING_VERSION = "FRACTIONAL_MECHANICAL_ENTITLEMENT_V1"
PRICE_FIELDS = ("entry", "stop", "mark")


def _fraction_decimal(value):
    """Convert an exact rational to a high-precision Decimal view."""
    with localcontext() as context:
        context.prec = 50
        return Decimal(value.numerator) / Decimal(value.denominator)


def _diagnostic_value(fractional_quantity, bar, field):
    if bar is None:
        return None
    price = getattr(bar, field, None)
    if price is None:
        return None
    value = fractional_quantity * Fraction(Decimal(str(price)))
    return "{}/{}".format(value.numerator, value.denominator)


def _signature(action):
    return (
        action.security_id, action.action_type, action.canonical_status,
        action.adjustment_eligibility, action.price_factor_numerator,
        action.price_factor_denominator, action.resolved, action.deterministic,
        action.ex_date, action.first_observed_session, action.evidence_tier,
        action.issuer_approval_date, action.knowledge_availability,
    )


def apply_open_entitlements(positions, session, actions, ledger, bars=None):
    """Apply confirmed ex-date mechanics to positions carried overnight.

    Whole-share entitlements delegate to the unchanged V1 implementation.
    Fractional entitlements retain floor(exact quantity), scale every supported
    per-share basis by the exact price factor, and discard the remainder without
    cash, P&L, or cash-in-lieu. ``bars`` maps security IDs to ex-date raw bars and
    is used only to record diagnostic open/close values of the discarded share.
    """
    bars = bars or {}
    by_id = {}
    for action in actions:
        if action.ex_date != session:
            continue
        previous = by_id.get(action.action_id)
        signature = _signature(action)
        if previous is not None and previous[0] != signature:
            raise UnsupportedCorporateAction("UNSUPPORTED_CORPORATE_ACTION", action.action_id)
        if previous is None:
            by_id[action.action_id] = (signature, action)

    applied = []
    for action_id in sorted(by_id):
        action = by_id[action_id][1]
        if (not action.security_id or not action.resolved) and positions:
            raise UnsupportedCorporateAction("UNSUPPORTED_AMBIGUOUS_CORPORATE_ACTION", action.action_id)
        position = positions.get(action.security_id)
        if position is None or action.action_id in position.applied_action_ids:
            continue

        factor, multiplier = _validate_action(action, session)
        exact_quantity = Fraction(position.quantity, 1) * multiplier
        if exact_quantity <= 0:
            raise UnsupportedCorporateAction("UNSUPPORTED_CORPORATE_ACTION", action.action_id)
        whole_quantity = exact_quantity.numerator // exact_quantity.denominator
        fractional_quantity = exact_quantity - whole_quantity
        if whole_quantity <= 0:
            raise UnsupportedCorporateAction("UNSUPPORTED_FRACTIONAL_CORPORATE_ACTION", action.action_id)

        if fractional_quantity == 0:
            # Preserve V1's whole-share state changes and ledger semantics exactly.
            applied.extend(apply_whole_share_entitlements(
                positions, session, [action], ledger))
            continue

        old_quantity = position.quantity
        old_entry = position.entry
        old_stop = position.stop
        old_mark = position.mark
        old_risk = position.risk
        old_held = position.held
        old_entry_fee = position.entry_fee
        old_entry_cost_basis = getattr(position, "entry_cost_basis", None)
        entry_exact = getattr(position, "entry_exact", None) or _decimal_fraction(position.entry)
        stop_exact = getattr(position, "stop_exact", None) or _decimal_fraction(position.stop)
        mark_exact = getattr(position, "mark_exact", None)
        if mark_exact is None and position.mark is not None:
            mark_exact = _decimal_fraction(position.mark)

        new_entry_exact = entry_exact * factor
        expected_new_basis = new_entry_exact * whole_quantity
        if old_entry_cost_basis is not None:
            # The discarded fractional share has zero value, so only its
            # ex-action entry basis is removed from the recorded cost basis.
            position.entry_cost_basis = _fraction_decimal(expected_new_basis)
        elif expected_new_basis != entry_exact * old_quantity:
            raise UnsupportedCorporateAction("UNSUPPORTED_CORPORATE_ACTION", action.action_id)

        for field in PRICE_FIELDS:
            current = getattr(position, field, None)
            if current is None:
                continue
            exact_name = field + "_exact"
            exact_value = getattr(position, exact_name, None)
            if exact_value is None:
                exact_value = _decimal_fraction(current)
            transformed = exact_value * factor
            setattr(position, exact_name, transformed)
            setattr(position, field, _decimal_times_fraction(current, factor))

        position.quantity = whole_quantity
        position.applied_action_ids.add(action.action_id)
        fractional_text = "{}/{}".format(
            fractional_quantity.numerator, fractional_quantity.denominator)
        bar = bars.get(action.security_id)
        record = {
            "accounting_version": ACCOUNTING_VERSION,
            "whole_share_accounting_version": WHOLE_SHARE_ACCOUNTING_VERSION,
            "action_id": action.action_id,
            "security_id": action.security_id,
            "session": str(session),
            "old_quantity": old_quantity,
            "exact_quantity": "{}/{}".format(exact_quantity.numerator, exact_quantity.denominator),
            "new_quantity": whole_quantity,
            "fractionalEntitlementDiscarded": True,
            "fractionalQuantity": fractional_text,
            "fractionalEstimatedOpenValueDiagnosticOnly": _diagnostic_value(
                fractional_quantity, bar, "open"),
            "fractionalEstimatedCloseValueDiagnosticOnly": _diagnostic_value(
                fractional_quantity, bar, "close"),
            "fractionalEstimatedValueEntersCashOrPnl": False,
            "price_factor": "{}/{}".format(factor.numerator, factor.denominator),
            "share_multiplier": "{}/{}".format(multiplier.numerator, multiplier.denominator),
            "entry_before": str(old_entry),
            "entry_after": str(position.entry),
            "stop_before": str(old_stop),
            "stop_after": str(position.stop),
            "mark_before": str(old_mark),
            "mark_after": str(position.mark),
            "risk_before": str(old_risk),
            "risk_after": str(position.risk),
            "held_before": old_held,
            "held_after": position.held,
            "entry_fee_before": str(old_entry_fee),
            "entry_fee_after": str(position.entry_fee),
            "entry_cost_basis_before": (
                None if old_entry_cost_basis is None else str(old_entry_cost_basis)),
            "entry_cost_basis_after": (
                None if getattr(position, "entry_cost_basis", None) is None
                else str(position.entry_cost_basis)),
            "discardedEntryBasis": str(
                _fraction_decimal(entry_exact * old_quantity - expected_new_basis)),
        }
        ledger.append(record)
        applied.append(record)
    return applied
