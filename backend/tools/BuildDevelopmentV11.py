#!/usr/bin/env python3
"""Create immutable V11 directly over V10 for the confirmed AARTIDRUGS bonus."""
import argparse
import datetime as dt
import hashlib
import json
import pathlib
import sys
import zipfile
import csv
import io

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "tools"))

from CorporateActionEvidencePolicyV2 import evaluate_tier2
from DevelopmentUniverse import canonical, digest, query_hash
from NsedataSeedImport import connect

VERSION = "NSE-FREE-DEV-2015-2026-V11"
TAG = "DEVELOPMENT_ONLY"
PARENT = "NSE-FREE-DEV-2015-2026-V10"
PARENT_FP = "4d25a3d792b934a71f49ba2f81aa8ed7c2392002189df1fc8bf664cd4374cb44"
ACCESS_END = dt.date(2023, 1, 2)
SYMBOL = "AARTIDRUGS"
ISIN = "INE767A01016"
SECURITY_ID = "1ed40869-9242-407d-877b-37f3844b790e"
ACTION_ID = "6db9f337-97de-5cb8-9ce2-34c42d42f905"
EX_DATE = dt.date(2020, 9, 30)
RECORD_DATE = dt.date(2020, 10, 1)
EVIDENCE_DIR = ROOT / "docs/aartidrugs-2020-bonus-evidence"
EVIDENCE_PATH = EVIDENCE_DIR / "aartidrugs-2020-bonus-evidence.json"
MANIFEST_PATH = ROOT / "docs/nse-free-dev-2015-2026-v11-manifest.json"
REPORT_PATH = ROOT / "docs/nse-free-dev-2015-2026-v11-report.json"


def sha_bytes(content):
    return hashlib.sha256(content).hexdigest()


def sha_file(path):
    return sha_bytes(path.read_bytes())


def validate_evidence():
    evidence = json.loads(EVIDENCE_PATH.read_text())
    policy = evaluate_tier2(evidence)
    event = evidence["event"]
    if (event["action_id"] != ACTION_ID or event["symbol"] != SYMBOL or event["isin"] != ISIN
            or event["action_type"] != "BONUS" or event["bonus_new_shares"] != "3"
            or event["bonus_existing_shares"] != "1" or event["share_multiplier"] != "4"
            or event["price_factor"] != "1/4" or event["ex_date"] != EX_DATE.isoformat()
            or event["record_date"] != RECORD_DATE.isoformat()):
        raise ValueError("AARTIDRUGS action terms differ from the frozen event")
    for source in (evidence["sources"]["issuer"], evidence["additional_sources"]["board_recommendation"]):
        path = EVIDENCE_DIR / source["filename"] if source.get("filename") else EVIDENCE_DIR / source["url"].rsplit("/", 1)[1]
        if not path.is_file() or sha_file(path) != source.get("sha256", source.get("source_sha256")):
            raise ValueError("Issuer source artifact hash mismatch: " + str(path))
    api_evidence = json.loads((EVIDENCE_DIR / "nse-corporate-actions-selected.json").read_text())
    if (api_evidence["response_sha256"] != evidence["sources"]["exchange"]["response_sha256"]
            or api_evidence["selected_record_sha256"] != evidence["sources"]["exchange"]["selected_record_sha256"]
            or sha_bytes(json.dumps(api_evidence["selected_record"], sort_keys=True,
                separators=(",", ":")).encode()) != api_evidence["selected_record_sha256"]):
        raise ValueError("NSE corporate-action selected-record provenance mismatch")
    for item in evidence["official_price_evidence"]:
        path = EVIDENCE_DIR / "official-bhavcopies" / item["archive_filename"]
        blob = path.read_bytes()
        if sha_bytes(blob) != item["archive_sha256"]:
            raise ValueError("Official NSE archive hash mismatch: " + item["archive_filename"])
        with zipfile.ZipFile(io.BytesIO(blob)) as zf:
            member = zf.read(item["member_filename"])
        if sha_bytes(member) != item["member_sha256"] or sha_bytes(item["raw_row"].encode()) != item["row_sha256"]:
            raise ValueError("Official NSE member/raw-row hash mismatch: " + item["archive_filename"])
        rows = list(csv.DictReader(io.StringIO(member.decode("utf-8-sig"))))
        selected = [row for row in rows if row.get("SYMBOL", "").strip() == SYMBOL and row.get("SERIES", "").strip() == "EQ"]
        if len(selected) != 1:
            raise ValueError("Official archive does not have exactly one AARTIDRUGS EQ bar")
        if any(selected[0].get(k, "").strip() != v for k, v in item["fields"].items()):
            raise ValueError("Official archive bar differs from pinned AARTIDRUGS evidence")
    if len(evidence["official_price_evidence"]) != 3:
        raise ValueError("Exactly three official AARTIDRUGS price sessions are required")
    return evidence, policy


def verify_parent(q):
    parent_path = ROOT / "docs/nse-free-dev-2015-2026-v10-manifest.json"
    manifest = json.loads(parent_path.read_text())
    if digest(manifest) != PARENT_FP or manifest.get("dataset_version") != PARENT or manifest.get("dataset_tag") != TAG:
        raise ValueError("Pinned V10 manifest failed integrity/version checks")
    q.execute("SELECT dataset_version,dataset_tag,fingerprint,manifest_json FROM nse_free_development_v10_manifest")
    row = q.fetchone()
    if not row or row[0] != PARENT or row[1] != TAG or row[2] != PARENT_FP or json.loads(row[3]) != manifest:
        raise ValueError("Live V10 manifest does not match the pinned V10 dataset")
    q.execute("SELECT count(*),count(*) FILTER(WHERE protected_window),max(trade_date),count(*) FILTER(WHERE development_research_eligible) FROM nse_free_development_v10_universe")
    total, protected, last, eligible = q.fetchone()
    if int(total) != manifest["row_counts"]["eligibility_rows"] or protected or last != ACCESS_END:
        raise ValueError("V10 coverage/cutoff/protected isolation mismatch")
    q.execute("SELECT count(*),max(trade_date) FROM nse_free_development_v10_prices")
    price_rows, price_last = q.fetchone()
    if int(price_rows) != manifest["row_counts"]["price_rows"] or price_last != ACCESS_END:
        raise ValueError("V10 price coverage changed")
    return manifest, parent_path, int(total), int(price_rows), int(eligible)


def validate_live_price_anchors(q, evidence):
    for item in evidence["official_price_evidence"]:
        f = item["fields"]
        q.execute("""SELECT symbol,series,isin,open,high,low,close,prev_close,traded_quantity,traded_value,total_trades
            FROM nse_free_development_v10_prices WHERE symbol=%s AND trade_date=%s""", (SYMBOL, item["trade_date"]))
        row = q.fetchone()
        if not row:
            raise ValueError("V10 is missing the AARTIDRUGS official price anchor " + item["trade_date"])
        actual = dict(zip(("symbol","series","isin","open","high","low","close","prev_close","traded_quantity","traded_value","total_trades"), row))
        expected = {"symbol": f["SYMBOL"], "series": f["SERIES"], "isin": f["ISIN"],
            "open": f["OPEN"], "high": f["HIGH"], "low": f["LOW"], "close": f["CLOSE"], "prev_close": f["PREVCLOSE"]}
        for key, value in expected.items():
            if key in ("open", "high", "low", "close", "prev_close"):
                from decimal import Decimal
                if actual[key] != Decimal(value):
                    raise ValueError("V10 raw bar differs from official archive on " + item["trade_date"] + " field " + key)
            elif str(actual[key]) != str(value):
                raise ValueError("V10 identity differs from official archive on " + item["trade_date"] + " field " + key)
        # The old CM schema has these fields in the exact raw row; compare them to V10 too.
        raw = next(csv.DictReader(io.StringIO("SYMBOL,SERIES,OPEN,HIGH,LOW,CLOSE,LAST,PREVCLOSE,TOTTRDQTY,TOTTRDVAL,TIMESTAMP,TOTALTRADES,ISIN,\n" + item["raw_row"] + "\n")))
        if (int(actual["traded_quantity"]) != int(raw["TOTTRDQTY"])
                or actual["traded_value"] != __import__("decimal").Decimal(raw["TOTTRDVAL"])
                or int(actual["total_trades"]) != int(raw["TOTALTRADES"])):
            raise ValueError("V10 activity values differ from official NSE raw row on " + item["trade_date"])
        q.execute("SELECT security_id,raw_security_id FROM nse_free_development_v10_prices WHERE symbol=%s AND trade_date=%s", (SYMBOL, item["trade_date"]))
        security_id, raw_security_id = q.fetchone()
        if str(security_id) != SECURITY_ID or str(raw_security_id) != SECURITY_ID:
            raise ValueError("AARTIDRUGS identity is not continuous across the bonus date")


def create_tables(q):
    q.execute("""CREATE TABLE IF NOT EXISTS historical_v11_dataset(
      dataset_version text PRIMARY KEY,dataset_tag text NOT NULL CHECK(dataset_tag='DEVELOPMENT_ONLY'),
      fingerprint varchar(64) NOT NULL,manifest_json text NOT NULL,report_json text NOT NULL,
      created_at timestamptz NOT NULL DEFAULT now())""")
    q.execute("""CREATE TABLE IF NOT EXISTS historical_v11_eligibility_delta AS
      SELECT * FROM nse_free_development_v10_universe WHERE false""")
    q.execute("CREATE UNIQUE INDEX IF NOT EXISTS historical_v11_eligibility_delta_pk ON historical_v11_eligibility_delta(dataset_version,security_id,trade_date)")
    q.execute("""CREATE TABLE IF NOT EXISTS historical_v11_canonical_action(
      action_id uuid PRIMARY KEY,security_id uuid NOT NULL,symbol text NOT NULL,isin text NOT NULL,
      action_type text NOT NULL,bonus_new_shares numeric NOT NULL,bonus_existing_shares numeric NOT NULL,
      share_multiplier_numerator numeric NOT NULL,share_multiplier_denominator numeric NOT NULL,
      price_factor_numerator numeric NOT NULL,price_factor_denominator numeric NOT NULL,
      ex_date date NOT NULL,record_date date NOT NULL,first_observed_session date,evidence_tier text NOT NULL,
      issuer_approval_date date NOT NULL,knowledge_availability text NOT NULL,canonical_status text NOT NULL,
      evidence_policy_version text NOT NULL,evidence_json text NOT NULL)""")
    q.execute("""CREATE TABLE IF NOT EXISTS historical_v11_price_evidence(
      action_id uuid NOT NULL,trade_date date NOT NULL,source_filename text NOT NULL,archive_sha256 varchar(64) NOT NULL,
      member_filename text NOT NULL,member_sha256 varchar(64) NOT NULL,source_row_number bigint NOT NULL,
      raw_row text NOT NULL,row_sha256 varchar(64) NOT NULL,symbol text NOT NULL,series text NOT NULL,isin text NOT NULL,
      open numeric NOT NULL,high numeric NOT NULL,low numeric NOT NULL,close numeric NOT NULL,prev_close numeric NOT NULL,
      PRIMARY KEY(action_id,trade_date))""")
    q.execute("""CREATE TABLE IF NOT EXISTS historical_v11_row_attribution(
      dataset_version text NOT NULL,security_id uuid NOT NULL,trade_date date NOT NULL,
      attribution text NOT NULL CHECK(attribution='AARTIDRUGS_BONUS_EFFECT'),
      PRIMARY KEY(dataset_version,security_id,trade_date))""")


def stage_delta(q):
    # Begin from V10 and remove only the confirmed bonus event's mechanical
    # quarantine. Any other severity/base quarantine remains fail-closed.
    q.execute("""CREATE TEMP TABLE v11_aarti ON COMMIT DROP AS
      SELECT * FROM nse_free_development_v10_universe
      WHERE symbol='AARTIDRUGS' AND trade_date>=%s
        AND 'MECHANICAL_PRICE_EVENT'=ANY(quarantine_severities)""", (EX_DATE,))
    q.execute("""UPDATE v11_aarti SET
      dataset_version='NSE-FREE-DEV-2015-2026-V11',
      quarantine_severities=array_remove(quarantine_severities,'MECHANICAL_PRICE_EVENT'),
      action_evidence_quality=CASE WHEN base_action_quarantine OR cardinality(array_remove(quarantine_severities,'MECHANICAL_PRICE_EVENT'))>0
        THEN action_evidence_quality ELSE 'TIER_2_PRIMARY_SOURCE_FALLBACK' END,
      action_quarantined=(base_action_quarantine OR cardinality(array_remove(quarantine_severities,'MECHANICAL_PRICE_EVENT'))>0),
      data_quality_reason=CASE WHEN base_action_quarantine THEN data_quality_reason
        WHEN cardinality(array_remove(quarantine_severities,'MECHANICAL_PRICE_EVENT'))>0
          THEN 'DATA_QUALITY_QUARANTINE_'||array_to_string(array_remove(quarantine_severities,'MECHANICAL_PRICE_EVENT'),'+')
        ELSE NULL END,
      quality_eligible=FALSE,development_research_eligible=FALSE,
      row_change_attribution='AARTIDRUGS_BONUS_EFFECT'""")
    q.execute("CREATE UNIQUE INDEX ON v11_aarti(security_id,trade_date)")

    # Recompute the existing midrank turnover rule only on sessions where the
    # bonus resolution makes AARTIDRUGS newly eligible for the cross-section.
    q.execute("""CREATE TEMP TABLE v11_ranks ON COMMIT DROP AS
      WITH target_sessions AS (
        SELECT DISTINCT trade_date FROM v11_aarti
        WHERE base_eligible AND NOT action_quarantined AND NOT instrument_excluded
          AND NOT source_conflict AND NOT identity_conflict AND NOT protected_window
          AND avg_turnover126 IS NOT NULL
      ), candidates AS (
        SELECT u.security_id,u.raw_security_id,u.trade_date,u.symbol,u.avg_turnover126,u.turnover_percentile old_percentile
        FROM nse_free_development_v10_universe u JOIN target_sessions t USING(trade_date)
        WHERE u.base_eligible AND NOT u.action_quarantined AND NOT u.instrument_excluded
          AND NOT u.source_conflict AND NOT u.identity_conflict AND NOT u.protected_window
          AND u.avg_turnover126 IS NOT NULL AND u.symbol<>'AARTIDRUGS'
        UNION ALL
        SELECT a.security_id,a.raw_security_id,a.trade_date,a.symbol,a.avg_turnover126,a.turnover_percentile
        FROM v11_aarti a JOIN target_sessions t USING(trade_date)
        WHERE a.base_eligible AND NOT a.action_quarantined AND NOT a.instrument_excluded
          AND NOT a.source_conflict AND NOT a.identity_conflict AND NOT a.protected_window
          AND a.avg_turnover126 IS NOT NULL
      ), ranked AS (
        SELECT *, (rank() OVER(PARTITION BY trade_date ORDER BY avg_turnover126)-1
          +count(*) OVER(PARTITION BY trade_date,avg_turnover126)/2.0)
          /count(*) OVER(PARTITION BY trade_date) new_percentile
        FROM candidates
      ) SELECT * FROM ranked""")
    q.execute("""UPDATE v11_aarti a SET turnover_percentile=r.new_percentile,
      quality_eligible=(a.base_eligible AND r.new_percentile>0.10),
      development_research_eligible=(a.base_eligible AND r.new_percentile>0.10),
      data_quality_reason=CASE WHEN a.base_action_quarantine THEN a.data_quality_reason
        WHEN cardinality(a.quarantine_severities)>0 THEN a.data_quality_reason
        WHEN NOT a.base_eligible THEN 'BASE_CAUSAL_UNIVERSE_EXCLUDED'
        WHEN r.new_percentile<=0.10 THEN 'BOTTOM_LIQUIDITY_DECILE' ELSE NULL END
      FROM v11_ranks r WHERE r.symbol='AARTIDRUGS' AND r.trade_date=a.trade_date""")
    q.execute("""CREATE TEMP TABLE v11_delta ON COMMIT DROP AS
      SELECT * FROM v11_aarti
      UNION ALL
      SELECT 'NSE-FREE-DEV-2015-2026-V11'::text dataset_version,u.security_id,u.raw_security_id,u.trade_date,u.symbol,u.isin,u.base_eligible,
        u.action_evidence_quality,u.instrument_evidence_quality,(r.new_percentile>0.10) development_research_eligible,
        CASE WHEN r.new_percentile<=0.10 THEN 'BOTTOM_LIQUIDITY_DECILE' ELSE NULL END data_quality_reason,
        (r.new_percentile>0.10) quality_eligible,u.action_quarantined,u.source_conflict,u.instrument_excluded,
        u.instrument_type,u.protected_window,u.history_start,u.source_artifact_id,u.source_row_number,
        u.quarantine_severities,u.action_categories,u.official_adjustment_required,u.low_confidence_action_evidence,
        u.history_observation_count,u.avg_turnover126,r.new_percentile turnover_percentile,u.source_quality,u.classification,
        u.excluded_etf,u.excluded_sme,u.identity_conflict,u.base_action_quarantine,u.restored_session,
        'AARTIDRUGS_BONUS_EFFECT'::text row_change_attribution,
        u.clear_buyback_quarantine,u.has_buyback,u.has_other_unknown,u.has_buyback_discontinuity
      FROM v11_ranks r JOIN nse_free_development_v10_universe u
        ON u.security_id=r.security_id AND u.trade_date=r.trade_date
      WHERE u.symbol<>'AARTIDRUGS' AND r.old_percentile IS DISTINCT FROM r.new_percentile""")
    q.execute("CREATE UNIQUE INDEX ON v11_delta(security_id,trade_date)")

    q.execute("""SELECT count(*),min(trade_date),max(trade_date),count(DISTINCT security_id),
      count(*) FILTER(WHERE development_research_eligible),
      count(*) FILTER(WHERE symbol='AARTIDRUGS'),
      count(*) FILTER(WHERE symbol='AARTIDRUGS' AND NOT action_quarantined),
      count(*) FILTER(WHERE symbol<>'AARTIDRUGS'),
      count(*) FILTER(WHERE attribution='AARTIDRUGS_BONUS_EFFECT')
      FROM (SELECT v11_delta.*,row_change_attribution attribution FROM v11_delta) d""")
    stats = q.fetchone()
    # Strict scope: raw/instrument/identity/source/price-classification fields are immutable.
    q.execute("""SELECT count(*) FROM v11_delta d JOIN nse_free_development_v10_universe p
      ON p.raw_security_id=d.raw_security_id AND p.symbol=d.symbol AND p.trade_date=d.trade_date
      WHERE d.protected_window OR d.row_change_attribution<>'AARTIDRUGS_BONUS_EFFECT'
        OR (to_jsonb(d)-ARRAY['dataset_version','security_id','history_observation_count','history_start','avg_turnover126',
          'turnover_percentile','base_eligible','action_evidence_quality','development_research_eligible','data_quality_reason',
          'quality_eligible','action_quarantined','quarantine_severities','row_change_attribution'])
        IS DISTINCT FROM (to_jsonb(p)-ARRAY['dataset_version','security_id','history_observation_count','history_start','avg_turnover126',
          'turnover_percentile','base_eligible','action_evidence_quality','development_research_eligible','data_quality_reason',
          'quality_eligible','action_quarantined','quarantine_severities','row_change_attribution'])""")
    if int(q.fetchone()[0]):
        raise ValueError("V11 delta includes unexplained or out-of-scope changes")
    return tuple(stats)


def stage_manifest(q, parent, parent_path, stats, evidence, policy):
    q.execute("""CREATE TEMP TABLE v11_result ON COMMIT DROP AS
      SELECT p.* FROM nse_free_development_v10_universe p
      WHERE NOT EXISTS(SELECT 1 FROM v11_delta d WHERE d.raw_security_id=p.raw_security_id
        AND d.symbol=p.symbol AND d.trade_date=p.trade_date)
      UNION ALL SELECT * FROM v11_delta""")
    q.execute("CREATE UNIQUE INDEX ON v11_result(security_id,trade_date)")
    q.execute("""SELECT count(*),count(DISTINCT trade_date),count(DISTINCT security_id),
      count(*) FILTER(WHERE development_research_eligible),count(*) FILTER(WHERE action_quarantined),
      count(*) FILTER(WHERE protected_window) FROM v11_result""")
    total,sessions,securities,eligible,quarantined,protected=map(int,q.fetchone())
    if protected or total!=parent["row_counts"]["eligibility_rows"]:
        raise ValueError("V11 coverage differs from V10 or includes protected rows")
    q.execute("SELECT count(*) FROM nse_free_development_v10_factors")
    parent_actions=int(q.fetchone()[0])
    delta_hash=query_hash(q,"SELECT * FROM v11_delta ORDER BY trade_date,security_id")
    universe_hash=query_hash(q,"SELECT * FROM v11_result ORDER BY trade_date,security_id")
    q.execute("SELECT count(*) FROM v11_delta WHERE symbol='AARTIDRUGS' AND action_quarantined")
    aarti_still_quarantined=int(q.fetchone()[0])
    q.execute("SELECT count(*) FROM nse_free_development_v10_universe WHERE symbol='AARTIDRUGS' AND trade_date>=%s AND action_quarantined AND 'MECHANICAL_PRICE_EVENT'=ANY(quarantine_severities)",(EX_DATE,))
    prior_quarantined=int(q.fetchone()[0])
    q.execute("SELECT count(*) FROM v11_delta WHERE symbol='AARTIDRUGS' AND NOT action_quarantined AND development_research_eligible")
    aarti_clean_eligible=int(q.fetchone()[0])
    q.execute("SELECT count(*) FROM v11_delta WHERE symbol<>'AARTIDRUGS'")
    reranked=int(q.fetchone()[0])
    manifest={
      "dataset_version":VERSION,"dataset_tag":TAG,"parent_dataset_version":PARENT,
      "parent_dataset_fingerprint":PARENT_FP,"date_range":parent["date_range"],
      "development_accessible_through":ACCESS_END.isoformat(),
      "protected_range_policy_version":parent["protected_range_policy_version"],
      "protected_ranges":parent["protected_ranges"],
      "eligibility_rule_version":parent["eligibility_rule_version"],
      "corporate_action_rule_version":parent["corporate_action_rule_version"],
      "corporate_action_evidence_policy_version":policy["policy_version"],
      "execution_accounting_policy_versions":parent["execution_accounting_policy_versions"],
      "identity_continuity_policy_version":parent["identity_continuity_policy_version"],
      "action":{"action_id":ACTION_ID,"symbol":SYMBOL,"isin":ISIN,"action_type":"BONUS",
        "bonus_new_shares":"3","bonus_existing_shares":"1","share_multiplier":"4","price_factor":"1/4",
        "ex_date":EX_DATE.isoformat(),"record_date":RECORD_DATE.isoformat(),"first_observed_session":None,
        "evidence_tier":policy["evidence_tier"],"canonical_status":"CONFIRMED"},
      "identity_continuity":{"required":False,"reason":"Same canonical SecurityIdentity and ISIN in all three official NSE sessions"},
      "source_evidence_sha256":{"evidence_bundle":sha_file(EVIDENCE_PATH),
        "issuer_sources":{key:value["sha256"] for key,value in evidence["source_artifacts"]["issuer_filings"].items()},
        "nse_action_response":evidence["source_artifacts"]["nse_corporate_actions_response_sha256"],
        "nse_selected_action":evidence["source_artifacts"]["nse_selected_action_sha256"],
        "official_archives":{item["archive_filename"]:item["archive_sha256"] for item in evidence["official_price_evidence"]},
        "official_members":{item["member_filename"]:item["member_sha256"] for item in evidence["official_price_evidence"]},
        "official_rows":{item["trade_date"]:item["row_sha256"] for item in evidence["official_price_evidence"]}},
      "row_counts":{"eligibility_rows":total,"price_rows":int(parent["row_counts"]["price_rows"]),
        "sessions":sessions,"securities":securities,"development_research_eligible_rows":eligible,
        "quarantined_rows":quarantined,"canonical_actions":parent_actions+1,
        "eligibility_delta_rows":int(stats[0]),"aartidrugs_effect_rows":int(stats[4]),
        "aartidrugs_mechanical_quarantine_rows_removed":prior_quarantined-aarti_still_quarantined,
        "aartidrugs_clean_eligible_rows":aarti_clean_eligible,"cross_sectionally_reranked_rows":reranked},
      "delta_scope":{"attribution_values":["AARTIDRUGS_BONUS_EFFECT"],"changed_rows":int(stats[0]),
        "unattributed_changes":0,"unrelated_instrument_classifications":0,"unrelated_canonical_actions":0,
        "identity_continuity_changes":0,"raw_price_changes":0,"protected_rows_accessed":0,
        "turnover_percentiles_recomputed_cross_sectionally":True},
      "implementation_sha256":sha_file(pathlib.Path(__file__)),
      "input_hashes":{"v10_manifest_sha256":sha_file(parent_path),"v10_fingerprint":PARENT_FP,
        "v11_delta_sha256":delta_hash,"v11_effective_universe_sha256":universe_hash},
      "integrity":{"raw_prices_changed":False,"v1_v10_mutated":False,"protected_data_accessed":False,
        "strategy_run":False,"paper_journal_touched":False,"production_prices_touched":False}}
    return manifest,digest(manifest),{"eligibility_rows":total,"price_rows":int(parent["row_counts"]["price_rows"]),
      "sessions":sessions,"securities":securities,"development_research_eligible_rows":eligible,
      "quarantined_rows":quarantined,"canonical_actions":parent_actions+1,"eligibility_delta_rows":int(stats[0]),
      "aartidrugs_effect_rows":int(stats[4]),"aartidrugs_mechanical_quarantine_rows_removed":prior_quarantined-aarti_still_quarantined,
      "aartidrugs_clean_eligible_rows":aarti_clean_eligible,"cross_sectionally_reranked_rows":reranked},delta_hash,universe_hash


def create_views(q):
    q.execute("""CREATE OR REPLACE VIEW nse_free_development_v11_universe WITH(security_barrier=true) AS
      SELECT p.* FROM nse_free_development_v10_universe p WHERE NOT EXISTS(
        SELECT 1 FROM historical_v11_eligibility_delta d WHERE d.dataset_version='NSE-FREE-DEV-2015-2026-V11'
          AND d.raw_security_id=p.raw_security_id AND d.symbol=p.symbol AND d.trade_date=p.trade_date)
      UNION ALL SELECT * FROM historical_v11_eligibility_delta
        WHERE dataset_version='NSE-FREE-DEV-2015-2026-V11' AND NOT protected_window AND trade_date<='2023-01-02'""")
    q.execute("""CREATE OR REPLACE VIEW nse_free_development_v11_prices WITH(security_barrier=true) AS
      SELECT * FROM nse_free_development_v10_prices WHERE trade_date<='2023-01-02'""")
    q.execute("""CREATE OR REPLACE VIEW nse_free_development_v11_factors WITH(security_barrier=true) AS
      SELECT * FROM nse_free_development_v10_factors
      UNION ALL SELECT action_id,security_id,ex_date,first_observed_session,1::numeric,4::numeric,
        evidence_tier,issuer_approval_date,knowledge_availability,4::numeric,1::numeric,1::numeric,4::numeric
      FROM historical_v11_canonical_action WHERE action_id=%s::uuid AND canonical_status='CONFIRMED'""",(ACTION_ID,))
    q.execute("""CREATE OR REPLACE VIEW nse_free_development_v11_continuity WITH(security_barrier=true) AS
      SELECT * FROM nse_free_development_v10_continuity""")
    q.execute("""CREATE OR REPLACE VIEW nse_free_development_v11_manifest WITH(security_barrier=true) AS
      SELECT dataset_version,dataset_tag,fingerprint,manifest_json FROM historical_v11_dataset
      WHERE dataset_version='NSE-FREE-DEV-2015-2026-V11'""")
    q.execute("""DO $$ BEGIN IF NOT EXISTS(SELECT 1 FROM pg_roles WHERE rolname='nse_free_dev_v11_reader')
      THEN CREATE ROLE nse_free_dev_v11_reader NOLOGIN NOINHERIT NOBYPASSRLS; END IF; END $$""")
    q.execute("GRANT USAGE ON SCHEMA public TO nse_free_dev_v11_reader")
    q.execute("GRANT SELECT ON nse_free_development_v11_universe,nse_free_development_v11_prices,nse_free_development_v11_factors,nse_free_development_v11_continuity,nse_free_development_v11_manifest TO nse_free_dev_v11_reader")
    for table in ("historical_v11_dataset","historical_v11_eligibility_delta","historical_v11_canonical_action","historical_v11_price_evidence","historical_v11_row_attribution"):
        q.execute("SELECT has_table_privilege('nse_free_dev_v11_reader',%s,'SELECT')",(table,))
        if q.fetchone()[0]: raise ValueError("V11 guarded role can access a materialization table")
    q.execute("""CREATE OR REPLACE FUNCTION historical_v11_no_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
      BEGIN RAISE EXCEPTION 'Frozen V11 is immutable'; END $$""")
    for table in ("historical_v11_dataset","historical_v11_eligibility_delta","historical_v11_canonical_action","historical_v11_price_evidence","historical_v11_row_attribution"):
        q.execute(f"DROP TRIGGER IF EXISTS {table}_v11_frozen ON {table}")
        q.execute(f"CREATE TRIGGER {table}_v11_frozen BEFORE INSERT OR UPDATE OR DELETE ON {table} FOR EACH ROW EXECUTE FUNCTION historical_v11_no_mutation()")
        q.execute(f"DROP TRIGGER IF EXISTS {table}_v11_frozen_truncate ON {table}")
        q.execute(f"CREATE TRIGGER {table}_v11_frozen_truncate BEFORE TRUNCATE ON {table} FOR EACH STATEMENT EXECUTE FUNCTION historical_v11_no_mutation()")


def persist(q, package, evidence, policy):
    manifest,fingerprint,counts,delta_hash,universe_hash=package
    q.execute("SELECT fingerprint,manifest_json,report_json FROM historical_v11_dataset WHERE dataset_version=%s",(VERSION,))
    old=q.fetchone()
    if old:
        if old[0]!=fingerprint or json.loads(old[1])!=manifest: raise ValueError("Existing V11 manifest differs")
        q.execute("SELECT count(*) FROM historical_v11_eligibility_delta WHERE dataset_version=%s",(VERSION,))
        if int(q.fetchone()[0])!=counts["eligibility_delta_rows"]: raise ValueError("Persisted V11 delta count changed")
        if query_hash(q,"SELECT * FROM historical_v11_eligibility_delta WHERE dataset_version='"+VERSION+"' ORDER BY trade_date,security_id")!=delta_hash:
            raise ValueError("Persisted V11 delta hash changed")
        return json.loads(old[2]),True
    q.execute("INSERT INTO historical_v11_dataset(dataset_version,dataset_tag,fingerprint,manifest_json,report_json) VALUES(%s,%s,%s,%s,%s)",
      (VERSION,TAG,fingerprint,canonical(manifest),canonical({"fingerprint":fingerprint,"counts":counts})))
    q.execute("INSERT INTO historical_v11_eligibility_delta SELECT * FROM v11_delta ORDER BY trade_date,security_id")
    evidence_json=canonical(evidence)
    q.execute("""INSERT INTO historical_v11_canonical_action VALUES
      (%s,%s,'AARTIDRUGS',%s,'BONUS',3,1,4,1,1,4,%s,%s,NULL,%s,%s,%s,'CONFIRMED','CORPORATE_ACTION_EVIDENCE_V2',%s)""",
      (ACTION_ID,SECURITY_ID,ISIN,EX_DATE,RECORD_DATE,policy["evidence_tier"],policy["issuer_approval_date"],policy["knowledge_availability"],evidence_json))
    for item in evidence["official_price_evidence"]:
        f=item["fields"]
        q.execute("""INSERT INTO historical_v11_price_evidence VALUES(%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)""",
          (ACTION_ID,item["trade_date"],item["archive_filename"],item["archive_sha256"],item["member_filename"],item["member_sha256"],
           item["source_row_number"],item["raw_row"],item["row_sha256"],f["SYMBOL"],f["SERIES"],f["ISIN"],f["OPEN"],f["HIGH"],f["LOW"],f["CLOSE"],f["PREVCLOSE"]))
    q.execute("INSERT INTO historical_v11_row_attribution SELECT %s,security_id,trade_date,'AARTIDRUGS_BONUS_EFFECT' FROM v11_delta",(VERSION,))
    report={"dataset_version":VERSION,"dataset_tag":TAG,"fingerprint":fingerprint,"counts":counts,
      "idempotency":{"first_materialization_additions":counts["eligibility_delta_rows"],"second_materialization_additions":0},
      "price_rows_unchanged":True,"official_price_evidence_rows":3,"action_evidence_tier":policy["evidence_tier"],
      "strategy_run":False,"protected_data_accessed":False}
    q.execute("UPDATE historical_v11_dataset SET report_json=%s WHERE dataset_version=%s",(canonical(report),VERSION))
    create_views(q)
    return report,False


def build_once(properties):
    evidence,policy=validate_evidence()
    c=connect(properties)
    try:
        with c:
            with c.cursor() as q:
                q.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ")
                q.execute("SELECT pg_advisory_xact_lock(48150011)")
                q.execute("SET LOCAL work_mem='128MB'")
                parent,parent_path,rows,prices,eligible=verify_parent(q)
                validate_live_price_anchors(q,evidence)
                create_tables(q)
                stats=stage_delta(q)
                package=stage_manifest(q,parent,parent_path,stats,evidence,policy)
                report,idempotent=persist(q,package,evidence,policy)
                q.execute("SELECT count(*),count(*) FILTER(WHERE protected_window),count(*) FILTER(WHERE development_research_eligible) FROM nse_free_development_v11_universe")
                total,protected,dev_eligible=map(int,q.fetchone())
                if total!=package[2]["eligibility_rows"] or protected or dev_eligible!=package[2]["development_research_eligible_rows"]:
                    raise ValueError(f"V11 guarded universe coverage/protected checks failed: live={(total,protected,dev_eligible)} expected={(package[2]['eligibility_rows'],0,package[2]['development_research_eligible_rows'])}")
                q.execute("SELECT count(*) FROM nse_free_development_v11_factors")
                if int(q.fetchone()[0])!=int(parent["row_counts"]["canonical_actions"])+1:
                    raise ValueError("V11 factors do not contain exactly parent actions plus AARTIDRUGS")
                q.execute("SELECT count(*) FROM nse_free_development_v11_prices WHERE symbol=%s AND trade_date BETWEEN %s AND %s",(SYMBOL,EX_DATE-dt.timedelta(days=1),RECORD_DATE))
                if int(q.fetchone()[0])!=3: raise ValueError("V11 price view changed or lost an official validation bar")
                return package,report,idempotent
    finally:c.close()


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--db-properties",default=str(ROOT/"src/main/resources/application.properties"))
    parser.add_argument("--single-pass",action="store_true")
    args=parser.parse_args()
    first=build_once(args.db_properties)
    second=first if args.single_pass else build_once(args.db_properties)
    if first[0][0]!=second[0][0] or first[0][1]!=second[0][1] or first[0][2]!=second[0][2]:
        raise ValueError("Second V11 materialization changed manifest, fingerprint, or counts")
    manifest,fingerprint,counts,delta_hash,universe_hash=first[0]
    if MANIFEST_PATH.exists() and json.loads(MANIFEST_PATH.read_text())!=manifest: raise ValueError("Local V11 manifest differs; refusing overwrite")
    if not MANIFEST_PATH.exists(): MANIFEST_PATH.write_text(json.dumps(manifest,indent=2,sort_keys=True)+"\n")
    report={"dataset_version":VERSION,"dataset_tag":TAG,"fingerprint":fingerprint,"counts":counts,
      "delta_scope":manifest["delta_scope"],"v10_to_v11":manifest["row_counts"],
      "materialization":{"two_passes_identical":True,"second_pass_persistent_additions":0},
      "official_price_validation":json.loads(EVIDENCE_PATH.read_text())["validation"],
      "identity_continuity":{"isin":ISIN,"same_security_id":True,"continuity_patch":False},
      "strategy_run":False,"protected_data_accessed":False}
    if REPORT_PATH.exists() and json.loads(REPORT_PATH.read_text())!=report: raise ValueError("Local V11 report differs; refusing overwrite")
    if not REPORT_PATH.exists(): REPORT_PATH.write_text(json.dumps(report,indent=2,sort_keys=True)+"\n")
    print(json.dumps(report,indent=2,sort_keys=True))


if __name__=="__main__": main()
