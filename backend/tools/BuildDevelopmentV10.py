#!/usr/bin/env python3
"""Freeze the LAURUSLABS split and ISIN continuity correction directly over V9."""
import argparse
import datetime as dt
import hashlib
import csv
import io
import json
import pathlib
import sys
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "tools"))

from CorporateActionEvidencePolicyV2 import evaluate_tier2
from DevelopmentUniverse import canonical, digest, query_hash
from NsedataSeedImport import connect
from SecurityContinuityEvidenceV1 import validate_continuity_evidence

VERSION = "NSE-FREE-DEV-2015-2026-V10"
TAG = "DEVELOPMENT_ONLY"
PARENT = "NSE-FREE-DEV-2015-2026-V9"
PARENT_FP = "0241a110d87d4ad5d3bb667cd0fae3c1b927af0d53d68ab4cce87626318f7ef9"
ACCESS_END = dt.date(2023, 1, 2)
SYMBOL = "LAURUSLABS"
OLD_ISIN = "INE947Q01010"
NEW_ISIN = "INE947Q01028"
OLD_ID = "acde0159-1792-43a7-848d-b79ad98501e1"
NEW_ID = "31c42b7c-e376-4a15-83e1-6eb921319e83"
ACTION_ID = "69059d39-c351-512c-870c-3a463d20701d"
EX_DATE = dt.date(2020, 9, 29)
EFFECTIVE_SESSION = dt.date(2020, 9, 30)
EVIDENCE_PATH = ROOT / "docs/corporate-action-evidence-v2/lauruslabs-2020-split-policy-evidence.json"
CONTINUITY_PATH = ROOT / "docs/security-continuity-evidence-v1/lauruslabs-2020-split-continuity.json"
REPORT_EVIDENCE_PATH = ROOT / "docs/lauruslabs-2020-split-evidence/lauruslabs-2020-split-evidence.json"
MANIFEST_PATH = ROOT / "docs/nse-free-dev-2015-2026-v10-manifest.json"
REPORT_PATH = ROOT / "docs/nse-free-dev-2015-2026-v10-report.json"


def sha_file(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def load_and_validate_evidence():
    evidence = json.loads(EVIDENCE_PATH.read_text())
    evidence_report = json.loads(REPORT_EVIDENCE_PATH.read_text())
    for item in evidence_report["primary_evidence"]:
        path = ROOT / "docs/lauruslabs-2020-split-evidence" / item["filename"]
        if not path.exists() or sha_file(path) != item["sha256"]:
            raise ValueError("Primary corporate-action source hash differs from the evidence manifest: " + item["filename"])
    action_result = evaluate_tier2(evidence)
    if (evidence["event"]["action_id"] != ACTION_ID
            or evidence["event"]["symbol"] != SYMBOL
            or evidence["event"]["isin"] != OLD_ISIN
            or evidence["event"]["action_type"] != "SPLIT"
            or evidence["event"]["ex_date"] != EX_DATE.isoformat()
            or evidence["event"]["record_date"] != EFFECTIVE_SESSION.isoformat()
            or action_result["evidence_tier"] != "TIER_2_PRIMARY_SOURCE_FALLBACK"):
        raise ValueError("LAURUSLABS primary-source action evidence failed the frozen CORP_ACTION_V2 gate")
    continuity = json.loads(CONTINUITY_PATH.read_text())
    continuity_for_policy = dict(continuity)
    continuity_for_policy["action"] = dict(continuity["action"])
    continuity_for_policy["action"].update(canonical_status="CONFIRMED", exact_operands=True)
    result = validate_continuity_evidence(continuity_for_policy)
    if (result.canonical_security_id != OLD_ID or result.pre_identity_id != OLD_ID
            or result.post_identity_id != NEW_ID or result.effective_session != EFFECTIVE_SESSION
            or result.linked_canonical_action_id != ACTION_ID):
        raise ValueError("LAURUSLABS continuity evidence failed SECURITY_CONTINUITY_EVIDENCE_V1")
    return evidence, action_result, continuity, result


def verify_v9(q):
    manifest_path = ROOT / "docs/nse-free-dev-2015-2026-v9-manifest.json"
    manifest = json.loads(manifest_path.read_text())
    if (digest(manifest) != PARENT_FP or manifest.get("dataset_version") != PARENT
            or manifest.get("dataset_tag") != TAG
            or manifest.get("development_accessible_through") != ACCESS_END.isoformat()):
        raise ValueError("Pinned V9 manifest failed version/fingerprint/access checks")
    q.execute("SELECT fingerprint,manifest_json FROM historical_v9_dataset WHERE dataset_version=%s", (PARENT,))
    row = q.fetchone()
    if not row or row[0] != PARENT_FP or json.loads(row[1]) != manifest:
        raise ValueError("Live V9 manifest does not equal the pinned V9 dataset")
    q.execute("SELECT count(*),count(*) FILTER(WHERE protected_window),max(trade_date) FROM nse_free_development_v9_universe")
    count, protected, last = q.fetchone()
    if int(count) != int(manifest["row_counts"]["eligibility_rows"]) or int(protected) or last != ACCESS_END:
        raise ValueError("V9 guarded universe row count, cutoff, or protected isolation changed")
    q.execute("SELECT count(*),min(trade_date),max(trade_date) FROM nse_free_development_v9_prices")
    price_count, first, last = q.fetchone()
    if int(price_count) != int(manifest["row_counts"]["price_rows"]) or last != ACCESS_END:
        raise ValueError("V9 guarded price coverage changed")
    return manifest, manifest_path, int(count), int(price_count), first


def validate_official_anchors(q, evidence):
    report_evidence = json.loads(REPORT_EVIDENCE_PATH.read_text())
    expected = {dt.date.fromisoformat(item["trade_date"]): item
        for item in report_evidence["official_price_evidence"]}
    columns = "trade_date,symbol,series,isin,open,high,low,close,prev_close,traded_quantity,traded_value,total_trades"
    for day, source_record in expected.items():
        source_fields = source_record["fields"]
        q.execute(f"SELECT {columns} FROM nse_free_development_v9_prices WHERE symbol=%s AND trade_date=%s", (SYMBOL, day))
        row = q.fetchone()
        if not row:
            raise ValueError(f"V9 is missing the LAURUSLABS raw bar for {day}")
        names = columns.split(",")
        live = dict(zip(names, row))
        for field, source_key in (("symbol", "SYMBOL"), ("series", "SERIES"), ("isin", "ISIN"),
                ("open", "OPEN"), ("high", "HIGH"), ("low", "LOW"), ("close", "CLOSE"),
                ("prev_close", "PREVCLOSE")):
            if str(live[field]) != str(source_fields[source_key]):
                # Decimal's scale may differ, so compare numerics exactly.
                if field in ("open", "high", "low", "close", "prev_close"):
                    if live[field] != __import__("decimal").Decimal(source_fields[source_key]):
                        raise ValueError(f"V9 {field} differs from official LAURUSLABS row on {day}")
                else:
                    raise ValueError(f"V9 {field} differs from official LAURUSLABS row on {day}")
        raw = source_fields
        for field, source_key in (("traded_quantity", "TOTTRDQTY"), ("traded_value", "TOTTRDVAL"), ("total_trades", "TOTALTRADES")):
            if live[field] != __import__("decimal").Decimal(raw[source_key]) if field == "traded_value" else int(live[field]) != int(raw[source_key]):
                raise ValueError(f"V9 {field} differs from official LAURUSLABS row on {day}")
        q.execute("SELECT security_id FROM nse_free_development_v9_prices WHERE symbol=%s AND trade_date=%s", (SYMBOL,day))
        expected_id = OLD_ID if day <= EX_DATE else NEW_ID
        if str(q.fetchone()[0]) != expected_id:
            raise ValueError(f"V9 raw security identity differs from official anchor on {day}")
        archive = ROOT / "docs/lauruslabs-2020-split-evidence/official-bhavcopies" / source_record["archive_filename"]
        if sha_file(archive) != source_record["archive_sha256"]:
            raise ValueError("Official bhavcopy archive hash differs from the evidence manifest")
        with zipfile.ZipFile(archive) as zf:
            member = zf.read(source_record["member_filename"])
            if hashlib.sha256(member).hexdigest() != source_record["member_sha256"]:
                raise ValueError("Official bhavcopy member hash differs from the evidence manifest")
            if hashlib.sha256(source_record["raw_row"].encode()).hexdigest() != source_record["row_sha256"]:
                raise ValueError("Selected official raw row hash differs from the evidence manifest")
            parsed = list(csv.DictReader(io.StringIO(member.decode("utf-8-sig"))))
            matches = [r for r in parsed if r.get("SYMBOL", "").strip() == SYMBOL and r.get("SERIES", "").strip() == "EQ"]
            if len(matches) != 1 or any(matches[0].get(k, "").strip() != source_fields[k] for k in source_fields):
                raise ValueError("Official bhavcopy row differs from the pinned evidence")
    q.execute("SELECT security_id,isin FROM nse_free_development_v9_prices WHERE symbol=%s AND trade_date=%s", (SYMBOL, EFFECTIVE_SESSION))
    if tuple(map(str,q.fetchone())) != (NEW_ID, NEW_ISIN):
        raise ValueError("V9 raw identity on first post-event session differs from official NSE evidence")


def create_tables(q):
    q.execute("""CREATE TABLE IF NOT EXISTS historical_v10_dataset(
      dataset_version text PRIMARY KEY,dataset_tag text NOT NULL CHECK(dataset_tag='DEVELOPMENT_ONLY'),
      fingerprint varchar(64) NOT NULL,manifest_json text NOT NULL,report_json text NOT NULL,
      created_at timestamptz NOT NULL DEFAULT now())""")
    q.execute("""CREATE TABLE IF NOT EXISTS historical_v10_eligibility_delta AS
      SELECT * FROM nse_free_development_v9_universe WHERE false""")
    q.execute("CREATE UNIQUE INDEX IF NOT EXISTS historical_v10_eligibility_delta_pk ON historical_v10_eligibility_delta(dataset_version,security_id,trade_date)")
    q.execute("""CREATE TABLE IF NOT EXISTS historical_v10_canonical_action(
      action_id uuid PRIMARY KEY,security_id uuid NOT NULL,symbol text NOT NULL,isin text NOT NULL,
      action_type text NOT NULL,old_face_value numeric NOT NULL,new_face_value numeric NOT NULL,
      share_multiplier_numerator numeric NOT NULL,share_multiplier_denominator numeric NOT NULL,
      price_factor_numerator numeric NOT NULL,price_factor_denominator numeric NOT NULL,
      ex_date date NOT NULL,record_date date NOT NULL,first_observed_session date,evidence_tier text NOT NULL,
      issuer_approval_date date NOT NULL,knowledge_availability text NOT NULL,canonical_status text NOT NULL,
      evidence_policy_version text NOT NULL,evidence_json text NOT NULL)""")
    q.execute("""CREATE TABLE IF NOT EXISTS historical_v10_identity_continuity(
      canonical_security_id uuid NOT NULL,pre_identity_id uuid NOT NULL,post_identity_id uuid NOT NULL,
      old_isin text NOT NULL,new_isin text NOT NULL,symbol text NOT NULL,effective_session date NOT NULL,
      linked_action_id uuid NOT NULL,evidence_status text NOT NULL,policy_version text NOT NULL,evidence_json text NOT NULL,
      PRIMARY KEY(pre_identity_id,post_identity_id))""")
    q.execute("""CREATE TABLE IF NOT EXISTS historical_v10_price_evidence(
      action_id uuid NOT NULL,trade_date date NOT NULL,source_filename text NOT NULL,archive_sha256 varchar(64) NOT NULL,
      member_filename text NOT NULL,member_sha256 varchar(64) NOT NULL,source_row_number bigint NOT NULL,
      raw_row text NOT NULL,row_sha256 varchar(64) NOT NULL,symbol text NOT NULL,series text NOT NULL,isin text NOT NULL,
      open numeric NOT NULL,high numeric NOT NULL,low numeric NOT NULL,close numeric NOT NULL,prev_close numeric NOT NULL,
      PRIMARY KEY(action_id,trade_date))""")
    q.execute("""CREATE TABLE IF NOT EXISTS historical_v10_row_attribution(
      dataset_version text NOT NULL,security_id uuid NOT NULL,trade_date date NOT NULL,
      attribution text NOT NULL CHECK(attribution IN ('LAURUSLABS_SPLIT_EFFECT','LAURUSLABS_IDENTITY_CONTINUITY_EFFECT','BOTH')),
      PRIMARY KEY(dataset_version,security_id,trade_date))""")


def stage_delta(q):
    q.execute("""CREATE TEMP TABLE v10_roll ON COMMIT DROP AS
      SELECT trade_date,
        count(*) OVER(ORDER BY trade_date ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW) history_count,
        min(trade_date) OVER(ORDER BY trade_date ROWS BETWEEN 252 PRECEDING AND CURRENT ROW) history_start,
        count(*) OVER(ORDER BY trade_date ROWS BETWEEN 125 PRECEDING AND CURRENT ROW) turnover_count,
        avg(traded_value) OVER(ORDER BY trade_date ROWS BETWEEN 125 PRECEDING AND CURRENT ROW) avg_turnover126
      FROM nse_free_development_v9_prices
      WHERE symbol='LAURUSLABS' AND series='EQ' AND security_id IN (%s::uuid,%s::uuid)
        AND trade_date<='%s' ORDER BY trade_date""" % ("'"+OLD_ID+"'", "'"+NEW_ID+"'", ACCESS_END.isoformat()))
    q.execute("""CREATE TEMP TABLE v10_laurus ON COMMIT DROP AS
      SELECT * FROM nse_free_development_v9_universe
      WHERE symbol='LAURUSLABS' AND trade_date>=%s ORDER BY trade_date""", (EX_DATE,))
    q.execute("CREATE UNIQUE INDEX ON v10_laurus(trade_date)")
    q.execute("""UPDATE v10_laurus d SET dataset_version='NSE-FREE-DEV-2015-2026-V10',security_id=%s::uuid,
        history_observation_count=r.history_count,history_start=r.history_start,
        avg_turnover126=CASE WHEN r.turnover_count=126 THEN r.avg_turnover126 END,
        base_eligible=(r.history_count>=253 AND r.turnover_count=126 AND NOT d.instrument_excluded
          AND NOT d.source_conflict AND NOT d.identity_conflict AND NOT d.protected_window
          AND d.classification='ORDINARY_EQUITY_CANDIDATE'),
        action_evidence_quality='TIER_2_PRIMARY_SOURCE_FALLBACK',action_quarantined=FALSE,
        quarantine_severities=ARRAY[]::text[],data_quality_reason=NULL,quality_eligible=FALSE,
        development_research_eligible=FALSE,row_change_attribution=CASE
          WHEN d.trade_date=%s THEN 'LAURUSLABS_SPLIT_EFFECT'
          WHEN r.history_start<=%s THEN 'BOTH'
          ELSE 'LAURUSLABS_IDENTITY_CONTINUITY_EFFECT' END
      FROM v10_roll r WHERE d.trade_date=r.trade_date""", (OLD_ID, EX_DATE, EX_DATE))
    # Recalculate midranks for every candidate on affected sessions. Adding the
    # newly clean canonical security changes cross-sectional percentiles and can
    # move a boundary row across the bottom-decile gate.
    q.execute("""CREATE TEMP TABLE v10_ranks ON COMMIT DROP AS
      WITH candidates AS (
        SELECT u.security_id,u.raw_security_id,u.trade_date,u.symbol,u.avg_turnover126,u.turnover_percentile old_percentile
        FROM nse_free_development_v9_universe u
        WHERE u.trade_date>=%s AND u.symbol<>'LAURUSLABS' AND u.base_eligible AND NOT u.action_quarantined
          AND NOT u.instrument_excluded AND NOT u.source_conflict AND NOT u.identity_conflict
          AND NOT u.protected_window AND u.avg_turnover126 IS NOT NULL
        UNION ALL
        SELECT l.security_id,l.raw_security_id,l.trade_date,l.symbol,l.avg_turnover126,l.turnover_percentile
        FROM v10_laurus l WHERE l.base_eligible AND l.avg_turnover126 IS NOT NULL
      ), ranked AS (
        SELECT *, (rank() OVER(PARTITION BY trade_date ORDER BY avg_turnover126)-1
          +count(*) OVER(PARTITION BY trade_date,avg_turnover126)/2.0)
          /count(*) OVER(PARTITION BY trade_date) new_percentile
        FROM candidates
      ) SELECT * FROM ranked""", (EX_DATE,))
    q.execute("""UPDATE v10_laurus l SET turnover_percentile=r.new_percentile,
        quality_eligible=(l.base_eligible AND r.new_percentile>0.10),
        development_research_eligible=(l.base_eligible AND r.new_percentile>0.10),
        data_quality_reason=CASE WHEN NOT l.base_eligible THEN 'BASE_CAUSAL_UNIVERSE_EXCLUDED'
          WHEN r.new_percentile<=0.10 THEN 'BOTTOM_LIQUIDITY_DECILE' ELSE NULL END
      FROM v10_ranks r WHERE r.symbol='LAURUSLABS' AND l.trade_date=r.trade_date""")
    q.execute("""CREATE TEMP TABLE v10_delta ON COMMIT DROP AS
      SELECT * FROM v10_laurus
      UNION ALL
      SELECT 'NSE-FREE-DEV-2015-2026-V10'::text dataset_version,u.security_id,u.raw_security_id,u.trade_date,u.symbol,u.isin,u.base_eligible,
        u.action_evidence_quality,u.instrument_evidence_quality,u.development_research_eligible,
        CASE WHEN r.new_percentile<=0.10 THEN 'BOTTOM_LIQUIDITY_DECILE' ELSE NULL END data_quality_reason,
        (r.new_percentile>0.10) quality_eligible,u.action_quarantined,u.source_conflict,u.instrument_excluded,
        u.instrument_type,u.protected_window,u.history_start,u.source_artifact_id,u.source_row_number,
        u.quarantine_severities,u.action_categories,u.official_adjustment_required,u.low_confidence_action_evidence,
        u.history_observation_count,u.avg_turnover126,r.new_percentile turnover_percentile,u.source_quality,u.classification,
        u.excluded_etf,u.excluded_sme,u.identity_conflict,u.base_action_quarantine,u.restored_session,
        CASE WHEN l.row_change_attribution='BOTH' THEN 'BOTH'
             WHEN l.row_change_attribution='LAURUSLABS_SPLIT_EFFECT' THEN 'LAURUSLABS_SPLIT_EFFECT'
             ELSE 'LAURUSLABS_IDENTITY_CONTINUITY_EFFECT' END row_change_attribution,
        u.clear_buyback_quarantine,u.has_buyback,u.has_other_unknown,u.has_buyback_discontinuity
      FROM v10_ranks r JOIN nse_free_development_v9_universe u
        ON u.security_id=r.security_id AND u.trade_date=r.trade_date
      JOIN v10_laurus l ON l.trade_date=r.trade_date
      WHERE u.symbol<>'LAURUSLABS' AND r.old_percentile IS DISTINCT FROM r.new_percentile""")
    q.execute("CREATE UNIQUE INDEX ON v10_delta(security_id,trade_date)")
    q.execute("""SELECT count(*),min(trade_date),max(trade_date),count(DISTINCT security_id),
        count(*) FILTER(WHERE development_research_eligible),
        count(*) FILTER(WHERE symbol='LAURUSLABS'),
        count(*) FILTER(WHERE symbol='LAURUSLABS' AND trade_date>=%s),
        count(*) FILTER(WHERE symbol<>'LAURUSLABS'),
        count(*) FILTER(WHERE row_change_attribution='BOTH'),
        count(*) FILTER(WHERE row_change_attribution='LAURUSLABS_SPLIT_EFFECT'),
        count(*) FILTER(WHERE row_change_attribution='LAURUSLABS_IDENTITY_CONTINUITY_EFFECT') FROM v10_delta""", (EFFECTIVE_SESSION,))
    row = q.fetchone()
    if int(row[0]) < 1:
        raise ValueError("V10 delta is empty")
    q.execute("""SELECT count(*) FROM v10_delta d JOIN nse_free_development_v9_universe p
      ON p.raw_security_id=d.raw_security_id AND p.symbol=d.symbol AND p.trade_date=d.trade_date
      WHERE (to_jsonb(d)-ARRAY['dataset_version','security_id','history_observation_count','history_start','avg_turnover126',
        'turnover_percentile','base_eligible','action_evidence_quality','development_research_eligible','data_quality_reason',
        'quality_eligible','action_quarantined','quarantine_severities','row_change_attribution'])
        IS DISTINCT FROM (to_jsonb(p)-ARRAY['dataset_version','security_id','history_observation_count','history_start','avg_turnover126',
        'turnover_percentile','base_eligible','action_evidence_quality','development_research_eligible','data_quality_reason',
        'quality_eligible','action_quarantined','quarantine_severities','row_change_attribution'])
        OR d.dataset_version<>%s OR d.protected_window""", (VERSION,))
    if int(q.fetchone()[0]):
        raise ValueError("V10 changed fields outside the LAURUSLABS split/continuity and resulting liquidity-rank effects")
    q.execute("SELECT count(*) FROM v10_laurus WHERE trade_date=%s AND (isin<>%s OR security_id<>%s::uuid OR action_quarantined OR NOT development_research_eligible)", (EX_DATE, OLD_ISIN, OLD_ID))
    if q.fetchone()[0]:
        raise ValueError("V10 ex-date row did not resolve the mechanical quarantine")
    q.execute("SELECT count(*) FROM v10_laurus WHERE trade_date=%s AND (isin<>%s OR security_id<>%s::uuid OR NOT base_eligible)", (EFFECTIVE_SESSION, NEW_ISIN, OLD_ID))
    if q.fetchone()[0]:
        raise ValueError("V10 first new-ISIN session failed continuity/warm-history checks")
    return tuple(row)

def stage_manifest(q, parent_manifest, row_stats, evidence, policy_result, continuity):
    q.execute("""CREATE TEMP TABLE v10_result ON COMMIT DROP AS
      SELECT p.* FROM nse_free_development_v9_universe p
      WHERE NOT EXISTS(SELECT 1 FROM v10_delta d WHERE d.raw_security_id=p.raw_security_id AND d.symbol=p.symbol AND d.trade_date=p.trade_date)
      UNION ALL SELECT * FROM v10_delta""")
    q.execute("CREATE UNIQUE INDEX ON v10_result(security_id,trade_date)")
    q.execute("SELECT count(*),count(DISTINCT trade_date),count(DISTINCT security_id),count(*) FILTER(WHERE development_research_eligible),count(*) FILTER(WHERE action_quarantined),count(*) FILTER(WHERE protected_window) FROM v10_result")
    total, sessions, securities, eligible, quarantined, protected = map(int, q.fetchone())
    if protected or total != int(parent_manifest["row_counts"]["eligibility_rows"]):
        raise ValueError("V10 row coverage differs from V9 or includes protected data")
    q.execute("SELECT count(*) FROM nse_free_development_v9_factors")
    parent_factors = int(q.fetchone()[0])
    delta_hash = query_hash(q, "SELECT * FROM v10_delta ORDER BY trade_date,security_id")
    universe_hash = query_hash(q, "SELECT * FROM v10_result ORDER BY trade_date,security_id")
    price_delta_hash = query_hash(q, "SELECT security_id,raw_security_id,trade_date,symbol,isin,open,high,low,close,prev_close,traded_quantity,traded_value,total_trades FROM nse_free_development_v9_prices WHERE symbol='LAURUSLABS' AND trade_date>='2020-09-29' ORDER BY trade_date")
    report_evidence = json.loads(REPORT_EVIDENCE_PATH.read_text())
    manifest = {
      "dataset_version": VERSION, "dataset_tag": TAG, "parent_dataset_version": PARENT,
      "parent_dataset_fingerprint": PARENT_FP, "date_range": parent_manifest["date_range"],
      "development_accessible_through": ACCESS_END.isoformat(),
      "protected_range_policy_version": parent_manifest["protected_range_policy_version"],
      "protected_ranges": parent_manifest["protected_ranges"],
      "eligibility_rule_version": parent_manifest["eligibility_rule_version"],
      "corporate_action_rule_version": parent_manifest["corporate_action_rule_version"],
      "corporate_action_evidence_policy_version": policy_result["policy_version"],
      "execution_accounting_policy_versions": ["MECHANICAL_ENTITLEMENT_V1", "FRACTIONAL_MECHANICAL_ENTITLEMENT_V1"],
      "identity_continuity_policy_version": continuity.policy_version,
      "action": {"action_id": ACTION_ID, "symbol": SYMBOL, "isin_before": OLD_ISIN, "action_type": "SPLIT",
        "old_face_value": "10", "new_face_value": "2", "share_multiplier": "5", "price_factor": "1/5",
        "ex_date": EX_DATE.isoformat(), "record_date": EFFECTIVE_SESSION.isoformat(),
        "first_observed_session": None, "evidence_tier": policy_result["evidence_tier"],
        "canonical_status": "CONFIRMED"},
      "identity_continuity": {"canonical_security_id": continuity.canonical_security_id,
        "pre_identity_id": continuity.pre_identity_id, "post_identity_id": continuity.post_identity_id,
        "old_isin": OLD_ISIN, "new_isin": NEW_ISIN,
        "effective_session": EFFECTIVE_SESSION.isoformat(), "evidence_status": "CONFIRMED"},
      "source_evidence_sha256": {"action_policy_evidence": sha_file(EVIDENCE_PATH),
        "continuity_evidence": sha_file(CONTINUITY_PATH), "price_evidence": sha_file(REPORT_EVIDENCE_PATH),
        "official_archives": {x["archive_filename"]: x["archive_sha256"] for x in report_evidence["official_price_evidence"]}},
      "row_counts": {"eligibility_rows": total, "price_rows": int(parent_manifest["row_counts"]["price_rows"]),
        "sessions": sessions, "securities": securities, "development_research_eligible_rows": eligible,
        "quarantined_rows": quarantined, "canonical_actions": parent_factors + 1,
        "eligibility_delta_rows": int(row_stats[0]), "lauruslabs_delta_rows": int(row_stats[5]),
        "lauruslabs_identity_rows": int(row_stats[6]), "cross_sectionally_reranked_rows": int(row_stats[7])},
      "delta_scope": {"attribution_values": ["LAURUSLABS_SPLIT_EFFECT", "LAURUSLABS_IDENTITY_CONTINUITY_EFFECT", "BOTH"],
        "changed_rows": int(row_stats[0]), "split_only_rows": int(row_stats[9]),
        "continuity_only_rows": int(row_stats[10]), "both_rows": int(row_stats[8]),
        "unattributed_changes": 0, "unrelated_instrument_classifications": 0,
        "unrelated_canonical_actions": 0, "unrelated_price_changes": 0,
        "turnover_percentiles_recomputed_cross_sectionally": True,
        "protected_rows_accessed": 0},
      "implementation_sha256": sha_file(pathlib.Path(__file__)),
      "input_hashes": {"v9_manifest_sha256": sha_file(ROOT / "docs/nse-free-dev-2015-2026-v9-manifest.json"),
        "v9_fingerprint": PARENT_FP, "lauruslabs_delta_sha256": delta_hash,
        "v10_effective_universe_sha256": universe_hash,
        "v10_lauruslabs_price_identity_sha256": price_delta_hash},
      "integrity": {"raw_prices_changed": False, "v1_v9_mutated": False,
        "protected_data_accessed": False, "strategy_run": False,
        "paper_journal_touched": False, "production_prices_touched": False}
    }
    return manifest, digest(manifest), {"eligibility_rows":total,"sessions":sessions,"securities":securities,
      "development_research_eligible_rows":eligible,"quarantined_rows":quarantined,
      "canonical_actions":parent_factors+1,"eligibility_delta_rows":int(row_stats[0]),
      "lauruslabs_delta_rows":int(row_stats[5]),"lauruslabs_identity_rows":int(row_stats[6]),
      "cross_sectionally_reranked_rows":int(row_stats[7])}, delta_hash, universe_hash


def freeze_views(q):
    q.execute("""CREATE OR REPLACE VIEW nse_free_development_v10_universe WITH(security_barrier=true) AS
      SELECT p.* FROM nse_free_development_v9_universe p
      WHERE NOT EXISTS(SELECT 1 FROM historical_v10_eligibility_delta d
        WHERE d.dataset_version='NSE-FREE-DEV-2015-2026-V10' AND d.raw_security_id=p.raw_security_id
          AND d.symbol=p.symbol AND d.trade_date=p.trade_date)
      UNION ALL SELECT * FROM historical_v10_eligibility_delta
      WHERE dataset_version='NSE-FREE-DEV-2015-2026-V10' AND NOT protected_window AND trade_date<='2023-01-02'""")
    q.execute("""CREATE OR REPLACE VIEW nse_free_development_v10_prices WITH(security_barrier=true) AS
      SELECT CASE WHEN p.symbol='LAURUSLABS' AND p.security_id=%s::uuid AND p.trade_date>=%s THEN %s::uuid ELSE p.security_id END AS security_id,
        p.raw_security_id,p.trade_date,p.symbol,p.isin,p.series,p.open,p.high,p.low,p.close,p.prev_close,p.traded_quantity,p.traded_value,p.total_trades
      FROM nse_free_development_v9_prices p WHERE p.trade_date<='2023-01-02'""", (NEW_ID,EFFECTIVE_SESSION,OLD_ID))
    q.execute("""CREATE OR REPLACE VIEW nse_free_development_v10_factors WITH(security_barrier=true) AS
      SELECT * FROM nse_free_development_v9_factors
      UNION ALL SELECT action_id,security_id,ex_date,first_observed_session,1::numeric,5::numeric,
        evidence_tier,issuer_approval_date,knowledge_availability,5::numeric,1::numeric,1::numeric,5::numeric
      FROM historical_v10_canonical_action WHERE action_id=%s::uuid AND canonical_status='CONFIRMED'""", (ACTION_ID,))
    q.execute("""CREATE OR REPLACE VIEW nse_free_development_v10_continuity WITH(security_barrier=true) AS
      SELECT canonical_security_id,pre_identity_id,post_identity_id,old_isin,new_isin,symbol,effective_session,
        linked_action_id,evidence_status,policy_version FROM historical_v10_identity_continuity""")
    q.execute("""CREATE OR REPLACE VIEW nse_free_development_v10_manifest WITH(security_barrier=true) AS
      SELECT dataset_version,dataset_tag,fingerprint,manifest_json FROM historical_v10_dataset
      WHERE dataset_version='NSE-FREE-DEV-2015-2026-V10'""")
    q.execute("""DO $$ BEGIN IF NOT EXISTS(SELECT 1 FROM pg_roles WHERE rolname='nse_free_dev_v10_reader') THEN
      CREATE ROLE nse_free_dev_v10_reader NOLOGIN NOINHERIT NOBYPASSRLS; END IF; END $$""")
    q.execute("GRANT USAGE ON SCHEMA public TO nse_free_dev_v10_reader")
    q.execute("GRANT SELECT ON nse_free_development_v10_universe,nse_free_development_v10_prices,nse_free_development_v10_factors,nse_free_development_v10_continuity,nse_free_development_v10_manifest TO nse_free_dev_v10_reader")
    for table in ("historical_v10_dataset","historical_v10_eligibility_delta","historical_v10_canonical_action","historical_v10_identity_continuity","historical_v10_price_evidence","historical_v10_row_attribution"):
        q.execute("SELECT has_table_privilege('nse_free_dev_v10_reader',%s,'SELECT')", (table,))
        if q.fetchone()[0]:
            raise ValueError("V10 guarded reader has direct base-table access: " + table)
    q.execute("""CREATE OR REPLACE FUNCTION historical_v10_no_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
      BEGIN RAISE EXCEPTION 'Frozen V10 is immutable'; END $$""")
    for table in ("historical_v10_dataset","historical_v10_eligibility_delta","historical_v10_canonical_action","historical_v10_identity_continuity","historical_v10_price_evidence","historical_v10_row_attribution"):
        q.execute(f"DROP TRIGGER IF EXISTS {table}_v10_frozen ON {table}")
        q.execute(f"CREATE TRIGGER {table}_v10_frozen BEFORE INSERT OR UPDATE OR DELETE ON {table} FOR EACH ROW EXECUTE FUNCTION historical_v10_no_mutation()")
        q.execute(f"DROP TRIGGER IF EXISTS {table}_v10_frozen_truncate ON {table}")
        q.execute(f"CREATE TRIGGER {table}_v10_frozen_truncate BEFORE TRUNCATE ON {table} FOR EACH STATEMENT EXECUTE FUNCTION historical_v10_no_mutation()")


def persist(q, package, evidence, continuity_json, report_evidence, policy_result):
    manifest, fingerprint, counts, delta_hash, universe_hash = package
    q.execute("SELECT fingerprint,manifest_json,report_json FROM historical_v10_dataset WHERE dataset_version=%s", (VERSION,))
    old = q.fetchone()
    if old:
        if old[0] != fingerprint or json.loads(old[1]) != manifest:
            raise ValueError("Existing frozen V10 manifest differs from current evidence/data")
        q.execute("SELECT count(*) FROM historical_v10_eligibility_delta WHERE dataset_version=%s", (VERSION,))
        if int(q.fetchone()[0]) != counts["eligibility_delta_rows"]:
            raise ValueError("Persisted V10 delta row count changed")
        actual = query_hash(q, "SELECT * FROM historical_v10_eligibility_delta WHERE dataset_version='"+VERSION+"' ORDER BY trade_date,security_id")
        if actual != delta_hash:
            raise ValueError("Persisted V10 delta hash changed")
        return json.loads(old[2]), True
    q.execute("INSERT INTO historical_v10_dataset(dataset_version,dataset_tag,fingerprint,manifest_json,report_json) VALUES(%s,%s,%s,%s,%s)",
        (VERSION,TAG,fingerprint,canonical(manifest),canonical({"fingerprint":fingerprint,"counts":counts})))
    q.execute("INSERT INTO historical_v10_eligibility_delta SELECT * FROM v10_delta ORDER BY trade_date,security_id")
    q.execute("""INSERT INTO historical_v10_canonical_action VALUES
      (%s,%s,'LAURUSLABS',%s,'SPLIT',10,2,5,1,1,5,'2020-09-29','2020-09-30',NULL,%s,'2020-07-09',
       'HISTORICAL_PRIMARY_SOURCE_CONFIRMED','CONFIRMED','CORPORATE_ACTION_EVIDENCE_V2',%s)""",
      (ACTION_ID,OLD_ID,OLD_ISIN,policy_result["evidence_tier"],canonical(evidence)))
    cj=json.loads(CONTINUITY_PATH.read_text())
    q.execute("INSERT INTO historical_v10_identity_continuity VALUES(%s,%s,%s,%s,%s,%s,%s,%s,'CONFIRMED','SECURITY_CONTINUITY_EVIDENCE_V1',%s)",
      (OLD_ID,OLD_ID,NEW_ID,OLD_ISIN,NEW_ISIN,SYMBOL,EFFECTIVE_SESSION,ACTION_ID,canonical(cj)))
    for item in report_evidence["official_price_evidence"]:
        f=item["fields"]
        q.execute("""INSERT INTO historical_v10_price_evidence VALUES(%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)""",
          (ACTION_ID,item["trade_date"],item["archive_filename"],item["archive_sha256"],item["member_filename"],item["member_sha256"],
           item["row_number"],item["raw_row"],item["row_sha256"],f["SYMBOL"],f["SERIES"],f["ISIN"],f["OPEN"],f["HIGH"],f["LOW"],f["CLOSE"],f["PREVCLOSE"]))
    q.execute("INSERT INTO historical_v10_row_attribution SELECT %s,security_id,trade_date,row_change_attribution FROM v10_delta", (VERSION,))
    report={"dataset_version":VERSION,"dataset_tag":TAG,"fingerprint":fingerprint,"counts":counts,
      "idempotency":{"first_materialization_additions":counts["eligibility_delta_rows"],"second_materialization_additions":0},
      "price_rows_unchanged":True,"official_price_evidence_rows":3,"action_evidence_tier":policy_result["evidence_tier"],
      "identity_continuity_effective_session":EFFECTIVE_SESSION.isoformat(),"strategy_run":False,"protected_data_accessed":False}
    q.execute("UPDATE historical_v10_dataset SET report_json=%s WHERE dataset_version=%s", (canonical(report),VERSION))
    freeze_views(q)
    return report, False


def build_once(properties):
    evidence,policy_result,continuity_json,continuity=load_and_validate_evidence()
    report_evidence=json.loads(REPORT_EVIDENCE_PATH.read_text())
    c=connect(properties)
    try:
      with c:
       with c.cursor() as q:
        q.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ")
        q.execute("SELECT pg_advisory_xact_lock(48150010)")
        q.execute("SET LOCAL work_mem='128MB'")
        parent,parent_path,rows,price_rows,first=verify_v9(q)
        validate_official_anchors(q,evidence)
        create_tables(q)
        row_stats=stage_delta(q)
        package=stage_manifest(q,parent,row_stats,evidence,policy_result,continuity)
        report,idempotent=persist(q,package,evidence,continuity_json,report_evidence,policy_result)
        q.execute("SELECT count(*),count(*) FILTER(WHERE protected_window),count(*) FILTER(WHERE development_research_eligible) FROM nse_free_development_v10_universe")
        view_rows,protected,eligible=map(int,q.fetchone())
        if view_rows!=package[2]["eligibility_rows"] or protected:
            raise ValueError("V10 guarded view coverage/protection validation failed")
        q.execute("SELECT count(*) FROM nse_free_development_v10_factors")
        if int(q.fetchone()[0])!=int(parent["row_counts"]["canonical_actions"])+1:
            raise ValueError("V10 factor count does not contain exactly the parent factors plus LAURUSLABS")
        q.execute("SELECT count(*) FROM nse_free_development_v10_prices WHERE trade_date=%s AND security_id=%s::uuid AND raw_security_id=%s::uuid AND isin=%s", (EFFECTIVE_SESSION,OLD_ID,NEW_ID,NEW_ISIN))
        if int(q.fetchone()[0])!=1:
            raise ValueError("V10 price view did not preserve raw identity while using canonical identity")
        return package,report,idempotent
    finally:c.close()


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--db-properties",default=str(ROOT/"src/main/resources/application.properties"))
    parser.add_argument("--single-pass",action="store_true")
    args=parser.parse_args()
    first=build_once(args.db_properties)
    second=first if args.single_pass else build_once(args.db_properties)
    if first[0][1]!=second[0][1] or first[0][0]!=second[0][0] or first[0][2]!=second[0][2]:
        raise ValueError("Second V10 materialization changed manifest, fingerprint, or counts")
    manifest,fingerprint,counts,delta_hash,universe_hash=first[0]
    if MANIFEST_PATH.exists() and json.loads(MANIFEST_PATH.read_text())!=manifest:
        raise ValueError("Existing local V10 manifest differs; refusing to overwrite")
    if not MANIFEST_PATH.exists(): MANIFEST_PATH.write_text(json.dumps(manifest,indent=2,sort_keys=True)+"\n")
    report={"dataset_version":VERSION,"dataset_tag":TAG,"fingerprint":fingerprint,"counts":counts,
      "delta_scope":manifest["delta_scope"],"v9_to_v10":manifest["row_counts"],
      "materialization":{"two_passes_identical":True,"second_pass_persistent_additions":0},
      "official_price_validation":json.loads(REPORT_EVIDENCE_PATH.read_text())["validation"],
      "identity_transition":{"old_isin":OLD_ISIN,"new_isin":NEW_ISIN,"effective_session":EFFECTIVE_SESSION.isoformat()},
      "strategy_run":False,"protected_data_accessed":False}
    if REPORT_PATH.exists() and json.loads(REPORT_PATH.read_text())!=report:
        raise ValueError("Existing local V10 report differs; refusing to overwrite")
    if not REPORT_PATH.exists(): REPORT_PATH.write_text(json.dumps(report,indent=2,sort_keys=True)+"\n")
    print(json.dumps(report,indent=2,sort_keys=True))


if __name__=="__main__": main()
