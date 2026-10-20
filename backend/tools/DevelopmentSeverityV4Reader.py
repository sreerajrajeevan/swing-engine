"""Guarded reader for the frozen NSE-FREE-DEV-2015-2026-V4 snapshot."""
import json
from decimal import Decimal, localcontext
from fractions import Fraction
from DevelopmentUniverse import digest
from DevelopmentShield import protected_window
from NsedataSeedImport import connect

VERSION = "NSE-FREE-DEV-2015-2026-V4"


def adjusted_prices(raw, factors, as_of):
    active = [f for f in factors if str(f["ex_date"]) <= str(as_of)
              and str(f["first_observed_session"]) <= str(as_of)]
    if len({str(f["action_id"]) for f in active}) != len(active):
        raise ValueError("Duplicate official action factor")
    result = []
    for source in raw:
        if str(source["trade_date"]) > str(as_of):
            continue
        row = dict(source)
        ratio = Fraction(1)
        for factor in active:
            if (str(factor["security_id"]) == str(row["security_id"])
                    and str(row["trade_date"]) < str(factor["ex_date"])):
                ratio *= Fraction(int(factor["numerator"]), int(factor["denominator"]))
        for column in ("open", "high", "low", "close", "prev_close"):
            if row.get(column) is not None:
                with localcontext() as ctx:
                    ctx.prec = 34
                    value = Fraction(Decimal(row[column])) * ratio
                    row[column] = Decimal(value.numerator) / Decimal(value.denominator)
        result.append(row)
    return result


class DevelopmentSeverityV4Reader:
    def __init__(self, properties):
        self.connection = connect(properties)
        try:
            with self.connection.cursor() as q:
                q.execute("SET ROLE nse_free_dev_v4_reader")
                q.execute("SET default_transaction_read_only=on")
                q.execute("SELECT dataset_version,dataset_tag,fingerprint,manifest_json "
                          "FROM nse_free_development_v4_manifest")
                record = q.fetchone()
                if (not record or record[0] != VERSION or record[1] != "DEVELOPMENT_ONLY"
                        or digest(json.loads(record[3])) != record[2]):
                    raise ValueError("Frozen V4 manifest failed verification")
            self.connection.commit()
            self.fingerprint = record[2]
        except Exception:
            self.connection.close()
            raise

    def read(self, start, end, kind="universe"):
        if str(start) > str(end):
            raise ValueError("Invalid date range")
        if protected_window(start, end):
            raise PermissionError("Protected dates are inaccessible to DEVELOPMENT_ONLY")
        view = {"universe": "nse_free_development_v4_universe",
                "prices": "nse_free_development_v4_prices"}.get(kind)
        if not view:
            raise ValueError("Only guarded universe/prices are supported")
        with self.connection.cursor() as q:
            q.execute("SELECT * FROM " + view +
                      " WHERE trade_date BETWEEN %s AND %s ORDER BY trade_date,security_id",
                      (start, end))
            return [dict(zip([d.name for d in q.description], row)) for row in q.fetchall()]

    def factors(self, security_id, as_of):
        if protected_window(as_of, as_of):
            raise PermissionError("Protected dates are inaccessible to DEVELOPMENT_ONLY")
        with self.connection.cursor() as q:
            q.execute("SELECT * FROM nse_free_development_v4_factors "
                      "WHERE security_id=%s AND ex_date<=%s AND first_observed_session<=%s "
                      "ORDER BY action_id", (str(security_id), as_of, as_of))
            return [dict(zip([d.name for d in q.description], row)) for row in q.fetchall()]

    def analytical_history(self, security_id, as_of):
        eligible = [r for r in self.read(as_of, as_of)
                    if str(r["security_id"]) == str(security_id)]
        if not eligible or not eligible[0]["development_research_eligible"]:
            raise PermissionError("No clean accessible development history")
        start = eligible[0]["history_start"]
        if protected_window(start, as_of):
            raise PermissionError("Protected lookback")
        raw = [r for r in self.read(start, as_of, "prices")
               if str(r["security_id"]) == str(security_id)]
        return adjusted_prices(raw, self.factors(security_id, as_of), as_of)

    def close(self):
        self.connection.close()
