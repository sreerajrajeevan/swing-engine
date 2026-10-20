"""Read-only guarded reader for the immutable V10 development dataset."""
import hashlib
import json
from pathlib import Path

from DevelopmentShield import protected_window
from DevelopmentUniverse import digest
from NsedataSeedImport import connect

V10 = "NSE-FREE-DEV-2015-2026-V10"
V10_FINGERPRINT = "4d25a3d792b934a71f49ba2f81aa8ed7c2392002189df1fc8bf664cd4374cb44"
ACCESS_END = "2023-01-02"


def validate_range(start, end):
    if str(start) > str(end):
        raise ValueError("Invalid V10 date range")
    if protected_window(start, end):
        raise PermissionError("Protected dates/lookbacks are inaccessible to V10 DEVELOPMENT_ONLY")
    if str(end) > ACCESS_END:
        raise PermissionError("V10 development reader is limited to sessions through 2023-01-02")


def verify_manifest_record(record):
    if not record:
        raise ValueError("Frozen V10 manifest is unavailable")
    version, tag, fingerprint, raw_manifest = record
    manifest = json.loads(raw_manifest)
    if version != V10 or tag != "DEVELOPMENT_ONLY" or fingerprint != V10_FINGERPRINT or digest(manifest) != fingerprint:
        raise ValueError("V10 manifest failed integrity/version/fingerprint checks")
    if (manifest.get("dataset_version") != V10 or manifest.get("dataset_tag") != "DEVELOPMENT_ONLY"
            or manifest.get("parent_dataset_fingerprint") != "0241a110d87d4ad5d3bb667cd0fae3c1b927af0d53d68ab4cce87626318f7ef9"
            or manifest.get("development_accessible_through") != ACCESS_END):
        raise ValueError("V10 manifest identity, parent, or cutoff mismatch")
    return manifest


class DevelopmentSeverityV10Reader:
    def __init__(self, properties):
        self.connection = connect(properties)
        try:
            with self.connection.cursor() as q:
                q.execute("SET ROLE nse_free_dev_v10_reader")
                q.execute("SET default_transaction_read_only=on")
            self.connection.commit()
            with self.connection.cursor() as q:
                q.execute("SELECT dataset_version,dataset_tag,fingerprint,manifest_json FROM nse_free_development_v10_manifest")
                record = q.fetchone()
            self.manifest = verify_manifest_record(record)
            self.fingerprint = record[2]
        except Exception:
            self.connection.close()
            raise

    def read(self, start, end, kind="universe"):
        validate_range(start, end)
        view = {"universe":"nse_free_development_v10_universe",
                "prices":"nse_free_development_v10_prices"}.get(kind)
        if view is None:
            raise ValueError("Only guarded V10 universe/prices are supported")
        with self.connection.cursor() as q:
            q.execute("SELECT * FROM " + view + " WHERE trade_date BETWEEN %s AND %s ORDER BY trade_date,security_id", (start,end))
            return [dict(zip([d.name for d in q.description], row)) for row in q.fetchall()]

    def factors(self, as_of):
        validate_range(as_of, as_of)
        with self.connection.cursor() as q:
            q.execute("SELECT * FROM nse_free_development_v10_factors WHERE ex_date<=%s ORDER BY action_id", (as_of,))
            return [dict(zip([d.name for d in q.description], row)) for row in q.fetchall()]

    def continuity(self, as_of):
        validate_range(as_of, as_of)
        with self.connection.cursor() as q:
            q.execute("SELECT * FROM nse_free_development_v10_continuity WHERE effective_session<=%s ORDER BY effective_session", (as_of,))
            return [dict(zip([d.name for d in q.description], row)) for row in q.fetchall()]

    def close(self):
        self.connection.close()
