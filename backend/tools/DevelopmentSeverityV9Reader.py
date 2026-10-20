"""Read-only, protected-range-isolated reader for frozen V9 development data."""
import json
import hashlib
from pathlib import Path

import CorporateActionEvidencePolicyV2 as evidence_policy
from DevelopmentShield import protected_window
from DevelopmentUniverse import digest
from NsedataSeedImport import connect

V9 = "NSE-FREE-DEV-2015-2026-V9"
V9_FINGERPRINT = "0241a110d87d4ad5d3bb667cd0fae3c1b927af0d53d68ab4cce87626318f7ef9"
ACCESS_END = "2023-01-02"


def validate_range(start, end):
    if str(start) > str(end):
        raise ValueError("Invalid V9 date range")
    if protected_window(start, end):
        raise PermissionError("Protected dates/lookbacks are inaccessible to V9 DEVELOPMENT_ONLY")
    if str(end) > ACCESS_END:
        raise PermissionError("V9 development reader is limited to sessions through 2023-01-02")


def verify_manifest_record(record):
    """Validate the database manifest against the immutable V9 identity."""
    if not record:
        raise ValueError("Frozen V9 manifest is unavailable")
    version, tag, fingerprint, raw_manifest = record
    manifest = json.loads(raw_manifest)
    if (version != V9 or tag != "DEVELOPMENT_ONLY" or fingerprint != V9_FINGERPRINT
            or digest(manifest) != fingerprint):
        raise ValueError("Frozen V9 manifest failed integrity/version/fingerprint checks")
    if manifest.get("dataset_version") != V9 or manifest.get("dataset_tag") != "DEVELOPMENT_ONLY":
        raise ValueError("V9 manifest identity/tag mismatch")
    if manifest.get("development_accessible_through") != ACCESS_END:
        raise ValueError("V9 accessible cutoff differs from reader policy")
    policy_sha = hashlib.sha256(Path(evidence_policy.__file__).read_bytes()).hexdigest()
    if (manifest.get("corporate_action_evidence_policy_version") != evidence_policy.VERSION
            or manifest.get("corporate_action_evidence_policy_sha256") != policy_sha):
        raise ValueError("V9 corporate-action evidence policy differs from the frozen dataset")
    return manifest


class DevelopmentSeverityV9Reader:
    def __init__(self, properties):
        self.connection = connect(properties)
        try:
            with self.connection.cursor() as q:
                q.execute("SET ROLE nse_free_dev_v9_reader")
                q.execute("SET default_transaction_read_only=on")
            self.connection.commit()
            with self.connection.cursor() as q:
                q.execute("SELECT dataset_version,dataset_tag,fingerprint,manifest_json FROM nse_free_development_v9_manifest")
                record = q.fetchone()
            verify_manifest_record(record)
            self.fingerprint = record[2]
        except Exception:
            self.connection.close()
            raise

    def read(self, start, end, kind="universe"):
        validate_range(start, end)
        view = {"universe": "nse_free_development_v9_universe",
                "prices": "nse_free_development_v9_prices"}.get(kind)
        if view is None:
            raise ValueError("Only guarded V9 universe/prices are supported")
        with self.connection.cursor() as q:
            q.execute("SELECT * FROM " + view + " WHERE trade_date BETWEEN %s AND %s ORDER BY trade_date,security_id",
                      (start, end))
            return [dict(zip([d.name for d in q.description], row)) for row in q.fetchall()]

    def factors(self, as_of):
        validate_range(as_of, as_of)
        with self.connection.cursor() as q:
            q.execute("SELECT * FROM nse_free_development_v9_factors WHERE ex_date<=%s ORDER BY action_id", (as_of,))
            return [dict(zip([d.name for d in q.description], row)) for row in q.fetchall()]

    def close(self):
        self.connection.close()
