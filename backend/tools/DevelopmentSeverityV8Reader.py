"""Read-only, protected-range-isolated reader for frozen V8 development data."""
import json

from DevelopmentShield import protected_window
from DevelopmentUniverse import digest
from NsedataSeedImport import connect

V8 = "NSE-FREE-DEV-2015-2026-V8"
ACCESS_END = "2023-01-02"


def validate_range(start, end):
    if str(start) > str(end):
        raise ValueError("Invalid V8 date range")
    if protected_window(start, end):
        raise PermissionError("Protected dates/lookbacks are inaccessible to V8 DEVELOPMENT_ONLY")
    if str(end) > ACCESS_END:
        raise PermissionError("V8 development reader is limited to sessions through 2023-01-02")


class DevelopmentSeverityV8Reader:
    def __init__(self, properties):
        self.connection = connect(properties)
        with self.connection.cursor() as q:
            q.execute("SET ROLE nse_free_dev_v8_reader")
            q.execute("SET default_transaction_read_only=on")
        self.connection.commit()
        with self.connection.cursor() as q:
            q.execute("SELECT dataset_version,dataset_tag,fingerprint,manifest_json FROM nse_free_development_v8_manifest")
            row = q.fetchone()
            if not row:
                self.connection.close()
                raise ValueError("Frozen V8 manifest is unavailable")
            manifest = json.loads(row[3])
            if row[0] != V8 or row[1] != "DEVELOPMENT_ONLY" or digest(manifest) != row[2]:
                self.connection.close()
                raise ValueError("Frozen V8 manifest failed integrity/version checks")
            if manifest.get("development_accessible_through") != ACCESS_END:
                self.connection.close()
                raise ValueError("V8 accessible cutoff differs from reader policy")
        self.fingerprint = row[2]

    def read(self, start, end, kind="universe"):
        validate_range(start, end)
        view = {"universe": "nse_free_development_v8_universe",
                "prices": "nse_free_development_v8_prices"}.get(kind)
        if view is None:
            raise ValueError("Only guarded V8 universe/prices are supported")
        with self.connection.cursor() as q:
            q.execute("SELECT * FROM " + view + " WHERE trade_date BETWEEN %s AND %s ORDER BY trade_date,security_id",
                      (start, end))
            return [dict(zip([d.name for d in q.description], row)) for row in q.fetchall()]

    def factors(self, as_of):
        validate_range(as_of, as_of)
        with self.connection.cursor() as q:
            q.execute("SELECT * FROM nse_free_development_v8_factors WHERE ex_date<=%s ORDER BY action_id", (as_of,))
            return [dict(zip([d.name for d in q.description], row)) for row in q.fetchall()]

    def close(self):
        self.connection.close()
