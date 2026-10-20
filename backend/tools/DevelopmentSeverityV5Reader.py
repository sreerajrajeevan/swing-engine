"""Read-only guarded access to NSE-FREE-DEV-2015-2026-V5."""
import json
from DevelopmentUniverse import digest
from DevelopmentSeverityReader import adjusted_prices
from DevelopmentShield import protected_window
from NsedataSeedImport import connect


class DevelopmentSeverityV5Reader:
    def __init__(self, properties):
        self.connection = connect(properties)
        with self.connection.cursor() as q:
            q.execute("SET ROLE nse_free_dev_v5_reader")
            q.execute("SET default_transaction_read_only=on")
        self.connection.commit()
        with self.connection.cursor() as q:
            q.execute("SELECT dataset_version,dataset_tag,fingerprint,manifest_json FROM nse_free_development_v5_manifest")
            record = q.fetchone()
            if (not record or record[0] != "NSE-FREE-DEV-2015-2026-V5" or record[1] != "DEVELOPMENT_ONLY"
                    or digest(json.loads(record[3])) != record[2]):
                self.connection.close()
                raise ValueError("Frozen V5 manifest failed")
        self.fingerprint = record[2]

    def read(self, start, end, kind="universe"):
        if str(start) > str(end):
            raise ValueError("Invalid range")
        if protected_window(start, end):
            raise PermissionError("Protected dates are inaccessible to DEVELOPMENT_ONLY")
        view = {"universe": "nse_free_development_v5_universe", "prices": "nse_free_development_v5_prices"}.get(kind)
        if not view:
            raise ValueError("Only guarded V5 universe/prices are supported")
        with self.connection.cursor() as q:
            q.execute("SELECT * FROM " + view + " WHERE trade_date BETWEEN %s AND %s ORDER BY trade_date,security_id", (start, end))
            return [dict(zip([d.name for d in q.description], row)) for row in q.fetchall()]

    def factors(self, security_id, as_of):
        if protected_window(as_of, as_of):
            raise PermissionError("Protected dates are inaccessible to DEVELOPMENT_ONLY")
        with self.connection.cursor() as q:
            q.execute("SELECT * FROM nse_free_development_v5_factors WHERE security_id=%s AND ex_date<=%s AND first_observed_session<=%s",
                      (str(security_id), as_of, as_of))
            return [dict(zip([d.name for d in q.description], row)) for row in q.fetchall()]

    def analytical_history(self, security_id, as_of):
        eligible = [r for r in self.read(as_of, as_of) if str(r["security_id"]) == str(security_id)]
        if not eligible or not eligible[0]["development_research_eligible"]:
            raise PermissionError("No clean accessible development history")
        start = eligible[0]["history_start"]
        if protected_window(start, as_of):
            raise PermissionError("Protected lookback")
        raw = [r for r in self.read(start, as_of, "prices") if str(r["security_id"]) == str(security_id)]
        return adjusted_prices(raw, self.factors(security_id, as_of), as_of)

    def close(self):
        self.connection.close()
