"""Guarded read-only access to NSE-FREE-DEV-2015-2026-V6."""
import json
from decimal import Decimal, localcontext
from fractions import Fraction

from CorporateActionEvidencePolicyV2 import factor_is_active
from DevelopmentShield import protected_window
from DevelopmentUniverse import digest
from NsedataSeedImport import connect


def adjusted_history(raw, factors, as_of):
    """Return an as-of analytical copy; raw source mappings are never mutated."""
    output = []
    for source in raw:
        if str(source["trade_date"]) > str(as_of):
            continue
        row = dict(source)
        ratio = Fraction(1)
        for factor in factors:
            if factor_is_active(factor, as_of) and str(row["trade_date"]) < str(factor["ex_date"]):
                ratio *= Fraction(int(factor["numerator"]), int(factor["denominator"]))
        for column in ("open", "high", "low", "close", "prev_close"):
            if row.get(column) is not None:
                with localcontext() as context:
                    context.prec = 34
                    value = Fraction(Decimal(row[column])) * ratio
                    row[column] = Decimal(value.numerator) / Decimal(value.denominator)
        output.append(row)
    return output


class DevelopmentSeverityV6Reader:
    def __init__(self, properties):
        self.connection = connect(properties)
        with self.connection.cursor() as q:
            q.execute("SET ROLE nse_free_dev_v6_reader")
            q.execute("SET default_transaction_read_only=on")
        self.connection.commit()
        with self.connection.cursor() as q:
            q.execute("SELECT dataset_version,dataset_tag,fingerprint,manifest_json FROM nse_free_development_v6_manifest")
            record = q.fetchone()
            if (not record or record[0] != "NSE-FREE-DEV-2015-2026-V6" or record[1] != "DEVELOPMENT_ONLY"
                    or digest(json.loads(record[3])) != record[2]):
                self.connection.close()
                raise ValueError("Frozen V6 manifest failed")
        self.fingerprint = record[2]

    def read(self, start, end, kind="universe"):
        if str(start) > str(end):
            raise ValueError("Invalid range")
        if protected_window(start, end):
            raise PermissionError("Protected dates are inaccessible to DEVELOPMENT_ONLY")
        view = {"universe": "nse_free_development_v6_universe", "prices": "nse_free_development_v6_prices"}.get(kind)
        if view is None:
            raise ValueError("Only guarded V6 universe/prices are supported")
        with self.connection.cursor() as q:
            q.execute("SELECT * FROM " + view + " WHERE trade_date BETWEEN %s AND %s ORDER BY trade_date,security_id", (start, end))
            return [dict(zip([d.name for d in q.description], row)) for row in q.fetchall()]

    def factors(self, security_id, as_of):
        if protected_window(as_of, as_of):
            raise PermissionError("Protected dates are inaccessible to DEVELOPMENT_ONLY")
        with self.connection.cursor() as q:
            q.execute("SELECT * FROM nse_free_development_v6_factors WHERE security_id=%s", (str(security_id),))
            factors = [dict(zip([d.name for d in q.description], row)) for row in q.fetchall()]
        return [f for f in factors if factor_is_active(f, as_of)]

    def analytical_history(self, security_id, as_of):
        eligible = [r for r in self.read(as_of, as_of) if str(r["security_id"]) == str(security_id)]
        if not eligible or not eligible[0]["development_research_eligible"]:
            raise PermissionError("No clean accessible development history")
        start = eligible[0]["history_start"]
        if protected_window(start, as_of):
            raise PermissionError("Protected lookback")
        with self.connection.cursor() as q:
            q.execute("SELECT * FROM nse_free_development_v6_prices WHERE security_id=%s AND trade_date BETWEEN %s AND %s ORDER BY trade_date",
                      (str(security_id), start, as_of))
            raw = [dict(zip([d.name for d in q.description], row)) for row in q.fetchall()]
        factors = self.factors(security_id, as_of)
        return adjusted_history(raw, factors, as_of)

    def close(self):
        self.connection.close()
