"""Guarded V7 development reader with effective-dated canonical security keys."""
import json
from DevelopmentShield import protected_window
from DevelopmentUniverse import digest
from DevelopmentSeverityV6Reader import adjusted_history
from NsedataSeedImport import connect

V7 = "NSE-FREE-DEV-2015-2026-V7"
ACCESS_END = "2023-01-02"


class DevelopmentSeverityV7Reader:
    def __init__(self, properties):
        self.connection = connect(properties)
        with self.connection.cursor() as q:
            q.execute("SET ROLE nse_free_dev_v7_reader")
            q.execute("SET default_transaction_read_only=on")
        self.connection.commit()
        with self.connection.cursor() as q:
            q.execute("SELECT dataset_version,dataset_tag,fingerprint,manifest_json FROM nse_free_development_v7_manifest")
            row = q.fetchone()
            if not row or row[0] != V7 or row[1] != "DEVELOPMENT_ONLY" or digest(json.loads(row[3])) != row[2]:
                self.connection.close()
                raise ValueError("Frozen V7 manifest failed integrity/version checks")
            q.execute("SELECT canonical_security_id,pre_identity_id,post_identity_id,old_isin,new_isin,symbol,effective_session,linked_canonical_action_id,evidence_status,policy_version,evidence_json,evidence_sha256 FROM nse_free_development_v7_identity_continuity")
            names = [d.name for d in q.description]
            records = [dict(zip(names, item)) for item in q.fetchall()]
            if len(records) != 1 or digest(json.loads(records[0]["evidence_json"])) != records[0]["evidence_sha256"]:
                self.connection.close()
                raise ValueError("V7 continuity mapping is missing or has invalid evidence")
            self.continuity = records[0]
            q.execute("SELECT identifier_value,valid_from,valid_to FROM nse_free_development_v7_identifier_history ORDER BY valid_from")
            self.identifier_history = q.fetchall()
            if len(self.identifier_history) != 2:
                self.connection.close()
                raise ValueError("V7 effective-dated identifier history is incomplete")
        self.fingerprint = row[2]

    def read(self, start, end, kind="universe"):
        if str(start) > str(end):
            raise ValueError("Invalid date range")
        if protected_window(start, end):
            raise PermissionError("Protected dates/lookbacks are inaccessible to V7 DEVELOPMENT_ONLY")
        if str(end) > ACCESS_END:
            raise PermissionError("V7 development reader is limited to sessions through 2023-01-02")
        view = {"universe": "nse_free_development_v7_universe", "prices": "nse_free_development_v7_prices"}.get(kind)
        if view is None:
            raise ValueError("Only guarded V7 universe/prices are supported")
        with self.connection.cursor() as q:
            q.execute("SELECT * FROM " + view + " WHERE trade_date BETWEEN %s AND %s ORDER BY trade_date,security_id",
                      (start, end))
            return [dict(zip([d.name for d in q.description], record)) for record in q.fetchall()]

    def factors(self, as_of):
        if protected_window(as_of, as_of):
            raise PermissionError("Protected dates are inaccessible to V7 DEVELOPMENT_ONLY")
        if str(as_of) > ACCESS_END:
            raise PermissionError("V7 development reader is limited to sessions through 2023-01-02")
        with self.connection.cursor() as q:
            q.execute("SELECT * FROM nse_free_development_v7_factors WHERE ex_date<=%s ORDER BY action_id", (as_of,))
            return [dict(zip([d.name for d in q.description], record)) for record in q.fetchall()]

    def resolve_security_id(self, raw_security_id, as_of):
        if protected_window(as_of, as_of) or str(as_of) > ACCESS_END:
            raise PermissionError("V7 identity resolution is limited to accessible development dates")
        if str(raw_security_id) == str(self.continuity["post_identity_id"]) and str(as_of) >= str(self.continuity["effective_session"]):
            return str(self.continuity["canonical_security_id"])
        return str(raw_security_id)

    def analytical_history(self, security_id, as_of):
        eligible = [r for r in self.read(as_of, as_of) if str(r["security_id"]) == str(security_id)]
        if not eligible or not eligible[0]["development_research_eligible"]:
            raise PermissionError("No clean accessible V7 development history")
        start = eligible[0]["history_start"]
        if protected_window(start, as_of):
            raise PermissionError("V7 analytical lookback crosses a protected range")
        with self.connection.cursor() as q:
            q.execute("SELECT * FROM nse_free_development_v7_prices WHERE security_id=%s AND trade_date BETWEEN %s AND %s ORDER BY trade_date",
                      (str(security_id), start, as_of))
            raw = [dict(zip([d.name for d in q.description], record)) for record in q.fetchall()]
        return adjusted_history(raw, self.factors(as_of), as_of)

    def close(self):
        self.connection.close()
