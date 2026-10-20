#!/usr/bin/env python3
"""Freeze the V6 development overlay directly over immutable V5."""
import argparse
import csv
import hashlib
import json
import pathlib
import sys
import uuid
import zipfile
from decimal import Decimal, localcontext
from fractions import Fraction

sys.path.insert(0, str(pathlib.Path(__file__).parent))
from CorporateActionEvidencePolicyV2 import VERSION as EVIDENCE_POLICY, evaluate_tier2
from DevelopmentUniverse import canonical, digest, query_hash
from NsedataSeedImport import connect

ROOT = pathlib.Path(__file__).resolve().parents[1]
POLICY_PATH = ROOT / "docs/corporate-action-evidence-v2.json"
EVIDENCE_PATH = ROOT / "docs/corporate-action-evidence-v2/zensartech-2018-split-evidence.json"
V5_MANIFEST_PATH = ROOT / "docs/nse-free-dev-2015-2026-v5-manifest.json"
V6_MANIFEST_PATH = ROOT / "docs/nse-free-dev-2015-2026-v6-manifest.json"
V6_REPORT_PATH = ROOT / "docs/nse-free-dev-2015-2026-v6-report.json"
V5 = "NSE-FREE-DEV-2015-2026-V5"
V6 = "NSE-FREE-DEV-2015-2026-V6"
V5_FP = "47cc134b497c90d4396f3fb33dfeda8b0e69aec05d5af88b91d89e9ce0299676"
SECURITY = "bf2613a6-6cf4-47f5-ac27-f89fcaea3ccb"
ACTION = "ba913463-5a14-53ce-b6e6-37343dd3e683"
EVIDENCE_DIR = ROOT / "docs/corporate-action-evidence-v2"
ELIGIBILITY_COLUMNS = (
    "dataset_version,security_id,trade_date,symbol,isin,base_eligible,action_evidence_quality,"
    "instrument_evidence_quality,development_research_eligible,data_quality_reason,quality_eligible,"
    "action_quarantined,source_conflict,instrument_excluded,instrument_type,protected_window,history_start,"
    "source_artifact_id,source_row_number,quarantine_severities,action_categories,official_adjustment_required,"
    "low_confidence_action_evidence,history_observation_count,avg_turnover126,turnover_percentile,source_quality,"
    "classification,excluded_etf,excluded_sme,identity_conflict,base_action_quarantine,restored_session"
)
V6_ROW_COLUMNS = ",".join(ELIGIBILITY_COLUMNS.split(",")[1:])
SOURCE_ROWS = (
    ("2018-09-06", "cm06SEP2018bhav.csv.zip", "f631ffa6c05d2f0918ae6074bd4cf886b44ace68c535791e5b8b00cd68eb128d",
     "cm06SEP2018bhav.csv", "bf632c0f0cd859f1f568d35bcd8943e630be29ff15e7dbbbabf2debb2f17dfe8", 1876,
     "f57f466f20829c0c5812021f48049b3e806502a7272e2200c8d5a2b4da16690e"),
    ("2018-09-07", "cm07SEP2018bhav.csv.zip", "fdad7799d78ece24479008144e53e7d2f9c1f8ea455652620640091db2588939",
     "cm07SEP2018bhav.csv", "5a645ba0ecffc5e6f3100ab6febc54291b2377ad25ee771935a01b1200124f3f", 1909,
     "27c73b68d3fbc336f6ce7761d6d7f9988b649255b58b49f1330d47607cd6e56d"),
)
EXPECTED_ROWS = {
    "2018-09-06": "ZENSARTECH,EQ,1645.5,1690.45,1622.2,1676.15,1690,1643.45,71277,118151735.25,06-SEP-2018,4900,INE520A01019,",
    "2018-09-07": "ZENSARTECH,EQ,343,349.7,320,326.3,326.95,1676.15,340528,115090076.85,07-SEP-2018,10880,INE520A01019,",
}
MSE_PAGE_SHA = "83bd094dc66a5d66edae971ae4e7fd58f555fdab5a2036426440142ca76f8bef"
MSE_ROW_SHA = "99c9e3b2f031871d2cb8f67391d65a729ead62b75f67854e3e199faff367f043"


def sha_bytes(data):
    return hashlib.sha256(data).hexdigest()


def sha_file(path):
    return sha_bytes(pathlib.Path(path).read_bytes())


def parse_source_rows(price_dir):
    found = {}
    metadata = []
    for day, filename, archive_sha, member, member_sha, wanted_line, row_sha in SOURCE_ROWS:
        path = pathlib.Path(price_dir) / filename
        raw_archive = path.read_bytes()
        if sha_bytes(raw_archive) != archive_sha:
            raise ValueError(f"Official NSE bhavcopy archive hash mismatch: {filename}")
        with zipfile.ZipFile(path) as archive:
            if archive.namelist() != [member]:
                raise ValueError(f"Unexpected member list in {filename}")
            payload = archive.read(member)
        if sha_bytes(payload) != member_sha:
            raise ValueError(f"Bhavcopy member hash mismatch: {member}")
        lines = payload.splitlines(keepends=True)
        if wanted_line > len(lines):
            raise ValueError(f"Expected target line absent: {filename}")
        raw_line = lines[wanted_line - 1]
        if sha_bytes(raw_line) != row_sha or raw_line.rstrip(b"\r\n").decode("utf-8-sig") != EXPECTED_ROWS[day]:
            raise ValueError(f"Official ZENSARTECH row mismatch: {filename}")
        parsed = next(csv.DictReader([payload.decode("utf-8-sig").splitlines()[0], raw_line.decode("utf-8-sig")]))
        # The one selected line is independently checked against the expected identity and event date.
        expected = {
            "SYMBOL": "ZENSARTECH", "SERIES": "EQ", "ISIN": "INE520A01019",
            "TIMESTAMP": {"2018-09-06": "06-SEP-2018", "2018-09-07": "07-SEP-2018"}[day],
        }
        if any(parsed.get(k, "").strip() != value for k, value in expected.items()):
            raise ValueError(f"NSE price identity/date mismatch: {filename}")
        row_text = raw_line.rstrip(b"\r\n").decode("utf-8-sig")
        found[day] = {k.lower(): v.strip() for k, v in parsed.items() if k}
        metadata.append({"trade_date": day, "source_filename": filename, "source_sha256": archive_sha,
                         "member_filename": member, "member_sha256": member_sha, "source_row_number": wanted_line,
                         "raw_row": row_text, "row_sha256": row_sha, "fields": found[day]})
    return found, metadata


def validate_evidence(price_dir, exchange_capture):
    policy = json.loads(POLICY_PATH.read_text())
    evidence = json.loads(EVIDENCE_PATH.read_text())
    if policy.get("version") != EVIDENCE_POLICY or evidence["event"]["action_id"] != ACTION:
        raise ValueError("Pinned V6 evidence/policy identity mismatch")
    if evidence["event"].get("security_id") != SECURITY:
        raise ValueError("Targeted ZENSARTECH security identity differs from the V5 identity")
    if digest(policy) != digest(json.loads(POLICY_PATH.read_text())):
        raise ValueError("Policy fingerprint is unstable")
    price_rows, price_metadata = parse_source_rows(price_dir)
    exchange_bytes = pathlib.Path(exchange_capture).read_bytes()
    if sha_bytes(exchange_bytes) != MSE_PAGE_SHA:
        raise ValueError("MSE corporate-action capture hash mismatch")
    html = exchange_bytes.decode("utf-8", errors="replace")
    phrase = "Sub-division from Rs. 10/- to Rs. 2/- per share"
    occurrence = html.index(phrase)
    row_start = html.rfind("<tr", 0, occurrence)
    row_end = html.index("</tr>", occurrence) + len("</tr>")
    if sha_bytes(html[row_start:row_end].encode()) != MSE_ROW_SHA:
        raise ValueError("MSE selected action row hash mismatch")
    result = evaluate_tier2(evidence)
    pre_close = Decimal(price_rows["2018-09-06"]["close"])
    ex_open = Decimal(price_rows["2018-09-07"]["open"])
    price_factor = Fraction(1, 5)
    adjusted = Decimal(pre_close * price_factor.numerator) / Decimal(price_factor.denominator)
    with localcontext() as context:
        context.prec = 34
        raw_change = (ex_open / pre_close - 1) * 100
        adjusted_change = (ex_open / adjusted - 1) * 100
    if adjusted != Decimal("335.23"):
        raise ValueError("Exact price factor calculation mismatch")
    # The raw ex-date bar remains the source row. Only pre-ex observations are adjusted.
    result.update({"share_multiplier": "5", "price_factor": "1/5", "price_rows": price_metadata,
                   "raw_pre_ex_close": str(pre_close), "adjusted_pre_ex_close": str(adjusted),
                   "ex_date_raw_open": str(ex_open), "raw_open_change_percent": str(raw_change),
                   "adjusted_open_change_percent": str(adjusted_change),
                   "ex_date_raw_ohlc_unchanged": True})
    if result["verification"]["official_isin_continuity_around_ex_date"] is not True:
        raise ValueError("Official identity continuity gate failed")
    return policy, evidence, result


def verify_v5(q):
    disk = json.loads(V5_MANIFEST_PATH.read_text())
    if digest(disk) != V5_FP or disk["dataset_version"] != V5 or disk["dataset_tag"] != "DEVELOPMENT_ONLY":
        raise ValueError("Frozen on-disk V5 manifest does not match the pinned fingerprint")
    q.execute("SELECT fingerprint,manifest_json FROM historical_v5_dataset WHERE dataset_version=%s", (V5,))
    row = q.fetchone()
    if not row or row[0] != V5_FP or digest(json.loads(row[1])) != V5_FP:
        raise ValueError("Frozen database V5 manifest does not match the pin")
    manifest = json.loads(row[1])
    if manifest != disk:
        raise ValueError("V5 database and file manifests differ")
    return manifest


def fetch_target_v5(q):
    q.execute(f"SELECT {ELIGIBILITY_COLUMNS} FROM historical_v5_eligibility WHERE dataset_version=%s AND security_id=%s AND trade_date='2018-09-07'",
              (V5, SECURITY))
    rows = q.fetchall()
    if len(rows) != 1:
        raise ValueError("V5 ZENSARTECH ex-date row is missing or nonunique")
    row = dict(zip([d.name for d in q.description], rows[0]))
    q.execute("SELECT count(*) FROM historical_v5_eligibility WHERE dataset_version=%s AND security_id=%s AND action_quarantined", (V5, SECURITY))
    quarantined = q.fetchone()[0]
    if quarantined != 1 or row["isin"] != "INE520A01019" or not row["base_eligible"] or row["protected_window"]:
        raise ValueError("V5 target quarantine/identity/base eligibility is not the expected single-row case")
    if row["instrument_excluded"] or row["source_conflict"] or row["identity_conflict"]:
        raise ValueError("V5 target has an unrelated exclusion or identity conflict")
    if "MECHANICAL_PRICE_EVENT" not in row["quarantine_severities"]:
        raise ValueError("V5 target is not quarantined solely by the unresolved mechanical event")
    before = dict(row)
    row.update(dataset_version=V6, action_evidence_quality="TIER_2_PRIMARY_SOURCE_FALLBACK",
               development_research_eligible=True, data_quality_reason=None, quality_eligible=True,
               action_quarantined=False, quarantine_severities=[], low_confidence_action_evidence=False)
    changed = sorted(k for k in before if k != "dataset_version" and before[k] != row[k])
    allowed = sorted(("action_evidence_quality", "development_research_eligible", "data_quality_reason",
                      "quality_eligible", "action_quarantined", "quarantine_severities"))
    if changed != allowed:
        raise ValueError(f"Unexpected V5-to-V6 target fields changed: {changed}")
    return before, row


def row_fingerprint(row):
    stable = {k: (v.isoformat() if hasattr(v, "isoformat") else v) for k, v in row.items()}
    return digest(stable)


def expected_manifest(v5, before, row, evidence, policy, result):
    delta_sha = row_fingerprint(row)
    before_sha = row_fingerprint(before)
    changed = sorted(k for k in before if k != "dataset_version" and before[k] != row[k])
    policy_sha = digest(policy)
    evidence_sha = digest(evidence)
    factor = {"action_id": ACTION, "security_id": SECURITY, "ex_date": "2018-09-07",
              "first_observed_session": None, "numerator": 1, "denominator": 5,
              "share_multiplier_numerator": 5, "share_multiplier_denominator": 1,
              "evidence_tier": "TIER_2_PRIMARY_SOURCE_FALLBACK",
              "issuer_approval_date": "2018-08-08",
              "knowledge_availability": "HISTORICAL_PRIMARY_SOURCE_CONFIRMED"}
    factor_sha = digest(factor)
    manifest = {
        "dataset_version": V6,
        "dataset_tag": "DEVELOPMENT_ONLY",
        "parent_dataset_version": V5,
        "parent_dataset_fingerprint": V5_FP,
        "parent_eligibility_sha256": v5["eligibility_sha256"],
        "policy_version": EVIDENCE_POLICY,
        "policy_sha256": policy_sha,
        "targeted_evidence_sha256": evidence_sha,
        "eligibility_rule_version": v5["eligibility_rule_version"],
        "corporate_action_rule_version": v5["corporate_action_rule_version"],
        "protected_range_policy_version": v5["protected_range_policy_version"],
        "date_range": v5["date_range"],
        "protected_ranges": v5["protected_ranges"],
        "action": {"action_id": ACTION, "security_id": SECURITY, "symbol": "ZENSARTECH",
                   "isin": "INE520A01019", "type": "SPLIT", "old_face_value": "10", "new_face_value": "2",
                   "share_multiplier": "5", "price_factor": "1/5", "evidence_tier": "TIER_2_PRIMARY_SOURCE_FALLBACK",
                   "ex_date": "2018-09-07", "record_date": "2018-09-10", "first_observed_session": None,
                   "knowledge_availability": "HISTORICAL_PRIMARY_SOURCE_CONFIRMED",
                   "issuer_approval_date": "2018-08-08"},
        "source_hashes": {"issuer_document_sha256": None,
                           "exchange_page_sha256": "83bd094dc66a5d66edae971ae4e7fd58f555fdab5a2036426440142ca76f8bef",
                           "exchange_selected_row_sha256": "99c9e3b2f031871d2cb8f67391d65a729ead62b75f67854e3e199faff367f043",
                           "nse_bhavcopies": {r[1]: r[2] for r in SOURCE_ROWS},
                           "nse_selected_rows": {r[1]: r[6] for r in SOURCE_ROWS}},
        "row_counts": {"eligibility_rows": v5["eligibility_row_count"],
                       "development_eligible_rows": v5["development_eligible_row_count"] + 1,
                       "development_eligible_securities": v5["development_eligible_security_count"],
                       "price_rows": v5["price_row_count"], "sessions": v5["session_count"],
                       "canonical_actions": v5["canonical_action_count"] + 1,
                       "tier2_action_rows": 1, "eligibility_delta_rows": 1,
                       "action_evidence_rows": 4, "raw_price_evidence_rows": 2,
                       "factors": 7},
        "delta": {"kind": "ZENSARTECH_ACTION_EFFECT", "changed_rows": 1,
                  "security_id": SECURITY, "trade_date": "2018-09-07", "row_sha256": delta_sha,
                  "parent_row_sha256": before_sha, "changed_fields": changed,
                  "factor_sha256": factor_sha,
                  "effective_fingerprint_scheme": "SHA256(parent-fingerprint, parent-data-hash, delta-row-hash, factor-hash, evidence-hash)"},
        "integrity": {"raw_prices_changed": False, "unrelated_actions_added": 0,
                      "instrument_or_classification_changes": 0, "protected_data_accessed": False,
                      "strategy_run": False, "source_rows_added_to_global_price_table": 0},
    }
    fingerprint = digest(manifest)
    report = {
        "dataset_version": V6, "dataset_tag": "DEVELOPMENT_ONLY", "fingerprint": fingerprint,
        "parent_v5_fingerprint": V5_FP, "delta_rows": 1, "attribution": {"ZENSARTECH_ACTION_EFFECT": 1},
        "v5_to_v6": {"eligibility_rows": 0, "development_eligible_rows": 1,
                      "canonical_actions": 1, "price_rows": 0, "instrument_classifications": 0},
        "price_validation": {"pre_ex_raw_close": result["raw_pre_ex_close"],
                             "pre_ex_adjusted_close": result["adjusted_pre_ex_close"],
                             "ex_date_raw_open": result["ex_date_raw_open"],
                             "raw_open_change_percent": result["raw_open_change_percent"],
                             "adjusted_open_change_percent": result["adjusted_open_change_percent"],
                             "ex_date_raw_ohlc_unchanged": True},
        "tiers": {"issuer": "PASS", "regulated_exchange": "PASS", "official_nse_raw_prices": "PASS",
                  "identity_continuity": "PASS", "exact_mechanics": "PASS", "first_observed_session": None},
        "reproducibility": {"scheme": "parent plus deterministic overlay; second run verifies persisted hashes and writes zero rows"},
    }
    return manifest, fingerprint, report, delta_sha, factor_sha


def create_tables(q):
    q.execute("""CREATE TABLE historical_action_evidence_policy(
      policy_version text PRIMARY KEY,policy_sha256 varchar(64) NOT NULL,policy_json text NOT NULL)""")
    q.execute("""CREATE TABLE historical_v6_dataset(
      dataset_version text PRIMARY KEY,dataset_tag text NOT NULL CHECK(dataset_tag='DEVELOPMENT_ONLY'),
      frozen_at timestamptz NOT NULL DEFAULT now(),fingerprint varchar(64) NOT NULL,manifest_json text NOT NULL,report_json text NOT NULL)""")
    q.execute("CREATE TABLE historical_v6_eligibility_delta (LIKE historical_v5_eligibility INCLUDING DEFAULTS)")
    q.execute("ALTER TABLE historical_v6_eligibility_delta ADD PRIMARY KEY(dataset_version,security_id,trade_date)")
    q.execute("""CREATE TABLE historical_v6_canonical_action(
      action_id uuid PRIMARY KEY,security_id uuid NOT NULL,symbol text NOT NULL,isin text NOT NULL,action_type text NOT NULL,
      old_face_value numeric NOT NULL,new_face_value numeric NOT NULL,share_multiplier_numerator numeric NOT NULL,
      share_multiplier_denominator numeric NOT NULL,price_factor_numerator numeric NOT NULL,price_factor_denominator numeric NOT NULL,
      ex_date date NOT NULL,record_date date NOT NULL,first_observed_session date,evidence_tier text NOT NULL,
      issuer_approval_date date NOT NULL,knowledge_availability text NOT NULL,canonical_status text NOT NULL,
      evidence_policy_version text NOT NULL)""")
    q.execute("""CREATE TABLE historical_v6_action_evidence(
      evidence_id varchar(64) PRIMARY KEY,action_id uuid NOT NULL,source_role text NOT NULL,source_class text NOT NULL,
      source_url text NOT NULL,source_sha256 varchar(64),document_title text,document_date date,approval_date date,
      retrieved_on date NOT NULL,verification_fields_json text NOT NULL,excerpt text,hash_status text)""")
    q.execute("""CREATE TABLE historical_v6_price_evidence(
      action_id uuid NOT NULL,trade_date date NOT NULL,source_filename text NOT NULL,source_sha256 varchar(64) NOT NULL,
      member_filename text NOT NULL,member_sha256 varchar(64) NOT NULL,source_row_number bigint NOT NULL,
      raw_row text NOT NULL,row_sha256 varchar(64) NOT NULL,symbol text NOT NULL,series text NOT NULL,isin text NOT NULL,
      open numeric NOT NULL,high numeric NOT NULL,low numeric NOT NULL,close numeric NOT NULL,prev_close numeric NOT NULL,
      PRIMARY KEY(action_id,trade_date))""")
    q.execute("""CREATE TABLE historical_v6_row_attribution(
      dataset_version text NOT NULL,security_id uuid NOT NULL,trade_date date NOT NULL,
      attribution text NOT NULL CHECK(attribution='ZENSARTECH_ACTION_EFFECT'),
      PRIMARY KEY(dataset_version,security_id,trade_date))""")


def insert_evidence(q, evidence, result, delta_row):
    policy = json.loads(POLICY_PATH.read_text())
    policy_json = canonical(policy)
    q.execute("INSERT INTO historical_action_evidence_policy VALUES(%s,%s,%s)",
              (EVIDENCE_POLICY, digest(policy), policy_json))
    event = evidence["event"]
    q.execute("""INSERT INTO historical_v6_canonical_action VALUES
      (%s,%s,%s,%s,'SPLIT',10,2,5,1,1,5,'2018-09-07','2018-09-10',NULL,
       'TIER_2_PRIMARY_SOURCE_FALLBACK','2018-08-08','HISTORICAL_PRIMARY_SOURCE_CONFIRMED','CONFIRMED',%s)""",
      (ACTION, SECURITY, event["symbol"], event["isin"], EVIDENCE_POLICY))
    sources = evidence["sources"]
    for role, source in sources.items():
        verification = source.get("verified_fields", {})
        sha = source.get("sha256") or source.get("page_sha256") or source.get("source_sha256")
        source_url = source.get("url") or source.get("source_url")
        source_class = source["source_class"]
        source_title = source.get("title") or source.get("source_filename")
        document_date = source.get("document_date")
        approval = source.get("approval_date")
        retrieved = source.get("retrieved_on") or source.get("captured_on") or "2026-10-13"
        excerpt = source.get("verified_excerpt") or source.get("raw_row") or source.get("selected_row")
        hash_status = source.get("hash_status")
        evidence_id = sha_bytes((ACTION + "|" + role + "|" + source_url).encode())
        q.execute("""INSERT INTO historical_v6_action_evidence VALUES(%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)""",
                  (evidence_id, ACTION, role, source_class, source_url, sha, source_title, document_date,
                   approval, retrieved, canonical(verification), excerpt, hash_status))
    for row in result["price_rows"]:
        fields = row["fields"]
        q.execute("""INSERT INTO historical_v6_price_evidence VALUES
          (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)""",
          (ACTION, row["trade_date"], row["source_filename"], row["source_sha256"], row["member_filename"],
           row["member_sha256"], row["source_row_number"], row["raw_row"], row["row_sha256"],
           fields["symbol"], fields["series"], fields["isin"], fields["open"], fields["high"],
           fields["low"], fields["close"], fields["prevclose"]))
    q.execute("""INSERT INTO historical_v6_row_attribution VALUES(%s,%s,'2018-09-07','ZENSARTECH_ACTION_EFFECT')""",
              (V6, SECURITY))
    insert_cols = ELIGIBILITY_COLUMNS.split(",")
    q.execute("INSERT INTO historical_v6_eligibility_delta(" + ",".join(insert_cols) + ") VALUES (" +
              ",".join(["%s"] * len(insert_cols)) + ")", tuple(delta_row[c] for c in insert_cols))


def create_views(q):
    q.execute("""CREATE VIEW nse_free_development_v6_universe WITH(security_barrier=true) AS
      SELECT v.* FROM historical_v5_eligibility v
      WHERE v.dataset_version='NSE-FREE-DEV-2015-2026-V5' AND NOT v.protected_window
        AND NOT EXISTS(SELECT 1 FROM historical_v6_eligibility_delta d WHERE d.security_id=v.security_id AND d.trade_date=v.trade_date)
      UNION ALL
      SELECT d.* FROM historical_v6_eligibility_delta d WHERE d.dataset_version='NSE-FREE-DEV-2015-2026-V6' AND NOT d.protected_window""")
    q.execute("CREATE VIEW nse_free_development_v6_prices WITH(security_barrier=true) AS SELECT * FROM nse_free_development_v5_prices")
    q.execute("""CREATE VIEW nse_free_development_v6_factors WITH(security_barrier=true) AS
      SELECT action_id,security_id,ex_date,first_observed_session,numerator,denominator,
        'TIER_1_OFFICIAL_NSE_PR_BC'::text evidence_tier,NULL::date issuer_approval_date,
        'FIRST_OBSERVED_SESSION'::text knowledge_availability,
        denominator::numeric share_multiplier_numerator,numerator::numeric share_multiplier_denominator,
        numerator::numeric price_factor_numerator,denominator::numeric price_factor_denominator
      FROM nse_free_development_v5_factors
      UNION ALL
      SELECT action_id,security_id,ex_date,first_observed_session,price_factor_numerator,price_factor_denominator,
        evidence_tier,issuer_approval_date,knowledge_availability,
        share_multiplier_numerator,share_multiplier_denominator,price_factor_numerator,price_factor_denominator
      FROM historical_v6_canonical_action WHERE canonical_status='CONFIRMED' AND evidence_policy_version='CORPORATE_ACTION_EVIDENCE_V2'""")
    q.execute("""CREATE VIEW nse_free_development_v6_manifest WITH(security_barrier=true) AS
      SELECT dataset_version,dataset_tag,fingerprint,manifest_json FROM historical_v6_dataset
      WHERE dataset_version='NSE-FREE-DEV-2015-2026-V6'""")


def freeze_and_grant(q):
    q.execute("""DO $$ BEGIN IF NOT EXISTS(SELECT 1 FROM pg_roles WHERE rolname='nse_free_dev_v6_reader') THEN
      CREATE ROLE nse_free_dev_v6_reader NOLOGIN NOINHERIT NOBYPASSRLS; END IF; END $$""")
    q.execute("GRANT USAGE ON SCHEMA public TO nse_free_dev_v6_reader")
    q.execute("GRANT SELECT ON nse_free_development_v5_prices,nse_free_development_v5_universe,nse_free_development_v5_factors TO nse_free_dev_v6_reader")
    q.execute("GRANT SELECT ON nse_free_development_v6_universe,nse_free_development_v6_prices,nse_free_development_v6_factors,nse_free_development_v6_manifest TO nse_free_dev_v6_reader")
    for table in ("historical_v6_dataset", "historical_v6_eligibility_delta", "historical_v6_canonical_action",
                  "historical_v6_action_evidence", "historical_v6_price_evidence", "historical_v6_row_attribution",
                  "historical_action_evidence_policy"):
        q.execute("SELECT has_table_privilege('nse_free_dev_v6_reader',%s,'SELECT')", (table,))
        if q.fetchone()[0]:
            raise ValueError("V6 reader has direct base-table access: " + table)
    q.execute("""CREATE FUNCTION historical_v6_no_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
      BEGIN RAISE EXCEPTION 'Frozen V6 evidence and dataset are immutable'; END $$""")
    for table in ("historical_v6_dataset", "historical_v6_eligibility_delta", "historical_v6_canonical_action",
                  "historical_v6_action_evidence", "historical_v6_price_evidence", "historical_v6_row_attribution",
                  "historical_action_evidence_policy"):
        q.execute(f"CREATE TRIGGER {table}_v6_frozen BEFORE INSERT OR UPDATE OR DELETE ON {table} FOR EACH ROW EXECUTE FUNCTION historical_v6_no_mutation()")
        q.execute(f"CREATE TRIGGER {table}_v6_frozen_truncate BEFORE TRUNCATE ON {table} FOR EACH STATEMENT EXECUTE FUNCTION historical_v6_no_mutation()")


def existing_v6(q, expected):
    q.execute("SELECT fingerprint,manifest_json,report_json FROM historical_v6_dataset WHERE dataset_version=%s", (V6,))
    record = q.fetchone()
    if not record:
        return False
    if record[0] != expected[1] or json.loads(record[1]) != expected[0] or json.loads(record[2]) != expected[2]:
        raise ValueError("Existing V6 differs from deterministic expected manifest/report")
    for table, sql, expected_count in (
        ("overlay", "SELECT count(*) FROM historical_v6_eligibility_delta WHERE dataset_version='NSE-FREE-DEV-2015-2026-V6'", 1),
        ("action", "SELECT count(*) FROM historical_v6_canonical_action WHERE action_id='" + ACTION + "'", 1),
        ("evidence", "SELECT count(*) FROM historical_v6_action_evidence WHERE action_id='" + ACTION + "'", 4),
        ("raw_prices", "SELECT count(*) FROM historical_v6_price_evidence WHERE action_id='" + ACTION + "'", 2),
        ("attribution", "SELECT count(*) FROM historical_v6_row_attribution WHERE dataset_version='NSE-FREE-DEV-2015-2026-V6'", 1),
    ):
        q.execute(sql)
        if q.fetchone()[0] != expected_count:
            raise ValueError(f"Persisted V6 {table} row count changed")
    q.execute("SELECT count(*) FROM nse_free_development_v6_factors")
    if q.fetchone()[0] != 7:
        raise ValueError("V6 effective factor count changed")
    q.execute("SELECT count(*) FROM nse_free_development_v6_universe WHERE security_id=%s AND trade_date='2018-09-07' AND development_research_eligible", (SECURITY,))
    if q.fetchone()[0] != 1:
        raise ValueError("Persisted V6 target eligibility changed")
    q.execute(f"SELECT {ELIGIBILITY_COLUMNS} FROM historical_v6_eligibility_delta WHERE dataset_version=%s AND security_id=%s AND trade_date='2018-09-07'", (V6, SECURITY))
    row = q.fetchone()
    if not row or row_fingerprint(dict(zip([d.name for d in q.description], row))) != expected[0]["delta"]["row_sha256"]:
        raise ValueError("Persisted V6 eligibility overlay hash changed")
    q.execute("SELECT policy_sha256,policy_json FROM historical_action_evidence_policy WHERE policy_version=%s", (EVIDENCE_POLICY,))
    policy = q.fetchone()
    if not policy or policy[0] != expected[0]["policy_sha256"] or digest(json.loads(policy[1])) != policy[0]:
        raise ValueError("Persisted CORPORATE_ACTION_EVIDENCE_V2 differs")
    q.execute("SELECT security_id::text,symbol,isin,action_type,old_face_value::text,new_face_value::text,share_multiplier_numerator::text,share_multiplier_denominator::text,price_factor_numerator::text,price_factor_denominator::text,ex_date::text,record_date::text,first_observed_session,evidence_tier,issuer_approval_date::text,knowledge_availability,canonical_status,evidence_policy_version FROM historical_v6_canonical_action WHERE action_id=%s", (ACTION,))
    action = q.fetchone()
    if (not action or action[0:4] != (SECURITY, "ZENSARTECH", "INE520A01019", "SPLIT")
            or action[4:12] != ("10", "2", "5", "1", "1", "5", "2018-09-07", "2018-09-10")
            or action[12] is not None or action[13:] != ("TIER_2_PRIMARY_SOURCE_FALLBACK", "2018-08-08",
                "HISTORICAL_PRIMARY_SOURCE_CONFIRMED", "CONFIRMED", EVIDENCE_POLICY)):
        raise ValueError("Persisted V6 canonical action differs")
    expected_sources = json.loads(EVIDENCE_PATH.read_text())["sources"]
    q.execute("SELECT source_role,source_url,source_sha256,verification_fields_json FROM historical_v6_action_evidence WHERE action_id=%s ORDER BY source_role", (ACTION,))
    persisted_sources = q.fetchall()
    if len(persisted_sources) != 4:
        raise ValueError("Persisted V6 evidence source count changed")
    for role, url, source_sha, fields_json in persisted_sources:
        source = expected_sources[role]
        if url != (source.get("url") or source.get("source_url")):
            raise ValueError("Persisted V6 evidence URL changed: " + role)
        wanted_sha = source.get("sha256") or source.get("page_sha256") or source.get("source_sha256")
        if source_sha != wanted_sha or json.loads(fields_json) != source.get("verified_fields", {}):
            raise ValueError("Persisted V6 evidence content hash/fields changed: " + role)
    q.execute("SELECT trade_date::text,source_filename,source_sha256,member_filename,member_sha256,source_row_number,row_sha256,raw_row FROM historical_v6_price_evidence WHERE action_id=%s ORDER BY trade_date", (ACTION,))
    prices = q.fetchall()
    wanted_prices = [(day, filename, archive_sha, member, member_sha, line, row_sha,
                      EXPECTED_ROWS[day]) for day, filename, archive_sha, member, member_sha, line, row_sha in SOURCE_ROWS]
    if prices != wanted_prices:
        raise ValueError("Persisted V6 raw NSE price evidence differs")
    return True


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--db-properties", default=str(ROOT / "src/main/resources/application.properties"))
    parser.add_argument("--price-evidence-dir", default="/private/tmp")
    parser.add_argument("--exchange-capture", default="/private/tmp/zensartech-mse-corporate-action.html")
    parser.add_argument("--validate-only", action="store_true")
    args = parser.parse_args()
    policy, evidence, result = validate_evidence(args.price_evidence_dir, args.exchange_capture)
    if args.validate_only:
        print(json.dumps({"tier2_evidence": "PASS", "action": evidence["event"],
                          "raw_pre_ex_close": result["raw_pre_ex_close"],
                          "adjusted_pre_ex_close": result["adjusted_pre_ex_close"],
                          "ex_date_raw_open": result["ex_date_raw_open"],
                          "raw_open_change_percent": result["raw_open_change_percent"],
                          "adjusted_open_change_percent": result["adjusted_open_change_percent"]}, sort_keys=True, indent=2))
        return
    c = connect(args.db_properties)
    try:
        with c:
            with c.cursor() as q:
                q.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ")
                q.execute("SELECT pg_advisory_xact_lock(48150006)")
                q.execute("SELECT to_regclass('public.historical_v6_dataset')")
                schema_exists = q.fetchone()[0] is not None
                v5 = verify_v5(q)
                before, delta = fetch_target_v5(q)
                manifest, fingerprint, report, delta_sha, factor_sha = expected_manifest(v5, before, delta, evidence, policy, result)
                if schema_exists:
                    if not existing_v6(q, (manifest, fingerprint, report)):
                        raise ValueError("V6 dataset schema exists without its immutable manifest")
                    if not V6_MANIFEST_PATH.exists() or json.loads(V6_MANIFEST_PATH.read_text()) != manifest:
                        raise ValueError("Persisted V6 source manifest file differs; refusing overwrite")
                    if not V6_REPORT_PATH.exists() or json.loads(V6_REPORT_PATH.read_text()) != report:
                        raise ValueError("Persisted V6 source report file differs; refusing overwrite")
                    print(json.dumps({"dataset_version": V6, "fingerprint": fingerprint,
                                      "persisted_additions": 0, "identical_manifest": True,
                                      "identical_row_counts": True}, sort_keys=True, indent=2))
                    return
                if V6_MANIFEST_PATH.exists() or V6_REPORT_PATH.exists():
                    raise FileExistsError("V6 output artifact exists without a database freeze; refusing overwrite")
                create_tables(q)
                insert_evidence(q, evidence, result, delta)
                create_views(q)
                q.execute("SELECT count(*) FROM historical_v6_action_evidence WHERE action_id=%s", (ACTION,))
                if q.fetchone()[0] != 4:
                    raise ValueError("V6 primary evidence rows incomplete")
                q.execute("SELECT count(*) FROM historical_v6_price_evidence WHERE action_id=%s", (ACTION,))
                if q.fetchone()[0] != 2:
                    raise ValueError("V6 official raw price evidence incomplete")
                q.execute("SELECT count(*) FROM nse_free_development_v6_factors")
                if q.fetchone()[0] != 7:
                    raise ValueError("V6 inherited plus targeted factor count mismatch")
                q.execute("SELECT count(*) FROM nse_free_development_v6_universe WHERE security_id=%s AND trade_date='2018-09-07' AND development_research_eligible", (SECURITY,))
                if q.fetchone()[0] != 1:
                    raise ValueError("Target ZENSARTECH row did not become development eligible")
                q.execute("SELECT count(*) FROM historical_v6_eligibility_delta WHERE dataset_version=%s", (V6,))
                if q.fetchone()[0] != 1:
                    raise ValueError("V6 must contain exactly one eligibility override")
                q.execute("INSERT INTO historical_v6_dataset(dataset_version,dataset_tag,fingerprint,manifest_json,report_json) VALUES(%s,'DEVELOPMENT_ONLY',%s,%s,%s)",
                          (V6, fingerprint, canonical(manifest), canonical(report)))
                freeze_and_grant(q)
        V6_MANIFEST_PATH.write_text(json.dumps(manifest, sort_keys=True, indent=2) + "\n")
        V6_REPORT_PATH.write_text(json.dumps(report, sort_keys=True, indent=2) + "\n")
        print(json.dumps({"dataset_version": V6, "fingerprint": fingerprint,
                          "eligibility_delta_rows": 1, "persisted_additions": 1,
                          "action_id": ACTION, "factor": "1/5", "report": report}, sort_keys=True, indent=2))
    finally:
        c.close()


if __name__ == "__main__":
    main()
