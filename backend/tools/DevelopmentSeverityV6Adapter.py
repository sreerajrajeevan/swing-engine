"""Pure V6 analytical-price adapter helpers; no database connection required."""
from decimal import Decimal, localcontext
from fractions import Fraction

from CorporateActionEvidencePolicyV2 import factor_is_active


def adjusted_v6(raw, factors, as_of):
    """Apply exact, causal V6 factors; preserve raw input and skip no-op copies."""
    if not raw:
        return raw
    security_id = str(raw[0]["security_id"])
    first_day = raw[0]["trade_date"]
    relevant = [f for f in factors if str(f["security_id"]) == security_id
                and str(first_day) < str(f["ex_date"]) and factor_is_active(f, as_of)]
    if not relevant:
        if all(str(source["trade_date"]) <= str(as_of) for source in raw):
            return raw
        return [dict(source) for source in raw if str(source["trade_date"]) <= str(as_of)]

    output = []
    for source in raw:
        if str(source["trade_date"]) > str(as_of):
            continue
        row = dict(source)
        ratio = Fraction(1)
        for factor in relevant:
            if str(row["trade_date"]) < str(factor["ex_date"]):
                ratio *= Fraction(int(factor["numerator"]), int(factor["denominator"]))
        for column in ("open", "high", "low", "close", "prev_close"):
            if row.get(column) is not None:
                with localcontext() as context:
                    context.prec = 34
                    value = Fraction(Decimal(row[column])) * ratio
                    row[column] = Decimal(value.numerator) / Decimal(value.denominator)
        output.append(row)
    return output
