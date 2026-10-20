#!/usr/bin/env python3
"""Freeze SECURITY_CONTINUITY_EVIDENCE_V1 as an immutable V7 overlay on V6."""
import argparse
import csv
import hashlib
import io
import json
import pathlib
import sys
import zipfile

sys.path.insert(0, str(pathlib.Path(__file__).parent))
from DevelopmentUniverse import canonical, digest, query_hash
from DevelopmentShield import protected_window
from NsedataSeedImport import connect
from SecurityContinuityEvidenceV1 import POLICY_VERSION, validate_continuity_evidence

ROOT = pathlib.Path(__file__).resolve().parents[1]
V6 = "NSE-FREE-DEV-2015-2026-V6"
V7 = "NSE-FREE-DEV-2015-2026-V7"
V6_FP = "6aa717b04cb9ac7b891635ff4d10c904a8d77c40e0aa76a233a0941d494a35fc"
OLD_ID = "bf2613a6-6cf4-47f5-ac27-f89fcaea3ccb"
NEW_ID = "d77ced34-c95a-41b0-aa78-e8735f5fc822"
ACTION_ID = "ba913463-5a14-53ce-b6e6-37343dd3e683"
EFFECTIVE = "2018-09-10"
ACCESS_END = "2023-01-02"
IDENTIFIER_HISTORY = [
    {"observation_id": "d55c2164-3d88-5cf1-9c9a-2cb10ff7527b", "identifier_value": "INE520A01019",
     "valid_from": "2015-01-01", "valid_to": "2018-09-07"},
    {"observation_id": "c934da3a-fb32-5e9c-b59b-dd9d976bbf1c", "identifier_value": "INE520A01027",
     "valid_from": "2018-09-10", "valid_to": None},
]
EVIDENCE_PATH = ROOT / "docs/security-continuity-evidence-v1.json"
POLICY_PATH = ROOT / "docs/security-continuity-evidence-policy-v1.json"
V6_MANIFEST_PATH = ROOT / "docs/nse-free-dev-2015-2026-v6-manifest.json"
V7_MANIFEST_PATH = ROOT / "docs/nse-free-dev-2015-2026-v7-manifest.json"
V7_REPORT_PATH = ROOT / "docs/nse-free-dev-2015-2026-v7-report.json"
NSE_POST_PATH = ROOT / "docs/corporate-action-evidence-v2/cm10SEP2018bhav.csv.zip"

V6_COLUMNS = (
    "dataset_version,security_id,trade_date,symbol,isin,base_eligible,action_evidence_quality,"
    "instrument_evidence_quality,development_research_eligible,data_quality_reason,quality_eligible,"
    "action_quarantined,source_conflict,instrument_excluded,instrument_type,protected_window,history_start,"
    "source_artifact_id,source_row_number,quarantine_severities,action_categories,official_adjustment_required,"
    "low_confidence_action_evidence,history_observation_count,avg_turnover126,turnover_percentile,source_quality,"
    "classification,excluded_etf,excluded_sme,identity_conflict,base_action_quarantine,restored_session"
)


def sha_bytes(value):
    return hashlib.sha256(value).hexdigest()


def sha_file(path):
    return sha_bytes(pathlib.Path(path).read_bytes())


def verify_v6(q):
    manifest = json.loads(V6_MANIFEST_PATH.read_text())
    if digest(manifest) != V6_FP or manifest.get("dataset_version") != V6:
        raise ValueError("Frozen V6 on-disk manifest does not match its pin")
    q.execute("SELECT fingerprint,manifest_json FROM historical_v6_dataset WHERE dataset_version=%s", (V6,))
    row = q.fetchone()
    if not row or row[0] != V6_FP or json.loads(row[1]) != manifest or digest(json.loads(row[1])) != V6_FP:
        raise ValueError("Database V6 manifest differs from its pinned file")
    if manifest.get("dataset_tag") != "DEVELOPMENT_ONLY":
        raise ValueError("V6 is not a development-only parent")
    return manifest


def verify_nse_post_bar(evidence):
    expected = next(e for e in evidence["evidence"] if e["role"] == "OFFICIAL_NSE_POST_EVENT_NEW_IDENTIFIER")
    archive_bytes = NSE_POST_PATH.read_bytes()
    if sha_bytes(archive_bytes) != expected["source_sha256"]:
        raise ValueError("Official NSE 2018-09-10 bhavcopy SHA-256 mismatch")
    with zipfile.ZipFile(io.BytesIO(archive_bytes)) as archive:
        if archive.namelist() != [expected["member_filename"]]:
            raise ValueError("Unexpected official NSE archive members")
        member_bytes = archive.read(expected["member_filename"])
    if sha_bytes(member_bytes) != expected["member_sha256"]:
        raise ValueError("Official NSE 2018-09-10 member SHA-256 mismatch")
    lines = member_bytes.splitlines(keepends=True)
    if len(lines) < expected["source_row_number"]:
        raise ValueError("Official NSE selected row number is outside the member")
    raw = lines[expected["source_row_number"] - 1]
    raw_text = raw.rstrip(b"\r\n").decode("utf-8-sig")
    if raw_text != expected["raw_row"] or sha_bytes(raw) != expected["row_sha256"]:
        raise ValueError("Official NSE selected new-ISIN row does not match evidence")
    rows = list(csv.DictReader(io.StringIO(member_bytes.decode("utf-8-sig"))))
    selected = rows[expected["source_row_number"] - 2]
    if (selected.get("SYMBOL", "").strip(), selected.get("SERIES", "").strip(),
            selected.get("ISIN", "").strip(), selected.get("TIMESTAMP", "").strip()) != (
            "ZENSARTECH", "EQ", "INE520A01027", "10-SEP-2018"):
        raise ValueError("Official NSE post-event identity/date validation failed")
    return expected


def validate_database_evidence(q, evidence):
    # The V6 action is the only canonical action for this symbol through the transition.
    q.execute("""SELECT action_id::text,security_id::text,symbol,isin,action_type,
      old_face_value::text,new_face_value::text,share_multiplier_numerator::text,
      price_factor_numerator::text,price_factor_denominator::text,ex_date::text,record_date::text,
      canonical_status,evidence_tier FROM historical_v6_canonical_action
      WHERE symbol='ZENSARTECH' AND ex_date<='2018-09-10' ORDER BY ex_date""")
    actions = q.fetchall()
    if len(actions) != 1:
        raise ValueError("ZENSARTECH has additional or missing canonical actions before continuity effective date")
    action = actions[0]
    if action != (ACTION_ID, OLD_ID, "ZENSARTECH", "INE520A01019", "SPLIT", "10", "2", "5", "1", "5",
                  "2018-09-07", "2018-09-10", "CONFIRMED", "TIER_2_PRIMARY_SOURCE_FALLBACK"):
        raise ValueError("V6 confirmed ZENSARTECH split differs from the continuity evidence")

    q.execute("""SELECT p.security_id::text,p.symbol,p.isin,count(*),min(p.trade_date)::text,max(p.trade_date)::text,
        count(DISTINCT p.trade_date),count(DISTINCT p.series)
      FROM historical_daily_price p WHERE p.security_id IN (%s,%s) AND p.trade_date<='2023-01-02'
      GROUP BY p.security_id,p.symbol,p.isin ORDER BY min(p.trade_date)""", (OLD_ID, NEW_ID))
    identity_rows = q.fetchall()
    if len(identity_rows) != 2 or identity_rows[0][0:3] != (OLD_ID, "ZENSARTECH", "INE520A01019") \
            or identity_rows[1][0:3] != (NEW_ID, "ZENSARTECH", "INE520A01027"):
        raise ValueError("Raw ZENSARTECH ISIN-to-identity history is not a unique pair")
    if identity_rows[0][5] != "2018-09-07" or identity_rows[1][4] != EFFECTIVE:
        raise ValueError("Raw ZENSARTECH identities do not meet at the expected transition")
    for row in identity_rows:
        q.execute("""SELECT count(DISTINCT security_id),count(DISTINCT symbol),count(DISTINCT isin)
          FROM historical_daily_price WHERE isin=%s AND trade_date<='2023-01-02'""", (row[2],))
        if q.fetchone() != (1, 1, 1):
            raise ValueError("An ISIN resolves to multiple raw identities or symbols")

    q.execute("""SELECT security_id::text,identifier_value,observed_on::text FROM historical_identifier_history
      WHERE security_id IN (%s,%s) AND identifier_type='ISIN' AND observed_on<='2023-01-02'
      ORDER BY observed_on,security_id""", (OLD_ID, NEW_ID))
    identifiers = q.fetchall()
    if (OLD_ID, "INE520A01019", "2015-01-01") not in identifiers or \
            (NEW_ID, "INE520A01027", EFFECTIVE) not in identifiers:
        raise ValueError("Effective-dated ISIN history lacks the verified old/new observations")

    # No symbol/name-only merge: official exchange split row names the issuer, the two
    # official NSE bars bind the old/new ISINs, and the market calendar confirms adjacency.
    calendar_path = ROOT / "tools/research-calendar/nse-research-sessions-2015-2022-v1.csv"
    calendar_manifest = json.loads((ROOT / "tools/research-calendar/manifest.json").read_text())
    if sha_file(calendar_path) != calendar_manifest["calendar_sha256"]:
        raise ValueError("Pinned calendar fingerprint changed")
    dates = [r["trading_date"] for r in csv.DictReader(calendar_path.read_text().splitlines())]
    ix = dates.index("2018-09-07")
    if ix + 1 >= len(dates) or dates[ix + 1] != EFFECTIVE:
        raise ValueError("The old/new official identity sessions are not adjacent on the canonical calendar")
    if "2018-09-08" in dates or "2018-09-09" in dates:
        raise ValueError("Weekend gap is inconsistent with the canonical NSE calendar")

    q.execute("""SELECT count(*),min(trade_date)::text,max(trade_date)::text
      FROM nse_free_development_v6_universe WHERE security_id=%s AND trade_date BETWEEN %s AND %s""",
      (NEW_ID, EFFECTIVE, ACCESS_END))
    target_count = q.fetchone()
    if target_count != (1068, EFFECTIVE, ACCESS_END):
        raise ValueError(f"Unexpected accessible post-identity row set: {target_count}")
    return {"actions": 1, "identity_observations": identifiers,
            "raw_identity_price_ranges": identity_rows, "accessible_post_identity_rows": target_count[0]}


def create_staging(q):
    q.execute("SET LOCAL work_mem='192MB'")
    q.execute("""CREATE TEMP TABLE v7_target_history ON COMMIT DROP AS
      WITH valid AS (
        SELECT p.security_id,p.trade_date,p.traded_value,
          count(*) OVER(ORDER BY p.trade_date ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW) history_count,
          count(*) OVER w126 turnover_count,avg(p.traded_value) OVER w126 avg_turnover126,
          min(p.trade_date) OVER w253 history_start
        FROM historical_daily_price p
        WHERE p.security_id IN (%s,%s) AND p.trade_date<='%s' AND p.series='EQ'
          AND p.open>0 AND p.high>0 AND p.low>0 AND p.close>0 AND p.low<=LEAST(p.open,p.close)
          AND p.high>=GREATEST(p.open,p.close) AND p.low<=p.high
          AND p.traded_quantity>=0 AND p.traded_value>=0 AND p.total_trades>=0
        WINDOW w126 AS(ORDER BY p.trade_date ROWS BETWEEN 125 PRECEDING AND CURRENT ROW),
               w253 AS(ORDER BY p.trade_date ROWS BETWEEN 252 PRECEDING AND CURRENT ROW))
      SELECT * FROM valid""" % ("'"+OLD_ID+"'", "'"+NEW_ID+"'", ACCESS_END))
    q.execute("CREATE UNIQUE INDEX ON v7_target_history(trade_date)")
    q.execute("""CREATE TEMP TABLE v7_target_rows ON COMMIT DROP AS
      SELECT v.*,v.security_id raw_security_id,h.history_count v7_history_count,
        h.turnover_count v7_turnover_count,h.avg_turnover126 v7_avg_turnover126,h.history_start v7_history_start
      FROM nse_free_development_v6_universe v
      JOIN v7_target_history h ON h.trade_date=v.trade_date AND h.security_id=v.security_id
      WHERE v.security_id=%s AND v.trade_date BETWEEN %s AND %s""", (NEW_ID, EFFECTIVE, ACCESS_END))
    q.execute("CREATE UNIQUE INDEX ON v7_target_rows(trade_date)")
    q.execute("""CREATE TEMP TABLE v7_rank_candidates ON COMMIT DROP AS
      SELECT v.trade_date,v.security_id raw_security_id,v.security_id canonical_security_id,v.avg_turnover126
      FROM nse_free_development_v6_universe v
      WHERE v.trade_date BETWEEN %s AND %s AND v.turnover_percentile IS NOT NULL AND v.security_id<>%s
      UNION ALL
      SELECT t.trade_date,t.raw_security_id,%s::uuid,t.v7_avg_turnover126
      FROM v7_target_rows t
      WHERE t.v7_history_count>=253 AND t.v7_turnover_count=126 AND t.v7_avg_turnover126 IS NOT NULL
        AND NOT t.action_quarantined AND NOT t.source_conflict AND NOT t.instrument_excluded
        AND NOT t.excluded_etf AND NOT t.excluded_sme AND NOT t.identity_conflict""",
      (EFFECTIVE, ACCESS_END, NEW_ID, OLD_ID))
    q.execute("CREATE INDEX ON v7_rank_candidates(trade_date,avg_turnover126)")
    q.execute("""CREATE TEMP TABLE v7_ranked ON COMMIT DROP AS
      SELECT trade_date,raw_security_id,canonical_security_id,avg_turnover126,
        ((rank() OVER(PARTITION BY trade_date ORDER BY avg_turnover126)-1
          +count(*) OVER(PARTITION BY trade_date,avg_turnover126)/2.0)
          /count(*) OVER(PARTITION BY trade_date)) turnover_percentile
      FROM v7_rank_candidates WHERE avg_turnover126 IS NOT NULL""")
    q.execute("CREATE UNIQUE INDEX ON v7_ranked(trade_date,raw_security_id)")
    q.execute("ANALYZE v7_ranked")
    q.execute("""CREATE TEMP TABLE v7_target_delta ON COMMIT DROP AS
      SELECT t.*,
        (r.turnover_percentile>0.10) new_base_eligible,
        (r.turnover_percentile>0.10 AND NOT t.instrument_excluded AND NOT t.action_quarantined AND NOT t.source_conflict) new_quality_eligible,
        (r.turnover_percentile>0.10 AND NOT t.instrument_excluded AND NOT t.action_quarantined AND NOT t.source_conflict AND NOT t.protected_window) new_development_eligible,
        CASE WHEN r.turnover_percentile<=0.10 THEN 'BASE_CAUSAL_UNIVERSE_EXCLUDED' ELSE NULL END new_reason,
        r.turnover_percentile new_turnover_percentile
      FROM v7_target_rows t JOIN v7_ranked r ON r.trade_date=t.trade_date AND r.raw_security_id=t.raw_security_id""")
    q.execute("CREATE UNIQUE INDEX ON v7_target_delta(trade_date)")


def temporary_hash(q, table, order):
    return query_hash(q, f"SELECT * FROM {table} ORDER BY {order}")


def make_manifest(q, v6, continuity, evidence, policy, post_bar, db_evidence):
    q.execute("SELECT count(*),count(*) FILTER(WHERE new_base_eligible),count(*) FILTER(WHERE new_quality_eligible),count(*) FILTER(WHERE new_development_eligible),count(*) FILTER(WHERE NOT t.development_research_eligible),count(*) FILTER(WHERE t.base_eligible IS DISTINCT FROM new_base_eligible) FROM v7_target_delta t")
    target_counts = list(map(int, q.fetchone()))
    q.execute("""SELECT count(*),count(*) FILTER(WHERE r.turnover_percentile IS DISTINCT FROM v.turnover_percentile),
      count(*) FILTER(WHERE v.base_eligible IS DISTINCT FROM (r.turnover_percentile>0.10))
      FROM v7_ranked r JOIN nse_free_development_v6_universe v
        ON v.trade_date=r.trade_date AND v.security_id=r.raw_security_id
      WHERE r.raw_security_id<>%s""", (NEW_ID,))
    rank_counts = list(map(int, q.fetchone()))
    q.execute("""CREATE TEMP TABLE v7_persist_rank ON COMMIT DROP AS
      SELECT trade_date,raw_security_id,canonical_security_id,avg_turnover126,turnover_percentile,
        turnover_percentile>0.10 base_eligible FROM v7_ranked""")
    q.execute("""CREATE TEMP TABLE v7_persist_target ON COMMIT DROP AS
      SELECT %s::text dataset_version,%s::uuid security_id,t.trade_date,t.symbol,t.isin,t.new_base_eligible base_eligible,
        'TIER_2_PRIMARY_SOURCE_FALLBACK'::text action_evidence_quality,t.instrument_evidence_quality,
        t.new_development_eligible development_research_eligible,t.new_reason data_quality_reason,
        t.new_quality_eligible quality_eligible,t.action_quarantined,t.source_conflict,t.instrument_excluded,
        t.instrument_type,false protected_window,t.v7_history_start history_start,t.source_artifact_id,t.source_row_number,
        t.quarantine_severities,t.action_categories,true official_adjustment_required,t.low_confidence_action_evidence,
        t.v7_history_count history_observation_count,t.v7_avg_turnover126 avg_turnover126,t.new_turnover_percentile turnover_percentile,
        t.source_quality,t.classification,t.excluded_etf,t.excluded_sme,t.identity_conflict,t.base_action_quarantine,
        t.restored_session,t.raw_security_id FROM v7_target_delta t""", (V7, OLD_ID))
    target_sha = temporary_hash(q, "v7_persist_target", "trade_date,raw_security_id")
    rank_sha = temporary_hash(q, "v7_persist_rank", "trade_date,raw_security_id")
    continuity_sha = digest(evidence)
    policy_sha = digest(policy)
    implementation_sha = sha_bytes((pathlib.Path(__file__).read_bytes() +
                                     (ROOT / "tools/SecurityContinuityEvidenceV1.py").read_bytes()))
    parent_counts = dict(v6["row_counts"])
    manifest = {
        "dataset_version": V7,
        "dataset_tag": "DEVELOPMENT_ONLY",
        "parent_dataset_version": V6,
        "parent_dataset_fingerprint": V6_FP,
        "date_range": v6["date_range"],
        "development_accessible_through": ACCESS_END,
        "protected_ranges": v6["protected_ranges"],
        "protected_range_policy_version": v6["protected_range_policy_version"],
        "continuity_policy_version": POLICY_VERSION,
        "continuity_policy_sha256": policy_sha,
        "continuity_evidence_sha256": continuity_sha,
        "implementation_sha256": implementation_sha,
        "identity_continuity": {
            "canonical_security_id": continuity.canonical_security_id,
            "pre_identity_id": continuity.pre_identity_id,
            "post_identity_id": continuity.post_identity_id,
            "old_isin": continuity.old_isin,
            "new_isin": continuity.new_isin,
            "symbol": continuity.symbol,
            "effective_session": str(continuity.effective_session),
            "reason": continuity.reason,
            "linked_canonical_action_id": continuity.linked_canonical_action_id,
            "evidence_status": continuity.evidence_status,
            "primary_evidence_references": [
                {"role": item["role"], "source_class": item["source_class"],
                 "source_filename": item.get("source_filename"),
                 "source_sha256": item.get("source_sha256"),
                 "member_filename": item.get("member_filename"),
                 "member_sha256": item.get("member_sha256"),
                 "row_sha256": item.get("row_sha256"), "url": item.get("url") or item.get("source_url")}
                for item in evidence["evidence"]
            ],
        },
        "canonical_identifier_history_sha256": digest(IDENTIFIER_HISTORY),
        "action": {"action_id": ACTION_ID, "type": "SPLIT", "old_face_value": "10",
                   "new_face_value": "2", "share_multiplier": "5", "price_factor": "1/5",
                   "ex_date": "2018-09-07", "record_date": "2018-09-10"},
        "rule_versions": {"eligibility": v6["eligibility_rule_version"],
                           "corporate_action": v6["corporate_action_rule_version"],
                           "continuity": POLICY_VERSION},
        "row_counts": {
            "parent_v6": parent_counts,
            "identity_continuity_rows": 1,
            "canonical_security_identities": 1,
            "canonical_identifier_history_rows": 2,
            "raw_identities_linked": 2,
            "officially_corroborated_post_transition_rows_accessible": db_evidence["accessible_post_identity_rows"],
            "v7_target_eligibility_rows": target_counts[0],
            "turnover_rank_rows": rank_counts[0] + target_counts[0],
            "non_target_turnover_percentile_changes": rank_counts[1],
            "non_target_base_eligibility_changes": rank_counts[2],
            "v6_target_rows_ineligible_before_repair": target_counts[4],
            "target_base_eligibility_changes": target_counts[5],
            "target_v7_base_eligible_rows": target_counts[1],
            "target_v7_quality_eligible_rows": target_counts[2],
            "target_v7_development_eligible_rows": target_counts[3],
            "official_action_count_delta": 0,
            "instrument_classification_delta": 0,
            "raw_price_delta": 0,
            "protected_rows_accessed": 0,
        },
        "delta": {"kind": "ZENSARTECH_IDENTITY_CONTINUITY_EFFECT",
                  "target_eligibility_sha256": target_sha, "turnover_rank_sha256": rank_sha,
                  "continuity_sha256": continuity_sha,
                  "official_post_bar_sha256": post_bar["source_sha256"],
                  "all_effects_attributed_to": "ZENSARTECH_IDENTITY_CONTINUITY_EFFECT"},
        "integrity": {"raw_prices_changed": False, "v1_v6_mutated": False,
                      "protected_data_accessed": False, "strategy_run": False,
                      "paper_journal_touched": False, "unrelated_actions_added": 0,
                      "unrelated_classifications_changed": 0},
    }
    fingerprint = digest(manifest)
    report = {
        "dataset_version": V7, "dataset_tag": "DEVELOPMENT_ONLY", "fingerprint": fingerprint,
        "parent_v6_fingerprint": V6_FP,
        "continuity_decision": "CONFIRMED",
        "continuity_policy": POLICY_VERSION,
        "continuity_evidence_gates": evidence["gates"],
        "v6_to_v7_delta": manifest["row_counts"],
        "attribution": "ZENSARTECH_IDENTITY_CONTINUITY_EFFECT",
        "january_2023_partition_boundary": "2023-01-02 is the last accessible session; protected confirmation begins 2023-01-03.",
        "reproducibility": {"target_eligibility_sha256": target_sha, "turnover_rank_sha256": rank_sha,
                            "second_materialization_additions": 0},
    }
    return manifest, fingerprint, report, {"target": target_sha, "rank": rank_sha}


def create_tables(q):
    q.execute("""CREATE TABLE security_continuity_policy(
      policy_version text PRIMARY KEY,policy_sha256 varchar(64) NOT NULL,policy_json text NOT NULL)""")
    q.execute("""CREATE TABLE historical_v7_dataset(
      dataset_version text PRIMARY KEY,dataset_tag text NOT NULL CHECK(dataset_tag='DEVELOPMENT_ONLY'),
      fingerprint varchar(64) NOT NULL,manifest_json text NOT NULL,report_json text NOT NULL)""")
    q.execute("""CREATE TABLE historical_v7_canonical_security_identity(
      canonical_security_id uuid PRIMARY KEY,issuer_name text NOT NULL,symbol text NOT NULL,
      policy_version text NOT NULL,evidence_status text NOT NULL CHECK(evidence_status='CONFIRMED'))""")
    q.execute("""CREATE TABLE historical_v7_canonical_identifier_history(
      observation_id uuid PRIMARY KEY,canonical_security_id uuid NOT NULL,identifier_type text NOT NULL,
      identifier_value text NOT NULL,valid_from date,valid_to date,evidence_status text NOT NULL,
      source_evidence_sha256 varchar(64) NOT NULL,policy_version text NOT NULL,
      CHECK(valid_from IS NULL OR valid_to IS NULL OR valid_from<=valid_to))""")
    q.execute("""CREATE TABLE historical_v7_identity_continuity(
      dataset_version text NOT NULL,canonical_security_id uuid NOT NULL,pre_identity_id uuid NOT NULL,
      post_identity_id uuid NOT NULL,old_isin text NOT NULL,new_isin text NOT NULL,symbol text NOT NULL,
      effective_session date NOT NULL,reason text NOT NULL,linked_canonical_action_id uuid NOT NULL,
      evidence_status text NOT NULL CHECK(evidence_status='CONFIRMED'),policy_version text NOT NULL,
      evidence_json text NOT NULL,evidence_sha256 varchar(64) NOT NULL,
      PRIMARY KEY(dataset_version,pre_identity_id,post_identity_id),UNIQUE(post_identity_id))""")
    q.execute("""CREATE TABLE historical_v7_turnover_rank(
      trade_date date NOT NULL,raw_security_id uuid NOT NULL,canonical_security_id uuid NOT NULL,
      avg_turnover126 numeric NOT NULL,turnover_percentile numeric NOT NULL,base_eligible boolean NOT NULL,
      PRIMARY KEY(trade_date,raw_security_id))""")
    q.execute("CREATE TABLE historical_v7_eligibility_delta (LIKE historical_v6_eligibility_delta INCLUDING DEFAULTS)")
    q.execute("ALTER TABLE historical_v7_eligibility_delta ADD COLUMN raw_security_id uuid NOT NULL")
    q.execute("ALTER TABLE historical_v7_eligibility_delta ADD PRIMARY KEY(dataset_version,security_id,trade_date)")


def persist_rows(q, evidence, policy):
    q.execute("INSERT INTO security_continuity_policy VALUES(%s,%s,%s)",
              (POLICY_VERSION, digest(policy), canonical(policy)))
    q.execute("""INSERT INTO historical_v7_canonical_security_identity VALUES
      (%s,%s,%s,%s,'CONFIRMED')""",
      (OLD_ID, evidence["issuer_name"], evidence["symbol"], POLICY_VERSION))
    continuity_id = validate_continuity_evidence(evidence)
    for item in IDENTIFIER_HISTORY:
        q.execute("""INSERT INTO historical_v7_canonical_identifier_history VALUES
          (%s,%s,'ISIN',%s,%s,%s,'CONFIRMED',%s,%s)""",
          (item["observation_id"], continuity_id.canonical_security_id, item["identifier_value"],
           item["valid_from"], item["valid_to"], digest(evidence), POLICY_VERSION))
    q.execute("""INSERT INTO historical_v7_identity_continuity VALUES
      (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,'CONFIRMED',%s,%s,%s)""",
      (V7, continuity_id.canonical_security_id, continuity_id.pre_identity_id,
       continuity_id.post_identity_id, continuity_id.old_isin, continuity_id.new_isin,
       continuity_id.symbol, continuity_id.effective_session, continuity_id.reason,
       continuity_id.linked_canonical_action_id, POLICY_VERSION, canonical(evidence), digest(evidence)))
    q.execute("""INSERT INTO historical_v7_turnover_rank
      SELECT trade_date,raw_security_id,canonical_security_id,avg_turnover126,turnover_percentile,base_eligible
      FROM v7_persist_rank""")
    q.execute("""INSERT INTO historical_v7_eligibility_delta(
      dataset_version,security_id,trade_date,symbol,isin,base_eligible,action_evidence_quality,
      instrument_evidence_quality,development_research_eligible,data_quality_reason,quality_eligible,
      action_quarantined,source_conflict,instrument_excluded,instrument_type,protected_window,history_start,
      source_artifact_id,source_row_number,quarantine_severities,action_categories,official_adjustment_required,
      low_confidence_action_evidence,history_observation_count,avg_turnover126,turnover_percentile,source_quality,
      classification,excluded_etf,excluded_sme,identity_conflict,base_action_quarantine,restored_session,raw_security_id)
      SELECT dataset_version,security_id,trade_date,symbol,isin,base_eligible,action_evidence_quality,
        instrument_evidence_quality,development_research_eligible,data_quality_reason,quality_eligible,
        action_quarantined,source_conflict,instrument_excluded,instrument_type,protected_window,history_start,
        source_artifact_id,source_row_number,quarantine_severities,action_categories,official_adjustment_required,
        low_confidence_action_evidence,history_observation_count,avg_turnover126,turnover_percentile,source_quality,
        classification,excluded_etf,excluded_sme,identity_conflict,base_action_quarantine,restored_session,raw_security_id
      FROM v7_persist_target""")


def create_views_and_guards(q):
    q.execute("""CREATE VIEW nse_free_development_v7_universe WITH(security_barrier=true) AS
      SELECT %s::text dataset_version,v.security_id security_id,
        v.security_id raw_security_id,v.trade_date,v.symbol,v.isin,
        COALESCE(r.base_eligible,v.base_eligible) base_eligible,
        v.action_evidence_quality,
        v.instrument_evidence_quality,
        CASE WHEN r.raw_security_id IS NOT NULL THEN (r.base_eligible AND NOT v.instrument_excluded
            AND NOT v.action_quarantined AND NOT v.source_conflict AND NOT v.protected_window)
          ELSE v.development_research_eligible END development_research_eligible,
        CASE WHEN r.raw_security_id IS NOT NULL AND NOT r.base_eligible THEN 'BASE_CAUSAL_UNIVERSE_EXCLUDED'
          WHEN r.raw_security_id IS NOT NULL AND r.base_eligible AND v.data_quality_reason='BASE_CAUSAL_UNIVERSE_EXCLUDED' THEN NULL
          ELSE v.data_quality_reason END data_quality_reason,
        CASE WHEN r.raw_security_id IS NOT NULL THEN (r.base_eligible AND NOT v.instrument_excluded
            AND NOT v.action_quarantined AND NOT v.source_conflict) ELSE v.quality_eligible END quality_eligible,
        v.action_quarantined,v.source_conflict,v.instrument_excluded,v.instrument_type,v.protected_window,
        v.history_start,v.source_artifact_id,v.source_row_number,v.quarantine_severities,v.action_categories,
        v.official_adjustment_required,
        v.low_confidence_action_evidence,
        v.history_observation_count,
        v.avg_turnover126,
        COALESCE(r.turnover_percentile,v.turnover_percentile) turnover_percentile,
        v.source_quality,v.classification,v.excluded_etf,v.excluded_sme,v.identity_conflict,v.base_action_quarantine,v.restored_session
      FROM nse_free_development_v6_universe v
      LEFT JOIN historical_v7_turnover_rank r ON r.trade_date=v.trade_date AND r.raw_security_id=v.security_id
      WHERE v.trade_date<='2023-01-02' AND NOT v.protected_window AND v.security_id<>%s
      UNION ALL
      SELECT h.dataset_version,h.security_id,h.raw_security_id,h.trade_date,h.symbol,h.isin,h.base_eligible,
        h.action_evidence_quality,h.instrument_evidence_quality,h.development_research_eligible,h.data_quality_reason,
        h.quality_eligible,h.action_quarantined,h.source_conflict,h.instrument_excluded,h.instrument_type,
        h.protected_window,h.history_start,h.source_artifact_id,h.source_row_number,h.quarantine_severities,
        h.action_categories,h.official_adjustment_required,h.low_confidence_action_evidence,h.history_observation_count,
        h.avg_turnover126,h.turnover_percentile,h.source_quality,h.classification,h.excluded_etf,h.excluded_sme,
        h.identity_conflict,h.base_action_quarantine,h.restored_session
      FROM historical_v7_eligibility_delta h WHERE h.dataset_version=%s AND NOT h.protected_window""",
      (V7, NEW_ID, V7))
    q.execute("""CREATE VIEW nse_free_development_v7_prices WITH(security_barrier=true) AS
      SELECT CASE WHEN p.security_id=%s AND p.trade_date>=%s THEN %s::uuid ELSE p.security_id END security_id,
        p.security_id raw_security_id,p.trade_date,p.symbol,p.isin,p.series,p.open,p.high,p.low,p.close,p.prev_close,
        p.traded_quantity,p.traded_value,p.total_trades
      FROM nse_free_development_v6_prices p WHERE p.trade_date<='2023-01-02'""", (NEW_ID, EFFECTIVE, OLD_ID))
    q.execute("""CREATE VIEW nse_free_development_v7_factors WITH(security_barrier=true) AS
      SELECT * FROM nse_free_development_v6_factors WHERE ex_date<='2023-01-02'""")
    q.execute("""CREATE VIEW nse_free_development_v7_identity_continuity WITH(security_barrier=true) AS
      SELECT canonical_security_id,pre_identity_id,post_identity_id,old_isin,new_isin,symbol,effective_session,
        linked_canonical_action_id,evidence_status,policy_version,evidence_json,evidence_sha256
      FROM historical_v7_identity_continuity WHERE dataset_version=%s""", (V7,))
    q.execute("""CREATE VIEW nse_free_development_v7_identifier_history WITH(security_barrier=true) AS
      SELECT canonical_security_id,identifier_type,identifier_value,valid_from,valid_to,evidence_status,policy_version
      FROM historical_v7_canonical_identifier_history""")
    q.execute("""CREATE VIEW nse_free_development_v7_manifest WITH(security_barrier=true) AS
      SELECT dataset_version,dataset_tag,fingerprint,manifest_json FROM historical_v7_dataset WHERE dataset_version=%s""", (V7,))
    q.execute("""DO $$ BEGIN IF NOT EXISTS(SELECT 1 FROM pg_roles WHERE rolname='nse_free_dev_v7_reader') THEN
      CREATE ROLE nse_free_dev_v7_reader NOLOGIN NOINHERIT NOBYPASSRLS; END IF; END $$""")
    q.execute("GRANT USAGE ON SCHEMA public TO nse_free_dev_v7_reader")
    q.execute("GRANT SELECT ON nse_free_development_v7_universe,nse_free_development_v7_prices,nse_free_development_v7_factors,nse_free_development_v7_identity_continuity,nse_free_development_v7_identifier_history,nse_free_development_v7_manifest TO nse_free_dev_v7_reader")
    for table in ("historical_v7_dataset", "historical_v7_canonical_security_identity",
                  "historical_v7_identity_continuity", "historical_v7_canonical_identifier_history", "historical_v7_turnover_rank",
                  "historical_v7_eligibility_delta", "security_continuity_policy"):
        q.execute("SELECT has_table_privilege('nse_free_dev_v7_reader',%s,'SELECT')", (table,))
        if q.fetchone()[0]:
            raise ValueError("V7 reader has direct base-table access: " + table)
def freeze_tables(q):
    q.execute("""CREATE FUNCTION historical_v7_no_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
      BEGIN RAISE EXCEPTION 'Frozen V7 identity and dataset are immutable'; END $$""")
    for table in ("historical_v7_dataset", "historical_v7_canonical_security_identity",
                  "historical_v7_identity_continuity", "historical_v7_canonical_identifier_history", "historical_v7_turnover_rank",
                  "historical_v7_eligibility_delta", "security_continuity_policy"):
        q.execute(f"CREATE TRIGGER {table}_v7_frozen BEFORE INSERT OR UPDATE OR DELETE ON {table} FOR EACH ROW EXECUTE FUNCTION historical_v7_no_mutation()")
        q.execute(f"CREATE TRIGGER {table}_v7_frozen_truncate BEFORE TRUNCATE ON {table} FOR EACH STATEMENT EXECUTE FUNCTION historical_v7_no_mutation()")


def verify_existing(q, expected):
    manifest, fingerprint, report, hashes = expected
    q.execute("SELECT fingerprint,manifest_json,report_json FROM historical_v7_dataset WHERE dataset_version=%s", (V7,))
    row = q.fetchone()
    if not row or row[0] != fingerprint or json.loads(row[1]) != manifest or json.loads(row[2]) != report:
        raise ValueError("Persisted V7 manifest/report differs from deterministic result")
    for table, count, hash_value, order in (
        ("historical_v7_eligibility_delta", manifest["row_counts"]["v7_target_eligibility_rows"], hashes["target"], "trade_date,raw_security_id"),
        ("historical_v7_turnover_rank", manifest["row_counts"]["turnover_rank_rows"], hashes["rank"], "trade_date,raw_security_id"),
    ):
        q.execute(f"SELECT count(*) FROM {table}")
        if q.fetchone()[0] != count:
            raise ValueError("Persisted V7 materialization count differs: " + table)
        persisted_hash = query_hash(q, f"SELECT * FROM {table} ORDER BY {order}")
        if persisted_hash != hash_value:
            raise ValueError("Persisted V7 materialization hash differs: " + table)
    q.execute("SELECT count(*) FROM historical_v7_identity_continuity WHERE dataset_version=%s", (V7,))
    if q.fetchone()[0] != 1:
        raise ValueError("Persisted V7 continuity count differs")
    q.execute("SELECT count(*) FROM historical_v7_canonical_identifier_history")
    if q.fetchone()[0] != 2:
        raise ValueError("Persisted V7 effective identifier-history count differs")
    q.execute("SELECT observation_id::text,identifier_value,valid_from::text,valid_to::text FROM historical_v7_canonical_identifier_history ORDER BY valid_from")
    if q.fetchall() != [(i["observation_id"], i["identifier_value"], i["valid_from"], i["valid_to"]) for i in IDENTIFIER_HISTORY]:
        raise ValueError("Persisted V7 effective identifier history differs")
    q.execute("SELECT count(*) FROM nse_free_development_v7_universe WHERE trade_date>'2023-01-02'")
    if q.fetchone()[0] != 0:
        raise ValueError("V7 reader view exposes rows after the accessible development boundary")
    q.execute("SELECT count(*) FROM nse_free_development_v7_prices WHERE trade_date>'2023-01-02'")
    if q.fetchone()[0] != 0:
        raise ValueError("V7 price view exposes rows after the accessible development boundary")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--db-properties", default=str(ROOT / "src/main/resources/application.properties"))
    args = parser.parse_args()
    evidence = json.loads(EVIDENCE_PATH.read_text())
    policy = json.loads(POLICY_PATH.read_text())
    continuity = validate_continuity_evidence(evidence)
    if policy.get("version") != POLICY_VERSION:
        raise ValueError("Continuity policy file version mismatch")
    post_bar = verify_nse_post_bar(evidence)
    if V7_MANIFEST_PATH.exists() or V7_REPORT_PATH.exists():
        if not (V7_MANIFEST_PATH.exists() and V7_REPORT_PATH.exists()):
            raise FileExistsError("Only one frozen V7 artifact exists; refusing overwrite")
    c = connect(args.db_properties)
    try:
        with c:
            with c.cursor() as q:
                q.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ")
                q.execute("SELECT pg_advisory_xact_lock(48150007)")
                v6 = verify_v6(q)
                db_evidence = validate_database_evidence(q, evidence)
                q.execute("SELECT to_regclass('public.historical_v7_dataset')")
                schema_exists = q.fetchone()[0] is not None
                create_staging(q)
                manifest, fingerprint, report, hashes = make_manifest(q, v6, continuity, evidence, policy, post_bar, db_evidence)
                q.execute("SELECT count(*) FROM v7_ranked")
                rank_count = q.fetchone()[0]
                if rank_count != manifest["row_counts"]["turnover_rank_rows"]:
                    raise ValueError("V7 turnover rank count differs from the predeclared manifest projection")
                if schema_exists:
                    verify_existing(q, (manifest, fingerprint, report, hashes))
                    if json.loads(V7_MANIFEST_PATH.read_text()) != manifest or json.loads(V7_REPORT_PATH.read_text()) != report:
                        raise ValueError("V7 manifest/report file differs; refusing overwrite")
                    print(json.dumps({"dataset_version": V7, "fingerprint": fingerprint,
                                      "persisted_additions": 0, "identical_manifest": True,
                                      "identical_counts_and_hashes": True}, sort_keys=True, indent=2))
                    return
                if V7_MANIFEST_PATH.exists() or V7_REPORT_PATH.exists():
                    raise FileExistsError("V7 output artifacts exist without an immutable DB freeze")
                create_tables(q)
                persist_rows(q, evidence, policy)
                create_views_and_guards(q)
                q.execute("INSERT INTO historical_v7_dataset VALUES(%s,'DEVELOPMENT_ONLY',%s,%s,%s)",
                          (V7, fingerprint, canonical(manifest), canonical(report)))
                freeze_tables(q)
                # Confirm exact materialized rows, identity timeline and unchanged raw tables.
                q.execute("SELECT count(*),count(*) FILTER(WHERE base_eligible),count(*) FILTER(WHERE development_research_eligible) FROM historical_v7_eligibility_delta")
                if tuple(map(int, q.fetchone())) != (manifest["row_counts"]["v7_target_eligibility_rows"],
                                                       manifest["row_counts"]["target_v7_base_eligible_rows"],
                                                       manifest["row_counts"]["target_v7_development_eligible_rows"]):
                    raise ValueError("Persisted V7 target eligibility counts differ")
                q.execute("SELECT count(*) FROM nse_free_development_v7_universe WHERE raw_security_id=%s AND security_id=%s", (NEW_ID, OLD_ID))
                if q.fetchone()[0] != 1068:
                    raise ValueError("V7 did not map the complete accessible post-ISIN identity history")
                q.execute("SELECT count(*) FROM nse_free_development_v7_prices WHERE raw_security_id=%s AND security_id=%s", (NEW_ID, OLD_ID))
                if q.fetchone()[0] != 1068:
                    raise ValueError("V7 price view does not preserve the same raw/canonical transition")
                q.execute("""DO $$ BEGIN IF NOT EXISTS(SELECT 1 FROM pg_proc WHERE proname='historical_v7_no_mutation') THEN
                  RAISE EXCEPTION 'V7 immutability guard missing'; END IF; END $$""")
        V7_MANIFEST_PATH.write_text(json.dumps(manifest, sort_keys=True, indent=2) + "\n")
        V7_REPORT_PATH.write_text(json.dumps(report, sort_keys=True, indent=2) + "\n")
        print(json.dumps({"dataset_version": V7, "fingerprint": fingerprint,
                          "materialized_additions": manifest["row_counts"], "attribution": report["attribution"]},
                         sort_keys=True, indent=2))
    finally:
        c.close()


if __name__ == "__main__":
    main()
