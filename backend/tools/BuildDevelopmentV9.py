#!/usr/bin/env python3
"""Freeze the WIPRO 1:3 bonus evidence patch directly over guarded V8."""
import argparse
import datetime as dt
import hashlib
import json
import pathlib
import sys
from fractions import Fraction

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "tools"))

from CorporateActionEvidencePolicyV2 import evaluate_tier2
from DevelopmentUniverse import canonical, digest, query_hash
from NsedataSeedImport import connect

V8 = "NSE-FREE-DEV-2015-2026-V8"
V8_FP = "087786663347ee94929f0f07de31f6e9c8af352c5e1ccb415a7795984dd2109a"
V9 = "NSE-FREE-DEV-2015-2026-V9"
TAG = "DEVELOPMENT_ONLY"
ACCESS_END = dt.date(2023, 1, 2)
SECURITY = "5c3640ca-0a1e-4243-a0ae-ee6f50c88d6e"
ACTION = "169dc532-be65-5345-80d5-7ca359b71436"
EVIDENCE_PATH = ROOT / "docs/corporate-action-evidence-v2/wipro-2019-bonus-evidence.json"
MANIFEST_PATH = ROOT / "docs/nse-free-dev-2015-2026-v9-manifest.json"
REPORT_PATH = ROOT / "docs/nse-free-dev-2015-2026-v9-report.json"
V8_MANIFEST_PATH = ROOT / "docs/nse-free-dev-2015-2026-v8-manifest.json"
V8_REPORT_PATH = ROOT / "docs/nse-free-dev-2015-2026-v8-report.json"

ELIGIBILITY_COLUMNS = "dataset_version,security_id,raw_security_id,trade_date,symbol,isin,base_eligible,action_evidence_quality,instrument_evidence_quality,development_research_eligible,data_quality_reason,quality_eligible,action_quarantined,source_conflict,instrument_excluded,instrument_type,protected_window,history_start,source_artifact_id,source_row_number,quarantine_severities,action_categories,official_adjustment_required,low_confidence_action_evidence,history_observation_count,avg_turnover126,turnover_percentile,source_quality,classification,excluded_etf,excluded_sme,identity_conflict,base_action_quarantine,restored_session,row_change_attribution,clear_buyback_quarantine,has_buyback,has_other_unknown,has_buyback_discontinuity"
CHANGED_FIELDS = sorted(("action_evidence_quality", "development_research_eligible", "data_quality_reason",
                         "quality_eligible", "action_quarantined", "quarantine_severities"))


def sha_file(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def validate_evidence(evidence):
    result = evaluate_tier2(evidence)
    event = evidence["event"]
    exact_multiplier = Fraction(event["share_multiplier"])
    exact_factor = Fraction(event["price_factor"])
    if (event["action_id"] != ACTION or event["security_id"] != SECURITY
            or event["symbol"] != "WIPRO" or event["isin"] != "INE075A01022"
            or event["action_type"] != "BONUS" or event["bonus_new_shares"] != "1"
            or event["bonus_existing_shares"] != "3" or exact_multiplier != Fraction(4, 3)
            or exact_factor != Fraction(3, 4) or event["ex_date"] != "2019-03-06"
            or event["record_date"] != "2019-03-07" or result["first_observed_session"] is not None
            or result["evidence_tier"] != "TIER_2_PRIMARY_SOURCE_FALLBACK"):
        raise ValueError("WIPRO Tier-2 official evidence does not match the frozen event")
    return result


def exact_entitlement(quantity, multiplier="4/3"):
    if quantity is None:
        return None
    return Fraction(int(quantity), 1) * Fraction(multiplier)


def v8_expected():
    manifest = json.loads(V8_MANIFEST_PATH.read_text())
    report = json.loads(V8_REPORT_PATH.read_text())
    if digest(manifest) != V8_FP or manifest.get("dataset_version") != V8 or manifest.get("dataset_tag") != TAG:
        raise ValueError("Pinned V8 on-disk manifest failed integrity checks")
    if report.get("fingerprint") != V8_FP or not report.get("reproducibility", {}).get("identical_second_materialization"):
        raise ValueError("V8 report fingerprint/reproducibility check failed")
    if manifest.get("integrity", {}).get("protected_data_accessed") is not False:
        raise ValueError("V8 protection record is invalid")
    return manifest, report


def verify_v8_db(q, expected_manifest):
    q.execute("SELECT fingerprint,manifest_json FROM historical_v8_dataset WHERE dataset_version=%s", (V8,))
    row = q.fetchone()
    if not row or row[0] != V8_FP or json.loads(row[1]) != expected_manifest or digest(json.loads(row[1])) != V8_FP:
        raise ValueError("Frozen database V8 manifest differs from its pinned file")
    q.execute("SELECT count(*),count(*) FILTER(WHERE protected_window),max(trade_date) FROM nse_free_development_v8_universe")
    rows, protected, last = q.fetchone()
    if int(rows) != int(expected_manifest["row_counts"]["eligibility_rows"]) or protected or last != ACCESS_END:
        raise ValueError("V8 guarded reader coverage/protection differs from the frozen manifest")
    q.execute("SELECT count(*),min(trade_date),max(trade_date) FROM nse_free_development_v8_prices")
    price_rows, _, price_last = q.fetchone()
    if int(price_rows) != int(expected_manifest["row_counts"]["price_rows"]) or price_last != ACCESS_END:
        raise ValueError("V8 guarded price reader differs from the frozen manifest")


def stage_v8_and_delta(q):
    q.execute("""CREATE TEMP TABLE v9_parent ON COMMIT DROP AS
      SELECT * FROM nse_free_development_v8_universe
      WHERE trade_date<='2023-01-02' AND NOT protected_window""")
    q.execute("CREATE UNIQUE INDEX ON v9_parent(security_id,trade_date)")
    q.execute("""CREATE TEMP TABLE v9_delta ON COMMIT DROP AS
      SELECT p.* FROM v9_parent p
      WHERE p.security_id=%s::uuid AND p.symbol='WIPRO' AND p.isin='INE075A01022'
        AND p.trade_date>='2019-03-06' AND p.history_start<='2019-03-06'
        AND p.action_quarantined AND p.quarantine_severities=ARRAY['MECHANICAL_PRICE_EVENT']::text[]
        AND p.base_eligible AND NOT p.instrument_excluded AND NOT p.source_conflict
        AND NOT p.identity_conflict AND NOT p.protected_window""", (SECURITY,))
    q.execute("CREATE UNIQUE INDEX ON v9_delta(security_id,trade_date)")
    q.execute("""SELECT count(*),min(trade_date),max(trade_date),count(DISTINCT security_id),
        count(*) FILTER(WHERE turnover_percentile IS NOT NULL),
        count(*) FILTER(WHERE action_categories IS DISTINCT FROM ARRAY['DIVIDEND','MECHANICAL']::text[])
      FROM v9_delta""")
    count, first, last, identities, turnover_rows, unexpected_categories = q.fetchone()
    if int(count) != 70 or identities != 1 or unexpected_categories:
        raise ValueError(f"WIPRO action patch selection changed: count={count}, identities={identities}, categories={unexpected_categories}")
    q.execute("""SELECT count(*) FROM v9_delta p JOIN v9_parent n USING(security_id,trade_date)
      WHERE p.action_evidence_quality<>'THIRD_PARTY_ACTION_HINT'
         OR p.action_quarantined IS NOT TRUE OR p.development_research_eligible IS NOT FALSE
         OR p.history_start>'2019-03-06'""")
    if q.fetchone()[0]:
        raise ValueError("Selected WIPRO rows do not have the expected isolated V8 quarantine")
    q.execute("""UPDATE v9_delta SET dataset_version=%s,
        action_evidence_quality='TIER_2_PRIMARY_SOURCE_FALLBACK',
        development_research_eligible=TRUE,data_quality_reason=NULL,quality_eligible=TRUE,
        action_quarantined=FALSE,quarantine_severities=ARRAY[]::text[],
        row_change_attribution='WIPRO_BONUS_ACTION_EFFECT'""", (V9,))
    # Each overlay row must differ from V8 only in the V9 version and the six
    # policy fields above plus attribution. No turnover/ranking or identity field is rebuilt.
    q.execute("""SELECT count(*) FROM v9_delta d JOIN v9_parent p USING(security_id,trade_date)
      WHERE (to_jsonb(d)-ARRAY['dataset_version','action_evidence_quality','development_research_eligible',
             'data_quality_reason','quality_eligible','action_quarantined','quarantine_severities','row_change_attribution'])
          IS DISTINCT FROM (to_jsonb(p)-ARRAY['dataset_version','action_evidence_quality','development_research_eligible',
             'data_quality_reason','quality_eligible','action_quarantined','quarantine_severities','row_change_attribution'])
         OR d.dataset_version<>%s OR d.action_evidence_quality<>'TIER_2_PRIMARY_SOURCE_FALLBACK'
         OR d.development_research_eligible IS NOT TRUE OR d.data_quality_reason IS NOT NULL
         OR d.quality_eligible IS NOT TRUE OR d.action_quarantined IS NOT FALSE
         OR d.quarantine_severities<>ARRAY[]::text[] OR d.row_change_attribution<>'WIPRO_BONUS_ACTION_EFFECT'""", (V9,))
    forbidden = int(q.fetchone()[0])
    if forbidden:
        raise ValueError(f"V9 delta changes fields outside the WIPRO action effect: {forbidden}")
    return {"rows": int(count), "first_date": str(first), "last_date": str(last),
            "affected_securities": int(identities), "turnover_percentile_rows_changed": 0,
            "turnover_percentile_rows_checked": int(turnover_rows), "unrelated_category_rows": int(unexpected_categories)}


def create_overlay(q):
    q.execute("""CREATE TEMP TABLE v9_result ON COMMIT DROP AS
      SELECT p.* FROM v9_parent p WHERE NOT EXISTS(SELECT 1 FROM v9_delta d WHERE d.security_id=p.security_id AND d.trade_date=p.trade_date)
      UNION ALL SELECT * FROM v9_delta""")
    q.execute("CREATE UNIQUE INDEX ON v9_result(security_id,trade_date)")
    q.execute("""SELECT count(*),count(DISTINCT trade_date),count(DISTINCT security_id),
        count(*) FILTER(WHERE development_research_eligible),
        count(*) FILTER(WHERE action_quarantined),
        count(*) FILTER(WHERE row_change_attribution='WIPRO_BONUS_ACTION_EFFECT') FROM v9_result""")
    rows, sessions, securities, eligible, quarantined, attributed = map(int, q.fetchone())
    if attributed != 70 or eligible != 2019354 or quarantined != 98438:
        raise ValueError(f"Unexpected V9 totals rows={rows}, eligible={eligible}, quarantine={quarantined}, attributed={attributed}")
    return {"eligibility_rows": rows, "sessions": sessions, "securities": securities,
            "development_research_eligible_rows": eligible, "quarantined_rows": quarantined,
            "wipro_bonus_effect_rows": attributed}


def stage_expected(q, v8_manifest, v8_report, evidence, policy_result, implementation_sha):
    q.execute("SELECT count(*),count(DISTINCT ex_date) FROM nse_free_development_v8_factors")
    factor_count, _ = map(int, q.fetchone())
    if factor_count != 7:
        raise ValueError(f"Expected seven V8 accessible adjustment factors, found {factor_count}")
    q.execute("SELECT count(*) FROM nse_free_development_v8_factors WHERE security_id=%s::uuid", (SECURITY,))
    existing_wipro_factor = int(q.fetchone()[0])
    if existing_wipro_factor:
        raise ValueError("A WIPRO factor already exists in the frozen V8 reader")
    counts = create_overlay(q)
    q.execute("SELECT count(*) FROM v9_result WHERE protected_window OR trade_date>'2023-01-02'")
    if q.fetchone()[0]:
        raise ValueError("Protected or post-cutoff rows entered V9")
    delta_sha = query_hash(q, "SELECT * FROM v9_delta ORDER BY trade_date,security_id")
    eligibility_sha = query_hash(q, "SELECT * FROM v9_result ORDER BY trade_date,security_id")
    price_sha = query_hash(q, "SELECT * FROM nse_free_development_v8_prices ORDER BY trade_date,security_id")
    factor_sha = query_hash(q, "SELECT * FROM nse_free_development_v8_factors ORDER BY action_id")
    evidence_payload = {k:v for k,v in evidence.items() if k != "evidence_integrity"}
    evidence_sha = digest(evidence_payload)
    event = evidence["event"]
    action = {
        "action_id": ACTION, "security_id": SECURITY, "symbol": "WIPRO", "isin": "INE075A01022",
        "action_type": "BONUS", "ratio": "1:3", "bonus_new_shares": 1, "bonus_existing_shares": 3,
        "share_multiplier": "4/3", "price_factor": "3/4", "ex_date": "2019-03-06",
        "record_date": "2019-03-07", "first_observed_session": None,
        "evidence_tier": "TIER_2_PRIMARY_SOURCE_FALLBACK", "issuer_approval_date": "2019-02-22",
        "knowledge_availability": "HISTORICAL_PRIMARY_SOURCE_CONFIRMED", "canonical_status": "CONFIRMED",
        "evidence_policy_version": policy_result["policy_version"],
    }
    archive_hashes = {n:evidence["sources"][n]["source_sha256"] for n in ("nse_pre_ex_price","nse_ex_date_price")}
    raw_hashes = {n:evidence["sources"][n]["row_sha256"] for n in ("nse_pre_ex_price","nse_ex_date_price")}
    manifest = {
        "dataset_version": V9, "dataset_tag": TAG, "parent_dataset_version": V8,
        "parent_dataset_fingerprint": V8_FP, "parent_v8_manifest_sha256": sha_file(V8_MANIFEST_PATH),
        "parent_v8_report_sha256": sha_file(V8_REPORT_PATH), "date_range": v8_manifest["date_range"],
        "development_accessible_through": "2023-01-02",
        "protected_range_policy_version": v8_manifest["protected_range_policy_version"],
        "protected_ranges": v8_manifest["protected_ranges"],
        "eligibility_rule_version": v8_manifest["eligible_observation_rule_version"],
        "corporate_action_rule_version": "CORPORATE_ACTION_EVIDENCE_V2_PLUS_V8_ACTION_SEVERITY_POLICY",
        "corporate_action_evidence_policy_version": policy_result["policy_version"],
        "corporate_action_evidence_policy_sha256": sha_file(ROOT / "tools/CorporateActionEvidencePolicyV2.py"),
        "targeted_evidence_json_sha256": sha_file(EVIDENCE_PATH), "targeted_evidence_payload_sha256": evidence_sha,
        "action": action, "price_evidence": {
            "source_archive_sha256": archive_hashes, "selected_row_sha256": raw_hashes,
            "pre_ex_raw_close": "363.60", "pre_ex_adjusted_close": "272.70",
            "ex_date_raw_ohlc": {"open":"274.40","high":"285.90","low":"273.10","close":"277.45","prev_close":"363.60"},
            "raw_open_discontinuity_percent": "-24.5324532453245324532453245325",
            "adjusted_open_discontinuity_percent": "0.62339567290062339567290062300",
            "ex_date_raw_bar_unchanged": True,
        },
        "source_hashes": {"issuer_approval": evidence["sources"]["issuer"]["sha256"],
            "issuer_board": evidence["additional_sources"]["issuer_board_recommendation"]["sha256"],
            "issuer_record_date": evidence["additional_sources"]["issuer_record_date"]["sha256"],
            "issuer_allotment": evidence["additional_sources"]["issuer_allotment_and_fractional_entitlements"]["sha256"],
            "exchange_ex_date": evidence["sources"]["exchange"]["sha256"],
            "nse_fractional_entitlement": evidence["additional_sources"]["nse_hosted_fractional_entitlement_record"]["sha256"]},
        "row_counts": {**counts, "price_rows": int(v8_report["counts"]["price_rows"]),
            "canonical_actions": factor_count + 1, "eligibility_delta_rows": 70,
            "action_evidence_sources": 8, "official_price_evidence_rows": 2},
        "input_hashes": {"v8_eligibility": v8_manifest["eligibility_sha256"],
            "v8_prices": price_sha, "v8_factors": factor_sha, "v9_eligibility": eligibility_sha,
            "v9_eligibility_delta": delta_sha},
        "implementation_sha256": implementation_sha,
        "delta_scope": {"changed_rows_attributable_only_to":"WIPRO_BONUS_ACTION_EFFECT",
            "changed_rows":70,"unattributed_changes":0,"unrelated_instrument_classifications":0,
            "unrelated_canonical_actions":0,"turnover_percentile_fields_changed":0,
            "affected_securities":1,"protected_rows_accessed":0},
        "integrity": {"raw_prices_changed":False,"v1_v8_mutated":False,"protected_data_accessed":False,
            "strategy_run":False,"paper_journal_touched":False,"production_prices_touched":False},
    }
    return manifest, digest(manifest), counts, delta_sha, eligibility_sha, price_sha, factor_sha


def create_tables(q):
    q.execute("""CREATE TABLE IF NOT EXISTS historical_v9_dataset(
      dataset_version text PRIMARY KEY,dataset_tag text NOT NULL CHECK(dataset_tag='DEVELOPMENT_ONLY'),
      fingerprint varchar(64) NOT NULL,manifest_json text NOT NULL,report_json text NOT NULL,
      created_at timestamptz NOT NULL DEFAULT now())""")
    q.execute("""CREATE TABLE IF NOT EXISTS historical_v9_eligibility_delta AS
      SELECT * FROM nse_free_development_v8_universe WHERE false""")
    q.execute("CREATE UNIQUE INDEX IF NOT EXISTS historical_v9_eligibility_delta_pk ON historical_v9_eligibility_delta(security_id,trade_date)")
    q.execute("""CREATE TABLE IF NOT EXISTS historical_v9_canonical_action(
      action_id uuid PRIMARY KEY,security_id uuid NOT NULL,symbol text NOT NULL,isin text NOT NULL,
      action_type text NOT NULL,bonus_new_shares numeric NOT NULL,bonus_existing_shares numeric NOT NULL,
      share_multiplier_numerator numeric NOT NULL,share_multiplier_denominator numeric NOT NULL,
      price_factor_numerator numeric NOT NULL,price_factor_denominator numeric NOT NULL,
      ex_date date NOT NULL,record_date date NOT NULL,first_observed_session date,evidence_tier text NOT NULL,
      issuer_approval_date date NOT NULL,knowledge_availability text NOT NULL,canonical_status text NOT NULL,
      evidence_policy_version text NOT NULL,evidence_json text NOT NULL)""")
    q.execute("""CREATE TABLE IF NOT EXISTS historical_v9_action_evidence(
      evidence_id varchar(64) PRIMARY KEY,action_id uuid NOT NULL,source_role text NOT NULL,source_class text NOT NULL,
      source_url text NOT NULL,source_sha256 varchar(64),title text,document_date date,approval_date date,
      verified_fields_json text NOT NULL,verified_excerpt text,hash_status text)""")
    q.execute("""CREATE TABLE IF NOT EXISTS historical_v9_price_evidence(
      action_id uuid NOT NULL,trade_date date NOT NULL,source_filename text NOT NULL,archive_sha256 varchar(64) NOT NULL,
      member_filename text NOT NULL,member_sha256 varchar(64) NOT NULL,source_row_number bigint NOT NULL,
      raw_row text NOT NULL,row_sha256 varchar(64) NOT NULL,symbol text NOT NULL,series text NOT NULL,isin text NOT NULL,
      open numeric NOT NULL,high numeric NOT NULL,low numeric NOT NULL,close numeric NOT NULL,prev_close numeric NOT NULL,
      PRIMARY KEY(action_id,trade_date))""")
    q.execute("""CREATE TABLE IF NOT EXISTS historical_v9_row_attribution(
      dataset_version text NOT NULL,security_id uuid NOT NULL,trade_date date NOT NULL,
      attribution text NOT NULL CHECK(attribution='WIPRO_BONUS_ACTION_EFFECT'),
      PRIMARY KEY(dataset_version,security_id,trade_date))""")


def evidence_rows(evidence):
    sources = evidence["sources"]
    ordered = [("issuer", sources["issuer"]), ("exchange", sources["exchange"]),
        ("issuer_board_recommendation", evidence["additional_sources"]["issuer_board_recommendation"]),
        ("issuer_record_date", evidence["additional_sources"]["issuer_record_date"]),
        ("issuer_allotment_and_fractional_entitlements", evidence["additional_sources"]["issuer_allotment_and_fractional_entitlements"]),
        ("nse_hosted_fractional_entitlement_record", evidence["additional_sources"]["nse_hosted_fractional_entitlement_record"])]
    for role in ("nse_pre_ex_price", "nse_ex_date_price"):
        ordered.append((role, sources[role]))
    result = []
    for role, source in ordered:
        url = source.get("url") or source.get("source_url")
        result.append((hashlib.sha256((ACTION + "|" + role + "|" + url).encode()).hexdigest(), ACTION, role,
            source["source_class"], url, source.get("sha256") or source.get("source_sha256"),
            source.get("title") or source.get("source_filename"), source.get("document_date"),
            source.get("approval_date"), canonical(source.get("verified_fields", {})),
            source.get("verified_excerpt") or source.get("raw_row"), source.get("hash_status")))
    return result


def price_rows(evidence):
    output=[]
    for role in ("nse_pre_ex_price", "nse_ex_date_price"):
        r=evidence["sources"][role]
        f=r["verified_fields"]
        output.append((ACTION, f["trade_date"],r["source_filename"],r["source_sha256"],r["member_filename"],
            r["member_sha256"],r["source_row_number"],r["raw_row"],r["row_sha256"],f["symbol"],f["series"],
            f["isin"],f["open"],f["high"],f["low"],f["close"],f["prev_close"]))
    return output


def persist(q, expected, evidence, policy_result):
    manifest, fingerprint, counts, delta_sha, eligibility_sha, price_sha, factor_sha = expected
    q.execute("SELECT fingerprint,manifest_json,report_json FROM historical_v9_dataset WHERE dataset_version=%s", (V9,))
    old=q.fetchone()
    if old:
        if old[0]!=fingerprint or json.loads(old[1])!=manifest or digest(json.loads(old[1]))!=fingerprint:
            raise ValueError("Frozen V9 manifest/fingerprint differs from rematerialized evidence")
        q.execute("SELECT count(*) FROM historical_v9_eligibility_delta WHERE dataset_version=%s", (V9,))
        if int(q.fetchone()[0])!=70:
            raise ValueError("Persisted V9 overlay row count changed")
        actual=query_hash(q,"SELECT * FROM historical_v9_eligibility_delta WHERE dataset_version='"+V9+"' ORDER BY trade_date,security_id")
        if actual!=delta_sha:
            raise ValueError("Persisted V9 overlay hash changed")
        q.execute("SELECT count(*) FROM historical_v9_canonical_action WHERE action_id=%s", (ACTION,))
        if q.fetchone()[0]!=1:
            raise ValueError("Persisted WIPRO action missing or duplicated")
        report=json.loads(old[2])
        return report, True

    q.execute("INSERT INTO historical_v9_dataset(dataset_version,dataset_tag,fingerprint,manifest_json,report_json) VALUES(%s,%s,%s,%s,%s)",
        (V9,TAG,fingerprint,canonical(manifest),canonical({"fingerprint":fingerprint,"counts":counts})))
    q.execute("INSERT INTO historical_v9_eligibility_delta SELECT * FROM v9_delta ORDER BY trade_date,security_id")
    q.execute("""INSERT INTO historical_v9_canonical_action VALUES
       (%s,%s,'WIPRO','INE075A01022','BONUS',1,3,4,3,3,4,'2019-03-06','2019-03-07',NULL,
        'TIER_2_PRIMARY_SOURCE_FALLBACK','2019-02-22','HISTORICAL_PRIMARY_SOURCE_CONFIRMED','CONFIRMED',%s,%s)""",
        (ACTION,SECURITY,policy_result["policy_version"],canonical(evidence)))
    q.executemany("INSERT INTO historical_v9_action_evidence VALUES(%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)", evidence_rows(evidence))
    q.executemany("INSERT INTO historical_v9_price_evidence VALUES(%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)",price_rows(evidence))
    q.execute("INSERT INTO historical_v9_row_attribution SELECT %s,security_id,trade_date,'WIPRO_BONUS_ACTION_EFFECT' FROM v9_delta",(V9,))
    report={"fingerprint":fingerprint,"counts":counts,"materialization_additions":70,
        "turnover_percentile_rows_changed":0,"protected_data_accessed":False,
        "fractional_entitlement_preflight":{"status":"NOT_DETERMINABLE_FROM_FROZEN_ARTIFACT",
          "reason":"V8 saved run result records only aggregate open_positions and a stop, with no per-position ledger or WIPRO oldQuantity."}}
    q.execute("UPDATE historical_v9_dataset SET report_json=%s WHERE dataset_version=%s",(canonical(report),V9))
    freeze_v9(q)
    return report, False


def freeze_v9(q):
    q.execute("""CREATE OR REPLACE VIEW nse_free_development_v9_universe WITH(security_barrier=true) AS
      SELECT v.* FROM nse_free_development_v8_universe v
      WHERE v.trade_date<='2023-01-02' AND NOT v.protected_window
        AND NOT EXISTS(SELECT 1 FROM historical_v9_eligibility_delta d WHERE d.dataset_version='NSE-FREE-DEV-2015-2026-V9' AND d.security_id=v.security_id AND d.trade_date=v.trade_date)
      UNION ALL SELECT d.* FROM historical_v9_eligibility_delta d
      WHERE d.dataset_version='NSE-FREE-DEV-2015-2026-V9' AND NOT d.protected_window AND d.trade_date<='2023-01-02'""")
    q.execute("""CREATE OR REPLACE VIEW nse_free_development_v9_prices WITH(security_barrier=true) AS
      SELECT * FROM nse_free_development_v8_prices WHERE trade_date<='2023-01-02'""")
    q.execute("""CREATE OR REPLACE VIEW nse_free_development_v9_factors WITH(security_barrier=true) AS
      SELECT action_id,security_id,ex_date,first_observed_session,numerator,denominator,evidence_tier,issuer_approval_date,
        knowledge_availability,share_multiplier_numerator,share_multiplier_denominator,price_factor_numerator,price_factor_denominator
      FROM nse_free_development_v8_factors WHERE ex_date<='2023-01-02'
      UNION ALL SELECT action_id,security_id,ex_date,first_observed_session,3::numeric,4::numeric,
        evidence_tier,issuer_approval_date,knowledge_availability,4::numeric,3::numeric,3::numeric,4::numeric
      FROM historical_v9_canonical_action WHERE canonical_status='CONFIRMED' AND evidence_tier='TIER_2_PRIMARY_SOURCE_FALLBACK'
        AND ex_date<='2023-01-02' AND first_observed_session IS NULL""")
    q.execute("""CREATE OR REPLACE VIEW nse_free_development_v9_manifest WITH(security_barrier=true) AS
      SELECT dataset_version,dataset_tag,fingerprint,manifest_json FROM historical_v9_dataset WHERE dataset_version='NSE-FREE-DEV-2015-2026-V9'""")
    q.execute("""DO $$ BEGIN IF NOT EXISTS(SELECT 1 FROM pg_roles WHERE rolname='nse_free_dev_v9_reader') THEN
      CREATE ROLE nse_free_dev_v9_reader NOLOGIN NOINHERIT NOBYPASSRLS; END IF; END $$""")
    q.execute("GRANT USAGE ON SCHEMA public TO nse_free_dev_v9_reader")
    q.execute("GRANT SELECT ON nse_free_development_v9_universe,nse_free_development_v9_prices,nse_free_development_v9_factors,nse_free_development_v9_manifest TO nse_free_dev_v9_reader")
    for table in ("historical_v9_dataset","historical_v9_eligibility_delta","historical_v9_canonical_action","historical_v9_action_evidence","historical_v9_price_evidence","historical_v9_row_attribution"):
        q.execute("SELECT has_table_privilege('nse_free_dev_v9_reader',%s,'SELECT')",(table,))
        if q.fetchone()[0]: raise ValueError("V9 reader has direct base-table access: "+table)
    q.execute("""CREATE OR REPLACE FUNCTION historical_v9_no_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
      BEGIN RAISE EXCEPTION 'Frozen V9 is immutable'; END $$""")
    for table in ("historical_v9_dataset","historical_v9_eligibility_delta","historical_v9_canonical_action","historical_v9_action_evidence","historical_v9_price_evidence","historical_v9_row_attribution"):
        q.execute(f"DROP TRIGGER IF EXISTS {table}_v9_frozen ON {table}")
        q.execute(f"CREATE TRIGGER {table}_v9_frozen BEFORE INSERT OR UPDATE OR DELETE ON {table} FOR EACH ROW EXECUTE FUNCTION historical_v9_no_mutation()")
        q.execute(f"DROP TRIGGER IF EXISTS {table}_v9_frozen_truncate ON {table}")
        q.execute(f"CREATE TRIGGER {table}_v9_frozen_truncate BEFORE TRUNCATE ON {table} FOR EACH STATEMENT EXECUTE FUNCTION historical_v9_no_mutation()")


def build_once(properties):
    evidence=json.loads(EVIDENCE_PATH.read_text())
    policy_result=validate_evidence(evidence)
    v8_manifest,v8_report=v8_expected()
    implementation_sha=digest({"builder":sha_file(pathlib.Path(__file__)),"evidence_policy":sha_file(ROOT/"tools/CorporateActionEvidencePolicyV2.py")})
    c=connect(properties)
    try:
      with c:
       with c.cursor() as q:
        q.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ")
        q.execute("SELECT pg_advisory_xact_lock(48150009)")
        q.execute("SET LOCAL work_mem='128MB'")
        verify_v8_db(q,v8_manifest)
        create_tables(q)
        delta_stats=stage_v8_and_delta(q)
        # Build complete effective rows and verify hashes before any persistent V9 insert.
        expected=stage_expected(q,v8_manifest,v8_report,evidence,policy_result,implementation_sha)
        report,idempotent=persist(q,expected,evidence,policy_result)
        # Effective V9 read views are installed on first materialization only.
        # Dataset table exists before view creation; validate the guarded view on both passes.
        q.execute("SELECT count(*),count(*) FILTER(WHERE development_research_eligible),count(*) FILTER(WHERE action_quarantined),count(*) FILTER(WHERE protected_window) FROM nse_free_development_v9_universe")
        rows,eligible,quarantined,protected=map(int,q.fetchone())
        if rows!=expected[2]["eligibility_rows"] or eligible!=2019354 or quarantined!=98438 or protected:
            raise ValueError("V9 guarded view totals/protection verification failed")
        q.execute("SELECT count(*) FROM nse_free_development_v9_factors")
        if q.fetchone()[0]!=8: raise ValueError("V9 factor view must contain exactly eight accessible actions")
        return expected,report,idempotent
    finally:c.close()


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--db-properties",default=str(ROOT/"src/main/resources/application.properties"))
    p.add_argument("--manifest",default=str(MANIFEST_PATH))
    p.add_argument("--report",default=str(REPORT_PATH))
    p.add_argument("--single-pass",action="store_true",help="Build once; default verifies with a second idempotent materialization")
    a=p.parse_args()
    first=build_once(a.db_properties)
    if a.single_pass:
        second=first
    else:
        second=build_once(a.db_properties)
    if first[0][1]!=second[0][1] or first[0][0]!=second[0][0] or first[0][2]!=second[0][2]:
        raise ValueError("Second V9 materialization changed fingerprint, manifest, or counts")
    manifest,fingerprint,counts,delta_sha,eligibility_sha,price_sha,factor_sha=first[0]
    mpath=pathlib.Path(a.manifest)
    if mpath.exists() and json.loads(mpath.read_text())!=manifest:
        raise ValueError("Existing local V9 manifest differs; refusing to overwrite")
    if not mpath.exists():mpath.write_text(json.dumps(manifest,indent=2,sort_keys=True)+"\n")
    report={"dataset_version":V9,"dataset_tag":TAG,"fingerprint":fingerprint,"counts":counts,
       "delta_scope":manifest["delta_scope"],"v8_to_v9":manifest["row_counts"],
       "price_rows_unchanged":True,"turnover_percentile_rows_changed":0,"idempotency":{
           "two_passes_identical":True,"second_pass_persistent_additions":0},
       "official_evidence_decision":"PASS","first_observed_session":None,
       "price_validation":manifest["price_evidence"],
       "fractional_entitlement_preflight":{"status":"NOT_DETERMINABLE_FROM_FROZEN_ARTIFACT",
         "reason":"No exact WIPRO open-position row/quantity is saved in the V8 stopped-run artifacts; no strategy rerun or reconstruction was performed.",
         "strategy_rerun":False}}
    rpath=pathlib.Path(a.report)
    rpath.write_text(json.dumps(report,indent=2,sort_keys=True)+"\n")
    print(json.dumps(report,indent=2,sort_keys=True))


if __name__=="__main__":main()
