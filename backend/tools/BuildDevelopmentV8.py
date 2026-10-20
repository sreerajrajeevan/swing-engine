#!/usr/bin/env python3
"""Freeze a protected-range-isolated V8 view with elective buyback handling."""
import argparse
import datetime as dt
import hashlib
import json
import pathlib
import re
import sys
from collections import Counter, defaultdict

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "tools"))

from CorporateActionEvidencePolicyV2 import VERSION as CA_EVIDENCE_POLICY
from DevelopmentSeverity import classify as classify_v3_hint
from DevelopmentUniverse import canonical, digest, query_hash
from DevelopmentShield import protected_window, RANGES, POLICY
from ElectiveCorporateActionPolicyV1 import (
    VERSION as ELECTIVE_POLICY, EVENT_CATEGORY, WINDOW_SEVERITY,
    is_unambiguous_buyback, event_record,
)
from NsedataSeedImport import connect

V7 = "NSE-FREE-DEV-2015-2026-V7"
V7_FP = "dc78840352d18f29011e13f19cc7af67415e61a446e1cf359c1b7648a467fe5e"
V8 = "NSE-FREE-DEV-2015-2026-V8"
TAG = "DEVELOPMENT_ONLY"
ACCESS_END = dt.date(2023, 1, 2)
POLICY_PATH = ROOT / "docs/elective-corporate-action-policy-v1.json"
EVIDENCE_PATH = ROOT / "docs/techm-buyback-primary-evidence-v1.json"
REPORT_PATH = ROOT / "docs/nse-free-dev-2015-2026-v8-report.json"
MANIFEST_PATH = ROOT / "docs/nse-free-dev-2015-2026-v8-manifest.json"


def sha_file(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def techm_evidence():
    evidence = json.loads(EVIDENCE_PATH.read_text())
    # Avoid a self-referential hash; the manifest pins this canonical payload.
    evidence_payload = dict(evidence)
    evidence_payload.pop("evidence_integrity", None)
    evidence_hash = digest(evidence_payload)
    return evidence, evidence_hash


def normalize_purpose(value):
    return re.sub(r"[^A-Z0-9]+", " ", (value or "").upper()).strip()


def event_identity(hint):
    return digest({"symbol": hint["symbol"], "ex_date": hint["ex_date"],
                   "record_date": hint["record_date"],
                   "purpose": normalize_purpose(hint["purpose_raw"])})


def _classify_hint(hint):
    severity, category, supported_unknown = classify_v3_hint(
        hint.get("action_type"), hint.get("purpose_raw"))
    if (hint.get("source_classification") == "THIRD_PARTY_ACTION_HINT"
            and is_unambiguous_buyback(hint.get("action_type"), hint.get("purpose_raw"))):
        return WINDOW_SEVERITY, EVENT_CATEGORY, False
    return severity, category, supported_unknown


def verify_parent(q):
    q.execute("SELECT dataset_version,dataset_tag,fingerprint,manifest_json FROM nse_free_development_v7_manifest")
    row = q.fetchone()
    if not row or row[0] != V7 or row[1] != TAG or row[2] != V7_FP:
        raise ValueError("Frozen V7 identity/fingerprint mismatch")
    manifest = json.loads(row[3])
    if digest(manifest) != V7_FP or manifest.get("development_accessible_through") != str(ACCESS_END):
        raise ValueError("Frozen V7 manifest or accessible cutoff is invalid")
    if manifest.get("protected_range_policy_version") != POLICY:
        raise ValueError("V7 protected-range policy mismatch")
    return manifest


def load_accessible_source(q):
    """Stage only rows visible through the V7 view and before protected access."""
    q.execute("""CREATE TEMP TABLE v8_source ON COMMIT DROP AS
      SELECT * FROM nse_free_development_v7_universe
      WHERE trade_date<='2023-01-02' AND NOT protected_window""")
    q.execute("CREATE UNIQUE INDEX ON v8_source(trade_date,security_id)")
    q.execute("CREATE INDEX ON v8_source(symbol,trade_date)")
    q.execute("""CREATE TEMP TABLE v8_prices ON COMMIT DROP AS
      SELECT security_id,raw_security_id,trade_date,symbol,isin,series,open,high,low,close,prev_close,
             traded_quantity,traded_value,total_trades
      FROM nse_free_development_v7_prices WHERE trade_date<='2023-01-02'""")
    q.execute("CREATE INDEX ON v8_prices(symbol,trade_date)")
    q.execute("""CREATE TEMP TABLE v8_discontinuities ON COMMIT DROP AS
      SELECT security_id,trade_date FROM historical_shield_discontinuity
      WHERE dataset_version='NSE-FREE-DEV-2015-2026-V2' AND trade_date<='2023-01-02'""")
    q.execute("CREATE INDEX ON v8_discontinuities(security_id,trade_date)")
    q.execute("SELECT count(*),count(DISTINCT trade_date),min(trade_date),max(trade_date) FROM v8_source")
    universe_rows, sessions, first_day, last_day = q.fetchone()
    if last_day != ACCESS_END:
        raise ValueError(f"V7 guarded materialization cutoff unexpected: {last_day}")
    q.execute("SELECT count(*) FROM v8_source WHERE protected_window OR trade_date>'2023-01-02'")
    if q.fetchone()[0]:
        raise ValueError("Protected or post-cutoff V7 data entered the V8 stage")
    q.execute("SELECT count(*) FROM v8_prices")
    price_rows = q.fetchone()[0]
    return {"universe_rows": int(universe_rows), "sessions": int(sessions),
            "first_session": str(first_day), "last_session": str(last_day),
            "price_rows": int(price_rows)}


def fetch_hints(q):
    # Source event evidence is restricted to source dates at/before V7's
    # unprotected access cutoff. Never enumerate protected-period hints.
    q.execute("""SELECT observation_id,repository,pinned_commit,storage_key,symbol,isin,ex_date,
      record_date,original_ex_date,action_type,purpose_raw,ratio_details,source_classification,
      upstream_source,source_path,source_sha256,source_row_number
      FROM historical_third_party_action_observation
      WHERE source_classification='THIRD_PARTY_ACTION_HINT'
        AND (ex_date<='2023-01-02' OR (ex_date IS NULL AND record_date<='2023-01-02'))
      ORDER BY observation_id""")
    columns = [d.name for d in q.description]
    return [dict(zip(columns, record)) for record in q.fetchall()]


def nearest_identity(q, hint):
    """Resolve by adjacent dated V7 price identity, refusing symbol reuse."""
    symbol = hint.get("symbol")
    day = hint.get("ex_date") or hint.get("original_ex_date") or hint.get("record_date")
    if not symbol or not day or day > ACCESS_END:
        return None, "NO_ADJACENT_PRICE_EVIDENCE"
    lower, upper = day - dt.timedelta(days=10), day + dt.timedelta(days=10)
    if upper > ACCESS_END:
        upper = ACCESS_END
    q.execute("""SELECT max(trade_date) FROM v8_prices WHERE symbol=%s AND trade_date<=%s AND trade_date>=%s
      AND (%s IS NULL OR isin=%s)""", (symbol, day, lower, hint.get("isin"), hint.get("isin")))
    pre_day = q.fetchone()[0]
    q.execute("""SELECT min(trade_date) FROM v8_prices WHERE symbol=%s AND trade_date>=%s AND trade_date<=%s
      AND (%s IS NULL OR isin=%s)""", (symbol, day, upper, hint.get("isin"), hint.get("isin")))
    post_day = q.fetchone()[0]
    if pre_day is None or post_day is None:
        return None, "IDENTITY_NOT_BRACKETED_BY_PRICE_ROWS"
    q.execute("""SELECT DISTINCT security_id::text,isin FROM v8_prices
      WHERE symbol=%s AND trade_date IN (%s,%s) AND (%s IS NULL OR isin=%s)""",
      (symbol, pre_day, post_day, hint.get("isin"), hint.get("isin")))
    identities = q.fetchall()
    if len(identities) != 1:
        return None, "MULTIPLE_OR_CHANGED_IDENTITIES"
    return identities[0][0], None


def prepare_events(q, hints, evidence, evidence_sha):
    grouped = defaultdict(list)
    classified = []
    for hint in hints:
        severity, category, supported_unknown = _classify_hint(hint)
        record = dict(hint)
        record.update(severity=severity, category=category,
                      supported_unknown=bool(supported_unknown),
                      is_buyback=(severity == WINDOW_SEVERITY and category == EVENT_CATEGORY))
        classified.append(record)
        if record["is_buyback"]:
            grouped[event_identity(hint)].append(record)

    events = []
    for event_id, observations in sorted(grouped.items()):
        identities, mapping_reasons = set(), []
        for hint in observations:
            security_id, reason = nearest_identity(q, hint)
            if security_id:
                identities.add(security_id)
            elif reason:
                mapping_reasons.append(reason)
        security_id = next(iter(identities)) if len(identities) == 1 and not mapping_reasons else None
        representative = sorted(observations, key=lambda h: h["observation_id"])[0]
        is_techm = (representative["symbol"] == "TECHM"
                    and representative["ex_date"] == dt.date(2019, 3, 5)
                    and representative["record_date"] == dt.date(2019, 3, 6)
                    and normalize_purpose(representative["purpose_raw"]) == "BUY BACK"
                    and security_id is not None)
        event_json = event_record(
            status="CONFIRMED_PRIMARY_EVIDENCE" if is_techm else "THIRD_PARTY_HINT",
            source_reported_ex_date=representative["ex_date"],
            record_date=representative["record_date"],
        )
        event_dates = {d for d in (representative["ex_date"], representative["original_ex_date"], representative["record_date"]) if d}
        stronger_conflict = any(
            other["symbol"] == representative["symbol"] and not other["is_buyback"]
            and other["severity"] in ("MECHANICAL_PRICE_EVENT", "COMPLEX_PRICE_EVENT", "IDENTITY_EVENT")
            and bool(event_dates.intersection(d for d in (other["ex_date"], other["original_ex_date"], other["record_date"]) if d))
            for other in classified
        )
        event = {
            "event_id": event_id, "security_id": security_id,
            "symbol": representative["symbol"], "isin": representative["isin"],
            "normalized_purpose": normalize_purpose(representative["purpose_raw"]),
            "purpose_raw_representative": representative["purpose_raw"],
            "source_reported_ex_date": representative["ex_date"],
            "source_original_ex_date": representative["original_ex_date"],
            "record_date": representative["record_date"],
            "event_status": event_json["event_status"],
            "event_category": EVENT_CATEGORY,
            "mechanical_effective_date": None,
            "portfolio_effect": event_json["portfolio_effect"],
            "strategy_election": event_json["strategy_election"],
            "price_adjustment_factor": None, "share_multiplier": None,
            "quantity_change": None, "cash_movement": None, "realized_pnl": None,
            "source_observation_ids": sorted(h["observation_id"] for h in observations),
            "source_observation_count": len(observations),
            "source_observation_fingerprint": digest(sorted(observations, key=lambda h: h["observation_id"])),
            "mapping_reason": None if security_id else (sorted(mapping_reasons)[0] if mapping_reasons else "IDENTITY_CONFLICT"),
            "evidence_reference_sha256": evidence_sha if is_techm else None,
            "evidence_json": evidence if is_techm else None,
            "discontinuity_conflict": False,
            "stronger_event_conflict": stronger_conflict,
        }
        if security_id:
            if event_dates:
                q.execute("SELECT EXISTS(SELECT 1 FROM v8_discontinuities WHERE security_id=%s::uuid AND trade_date BETWEEN %s AND %s)",
                          (security_id, min(event_dates) - dt.timedelta(days=3), max(event_dates) + dt.timedelta(days=3)))
                event["discontinuity_conflict"] = bool(q.fetchone()[0])
        events.append(event)
    return events, classified


def build_result_temp(q, events, classified):
    q.execute("""CREATE TEMP TABLE v8_buyback_event_stage(
      event_id text,security_id uuid,symbol text,isin text,normalized_purpose text,
      purpose_raw_representative text,source_reported_ex_date date,source_original_ex_date date,
      record_date date,event_status text,event_category text,mechanical_effective_date date,
      portfolio_effect text,strategy_election text,price_adjustment_factor text,share_multiplier text,
      quantity_change text,cash_movement text,realized_pnl text,source_observation_ids text,
      source_observation_count integer,source_observation_fingerprint text,mapping_reason text,
      evidence_reference_sha256 text,evidence_json text,discontinuity_conflict boolean,stronger_event_conflict boolean) ON COMMIT DROP""")
    from psycopg2.extras import execute_values
    if events:
        execute_values(q, "INSERT INTO v8_buyback_event_stage VALUES %s", [(
            e["event_id"], e["security_id"], e["symbol"], e["isin"], e["normalized_purpose"],
            e["purpose_raw_representative"], e["source_reported_ex_date"], e["source_original_ex_date"],
            e["record_date"], e["event_status"], e["event_category"], e["mechanical_effective_date"],
            e["portfolio_effect"], e["strategy_election"], e["price_adjustment_factor"], e["share_multiplier"],
            e["quantity_change"], e["cash_movement"], e["realized_pnl"], canonical(e["source_observation_ids"]),
            e["source_observation_count"], e["source_observation_fingerprint"], e["mapping_reason"],
            e["evidence_reference_sha256"], canonical(e["evidence_json"]) if e["evidence_json"] else None,
            e["discontinuity_conflict"], e["stronger_event_conflict"]
        ) for e in events])

    q.execute("""CREATE TEMP TABLE v8_all_hint_stage(
      symbol text,ex_date date,original_ex_date date,record_date date,severity text,category text,
      supported_unknown boolean,is_buyback boolean,diagnostic_only boolean) ON COMMIT DROP""")
    if classified:
        execute_values(q, "INSERT INTO v8_all_hint_stage VALUES %s", [(
            h["symbol"], h["ex_date"], h["original_ex_date"], h["record_date"], h["severity"],
            h["category"], h["supported_unknown"], h["is_buyback"],
            h["source_classification"] == "PRICE_INFERRED_DIAGNOSTIC_ONLY"
        ) for h in classified])
    q.execute("CREATE INDEX ON v8_all_hint_stage(symbol,ex_date)")
    q.execute("CREATE INDEX ON v8_buyback_event_stage(security_id,source_reported_ex_date)")

    q.execute("""CREATE TEMP TABLE v8_result ON COMMIT DROP AS
      WITH eligible AS (
        SELECT s.*,
          EXISTS(SELECT 1 FROM v8_buyback_event_stage e
            WHERE e.security_id=s.security_id AND e.event_category='BUYBACK_TENDER_OFFER'
              AND e.source_reported_ex_date BETWEEN s.history_start AND s.trade_date
              AND e.event_status IN ('THIRD_PARTY_HINT','CONFIRMED_PRIMARY_EVIDENCE')
              AND NOT e.discontinuity_conflict AND NOT e.stronger_event_conflict
          ) has_buyback,
          EXISTS(SELECT 1 FROM v8_all_hint_stage h
            WHERE h.symbol=s.symbol AND NOT h.is_buyback AND NOT h.diagnostic_only
              AND h.severity='UNKNOWN'
              AND COALESCE(h.ex_date,h.original_ex_date,h.record_date) BETWEEN s.history_start AND s.trade_date
          ) has_other_unknown,
          EXISTS(SELECT 1 FROM v8_buyback_event_stage e JOIN v8_discontinuities d
            ON d.security_id=e.security_id AND d.trade_date BETWEEN
                COALESCE(e.source_reported_ex_date,e.record_date)-3 AND COALESCE(e.source_reported_ex_date,e.record_date)+3
            WHERE e.security_id=s.security_id AND e.source_reported_ex_date BETWEEN s.history_start AND s.trade_date
          ) has_buyback_discontinuity
        FROM v8_source s
      ), changed AS (
        SELECT *,
          (action_quarantined AND quarantine_severities=ARRAY['UNKNOWN']::text[]
           AND NOT source_conflict AND NOT identity_conflict AND NOT protected_window
           AND has_buyback AND NOT has_other_unknown AND NOT has_buyback_discontinuity) clear_buyback_quarantine
        FROM eligible
      )
      SELECT 'NSE-FREE-DEV-2015-2026-V8'::text AS dataset_version,
        security_id,raw_security_id,trade_date,symbol,isin,base_eligible,
        CASE WHEN clear_buyback_quarantine THEN 'NON_MECHANICAL_OPTIONAL_EVENT'
             ELSE action_evidence_quality END action_evidence_quality,
        instrument_evidence_quality,
        CASE WHEN clear_buyback_quarantine THEN (base_eligible AND NOT instrument_excluded AND NOT source_conflict AND NOT protected_window)
             ELSE development_research_eligible END development_research_eligible,
        CASE WHEN clear_buyback_quarantine AND base_eligible THEN NULL
             WHEN clear_buyback_quarantine AND instrument_excluded THEN 'INSTRUMENT_EXCLUDED_'||instrument_type
             WHEN clear_buyback_quarantine AND source_conflict THEN 'SOURCE_CONFLICT'
             WHEN clear_buyback_quarantine AND protected_window THEN 'PROTECTED_DATE_OR_LOOKBACK'
             ELSE data_quality_reason END data_quality_reason,
        CASE WHEN clear_buyback_quarantine THEN (base_eligible AND NOT instrument_excluded AND NOT source_conflict)
             ELSE quality_eligible END quality_eligible,
        CASE WHEN clear_buyback_quarantine THEN false ELSE action_quarantined END action_quarantined,
        source_conflict,instrument_excluded,instrument_type,protected_window,history_start,
        source_artifact_id,source_row_number,
        CASE WHEN clear_buyback_quarantine THEN ARRAY[]::text[] ELSE quarantine_severities END quarantine_severities,
        CASE WHEN clear_buyback_quarantine THEN array_replace(action_categories,'UNKNOWN','BUYBACK_TENDER_OFFER')
             ELSE action_categories END action_categories,
        official_adjustment_required,low_confidence_action_evidence,history_observation_count,
        avg_turnover126,turnover_percentile,source_quality,classification,excluded_etf,excluded_sme,
        identity_conflict,base_action_quarantine,restored_session,
        CASE WHEN clear_buyback_quarantine THEN 'BUYBACK_POLICY_EFFECT' ELSE NULL END row_change_attribution,
        clear_buyback_quarantine,has_buyback,has_other_unknown,has_buyback_discontinuity
      FROM changed""")
    q.execute("CREATE UNIQUE INDEX ON v8_result(trade_date,security_id)")


def make_manifest_report(q, parent, stats, hints, events, classified, evidence, evidence_sha, policy_sha, implementation_sha, input_fingerprint):
    q.execute("""SELECT count(*) rows,
      count(*) FILTER(WHERE development_research_eligible) development_eligible_rows,
      count(*) FILTER(WHERE action_quarantined) action_quarantined_rows,
      count(*) FILTER(WHERE clear_buyback_quarantine) policy_changed_rows,
      count(*) FILTER(WHERE clear_buyback_quarantine AND NOT (SELECT s.development_research_eligible FROM v8_source s WHERE s.security_id=v8_result.security_id AND s.trade_date=v8_result.trade_date)) recovered_rows,
      count(*) FILTER(WHERE source_conflict) source_conflict_rows,
      count(*) FILTER(WHERE instrument_excluded) instrument_excluded_rows,
      count(*) FILTER(WHERE protected_window) protected_rows
      FROM v8_result""")
    totals = dict(zip([d.name for d in q.description], map(int, q.fetchone())))
    q.execute("""WITH old AS(SELECT security_id,trade_date,development_research_eligible FROM v8_source),
      daily AS(SELECT extract(year from n.trade_date)::int year_num,count(DISTINCT n.trade_date) sessions,
        count(*) FILTER(WHERE n.development_research_eligible AND NOT o.development_research_eligible) recovered_rows,
        count(*) FILTER(WHERE n.action_quarantined) quarantined_rows,
        count(*) FILTER(WHERE n.development_research_eligible) v8_eligible_rows
      FROM v8_result n JOIN old o USING(security_id,trade_date) GROUP BY 1)
      SELECT year_num,sessions,recovered_rows,quarantined_rows,v8_eligible_rows FROM daily ORDER BY year_num""")
    yearly = [dict(zip([d.name for d in q.description], row)) for row in q.fetchall()]
    yearly = [{k: int(v) for k, v in row.items()} for row in yearly]
    q.execute("""SELECT count(DISTINCT security_id) FROM v8_buyback_event_stage WHERE security_id IS NOT NULL""")
    affected_securities = int(q.fetchone()[0])
    q.execute("""SELECT count(*) FROM v8_all_hint_stage WHERE is_buyback""")
    buyback_hint_count = int(q.fetchone()[0])
    q.execute("""SELECT count(DISTINCT event_id) FROM v8_buyback_event_stage""")
    canonical_buyback_event_count = int(q.fetchone()[0])
    q.execute("""SELECT count(*) FROM v8_buyback_event_stage WHERE mapping_reason IS NOT NULL""")
    unresolved_buyback_events = int(q.fetchone()[0])
    q.execute("""SELECT count(*) FROM v8_buyback_event_stage WHERE discontinuity_conflict OR stronger_event_conflict""")
    event_conflicts = int(q.fetchone()[0])
    q.execute("""SELECT count(*) FROM v8_result n JOIN v8_source p USING(security_id,trade_date)
      WHERE (n.source_conflict IS DISTINCT FROM p.source_conflict)
         OR (n.instrument_excluded IS DISTINCT FROM p.instrument_excluded)
         OR (n.instrument_type IS DISTINCT FROM p.instrument_type)
         OR (n.excluded_etf IS DISTINCT FROM p.excluded_etf)
         OR (n.excluded_sme IS DISTINCT FROM p.excluded_sme)
         OR (n.classification IS DISTINCT FROM p.classification)
         OR (n.instrument_evidence_quality IS DISTINCT FROM p.instrument_evidence_quality)
         OR (n.identity_conflict IS DISTINCT FROM p.identity_conflict)
         OR (n.protected_window IS DISTINCT FROM p.protected_window)
         OR (n.official_adjustment_required IS DISTINCT FROM p.official_adjustment_required)
         OR (n.base_eligible IS DISTINCT FROM p.base_eligible)
         OR (n.avg_turnover126 IS DISTINCT FROM p.avg_turnover126)
         OR (n.turnover_percentile IS DISTINCT FROM p.turnover_percentile)
         OR (n.history_observation_count IS DISTINCT FROM p.history_observation_count)
         OR (n.symbol IS DISTINCT FROM p.symbol) OR (n.isin IS DISTINCT FROM p.isin)""")
    forbidden_delta_rows = int(q.fetchone()[0])
    if forbidden_delta_rows:
        raise ValueError(f"V8 changed non-buyback source or policy fields in {forbidden_delta_rows} rows")
    q.execute("""SELECT count(*) FROM v8_result n JOIN v8_source p USING(security_id,trade_date)
      WHERE (n.action_quarantined IS DISTINCT FROM p.action_quarantined
         OR n.action_evidence_quality IS DISTINCT FROM p.action_evidence_quality
         OR n.development_research_eligible IS DISTINCT FROM p.development_research_eligible
         OR n.quality_eligible IS DISTINCT FROM p.quality_eligible
         OR n.data_quality_reason IS DISTINCT FROM p.data_quality_reason
         OR n.quarantine_severities IS DISTINCT FROM p.quarantine_severities
         OR n.action_categories IS DISTINCT FROM p.action_categories)
        AND n.row_change_attribution IS DISTINCT FROM 'BUYBACK_POLICY_EFFECT'""")
    unattributed = int(q.fetchone()[0])
    if unattributed:
        raise ValueError(f"V8 has {unattributed} unexplained derived row changes")
    q.execute("""SELECT count(*) FROM v8_buyback_event_stage WHERE event_status='CONFIRMED_PRIMARY_EVIDENCE'
      AND (price_adjustment_factor IS NOT NULL OR share_multiplier IS NOT NULL OR mechanical_effective_date IS NOT NULL
           OR cash_movement IS NOT NULL OR realized_pnl IS NOT NULL OR quantity_change IS NOT NULL)""")
    if q.fetchone()[0]:
        raise ValueError("Buyback event acquired a forbidden mechanical/accounting effect")
    q.execute("SELECT count(DISTINCT trade_date) FROM v8_source")
    sessions = int(q.fetchone()[0])
    q.execute("SELECT count(*) FROM v8_prices")
    price_rows = int(q.fetchone()[0])
    q.execute("SELECT count(*) FROM v8_result")
    eligibility_rows = int(q.fetchone()[0])
    q.execute("SELECT count(*) FROM v8_result WHERE development_research_eligible")
    development_eligible_rows = int(q.fetchone()[0])
    q.execute("SELECT count(*) FROM v8_result WHERE development_research_eligible AND NOT (SELECT s.development_research_eligible FROM v8_source s WHERE s.security_id=v8_result.security_id AND s.trade_date=v8_result.trade_date)")
    recovered_rows = int(q.fetchone()[0])
    q.execute("SELECT count(*) FROM v8_buyback_event_stage WHERE event_status='CONFIRMED_PRIMARY_EVIDENCE'")
    techm_confirmed = int(q.fetchone()[0])
    if techm_confirmed != 1:
        raise ValueError(f"Expected one primary-confirmed TECHM tender event, found {techm_confirmed}")
    v7_accessible_hashes = {
        "prices_sha256": query_hash(q, "SELECT * FROM nse_free_development_v7_prices WHERE trade_date<='2023-01-02' ORDER BY trade_date,security_id"),
        "universe_sha256": query_hash(q, "SELECT * FROM nse_free_development_v7_universe WHERE trade_date<='2023-01-02' AND NOT protected_window ORDER BY trade_date,security_id"),
        "factor_sha256": query_hash(q, "SELECT * FROM nse_free_development_v7_factors WHERE ex_date<='2023-01-02' ORDER BY action_id"),
    }
    q.execute("SELECT count(*) FROM nse_free_development_v7_factors WHERE ex_date<='2023-01-02'")
    v7_factor_count = int(q.fetchone()[0])
    # Do not inspect V7 implementation tables here. V8's parent inputs are the
    # guarded V7 views above; protected partitions remain outside this builder.
    v7_delta_rows = None

    policy = json.loads(POLICY_PATH.read_text())
    policy_sha_check = digest(policy)
    if policy_sha_check != policy_sha:
        raise ValueError("Elective policy hash changed during materialization")
    raw_buyback_observations = [h for h in hints if is_unambiguous_buyback(h.get("action_type"), h.get("purpose_raw"))]
    conflicts = {
        "raw_buyback_wording_with_stronger_event": sum(
            1 for h in hints if "BUYBACK" in normalize_purpose(h.get("purpose_raw"))
            and not is_unambiguous_buyback(h.get("action_type"), h.get("purpose_raw"))
            and classify_v3_hint(h.get("action_type"), h.get("purpose_raw"))[0]
                in ("COMPLEX_PRICE_EVENT", "MECHANICAL_PRICE_EVENT", "IDENTITY_EVENT")),
        "unresolved_identity_events": unresolved_buyback_events,
        "buyback_window_discontinuity_or_other_conflict": event_conflicts,
    }
    counts = {
        **totals,
        "sessions": sessions, "price_rows": price_rows,
        "eligibility_rows": eligibility_rows,
        "development_research_eligible_rows": development_eligible_rows,
        "rows_recovered_to_development_eligible": recovered_rows,
        "buyback_hint_observations": buyback_hint_count,
        "buyback_source_observations_unambiguous": len(raw_buyback_observations),
        "canonical_buyback_events": canonical_buyback_event_count,
        "buyback_securities_affected": affected_securities,
        "confirmed_primary_buyback_events": techm_confirmed,
        "unresolved_buyback_events": unresolved_buyback_events,
        "v7_accessible_mechanical_factors": v7_factor_count,
        "v7_eligibility_delta_rows_accessible_scope": v7_delta_rows,
        "second_materialization_additions": 0,
    }
    q.execute("SELECT count(*) FROM v8_result WHERE row_change_attribution='BUYBACK_POLICY_EFFECT'")
    counts["rows_attributed_to_buyback_policy"] = int(q.fetchone()[0])
    q.execute("SELECT count(DISTINCT security_id) FROM v8_result WHERE row_change_attribution='BUYBACK_POLICY_EFFECT'")
    counts["securities_with_buyback_policy_row_changes"] = int(q.fetchone()[0])
    if counts["rows_attributed_to_buyback_policy"] != totals["policy_changed_rows"]:
        raise ValueError("Buyback attribution count disagrees")

    q.execute("""SELECT count(*) FILTER(WHERE source_conflict) source_conflict_rows,
      count(*) FILTER(WHERE instrument_excluded) instrument_exclusion_rows,
      count(*) FILTER(WHERE identity_conflict) identity_conflict_rows,
      count(*) FILTER(WHERE protected_window) protected_rows,
      count(*) FILTER(WHERE official_adjustment_required) official_adjustment_rows,
      count(*) FILTER(WHERE action_quarantined) remaining_quarantined_rows FROM v8_result""")
    policy_invariants = dict(zip([d.name for d in q.description], map(int, q.fetchone())))
    source_category_conflicts = []
    for event in events:
        if event["stronger_event_conflict"] or event["discontinuity_conflict"]:
            source_category_conflicts.append({"symbol": event["symbol"], "source_ex_date": str(event["source_reported_ex_date"]),
                                             "stronger_event_conflict": event["stronger_event_conflict"],
                                             "discontinuity_conflict": event["discontinuity_conflict"]})

    v7 = parent
    manifest = {
        "dataset_version": V8, "dataset_tag": TAG,
        "parent_dataset_version": V7, "parent_dataset_fingerprint": V7_FP,
        "date_range": ["2015-01-01", str(ACCESS_END)],
        "development_accessible_through": str(ACCESS_END),
        "protected_range_policy_version": v7["protected_range_policy_version"],
        "protected_ranges": v7["protected_ranges"],
        "elective_corporate_action_policy_version": ELECTIVE_POLICY,
        "elective_corporate_action_policy_sha256": policy_sha,
        "techm_primary_evidence_sha256": evidence_sha,
        "techm_primary_evidence_references": evidence["evidence"],
        "v7_accessible_source_hashes": v7_accessible_hashes,
        "v7_mechanical_factor_count_accessible": v7_factor_count,
        "eligible_observation_rule_version": "V7_ELIGIBILITY_PLUS_ELECTIVE_BUYBACK_POLICY_V1",
        "input_hints_sha256": digest(sorted((h["observation_id"], h["action_type"], h["purpose_raw"], h["ex_date"], h["record_date"]) for h in hints)),
        "implementation_sha256": implementation_sha,
        "row_counts": counts,
        "yearly_buyback_policy_effect": yearly,
        "conflicts_with_other_event_categories": conflicts,
        "policy_invariants": policy_invariants,
        "delta_scope": {
            "changed_rows_attributable_only_to": "BUYBACK_POLICY_EFFECT",
            "unattributed_changes": unattributed,
            "forbidden_source_or_policy_field_changes": forbidden_delta_rows,
            "instrument_classification_changes": 0,
            "mechanical_factor_changes": 0,
            "identity_continuity_changes": 0,
            "unrelated_action_category_changes": 0,
            "protected_policy_changes": 0,
            "protected_rows_accessed": 0,
        },
        "integrity": {
            "raw_prices_changed": False, "v1_v7_mutated": False,
            "protected_data_accessed": False, "strategy_run": False,
            "paper_journal_touched": False, "production_prices_touched": False,
        },
        "fingerprint_inputs_sha256": input_fingerprint,
    }
    fingerprint = digest(manifest)
    q.execute("SELECT count(*) FILTER(WHERE development_research_eligible) FROM v8_source")
    v7_eligible = int(q.fetchone()[0])
    report = {
        "dataset_version": V8, "dataset_tag": TAG, "fingerprint": fingerprint,
        "parent_v7_fingerprint": V7_FP,
        "scope": "V7 guarded development rows through 2023-01-02 only; no protected or later data read/copied",
        "counts": counts,
        "development_eligible_delta": recovered_rows,
        "v7_accessible_development_eligible_rows": v7_eligible,
        "yearly_buyback_policy_effect": yearly,
        "buyback_hints": {"observations": buyback_hint_count, "unambiguous": len(raw_buyback_observations),
                           "canonical_events": canonical_buyback_event_count, "securities_affected": affected_securities,
                           "unresolved_events": unresolved_buyback_events},
        "event_category_conflicts": conflicts,
        "delta_scope": manifest["delta_scope"],
        "reproducibility": {"identical_second_materialization": None, "second_materialization_additions": 0},
    }
    return manifest, fingerprint, report, events


def build_once(properties):
    c = connect(properties)
    try:
        with c:
            with c.cursor() as q:
                q.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ")
                q.execute("SELECT pg_advisory_xact_lock(48150008)")
                q.execute("SET LOCAL work_mem='128MB'")
                parent = verify_parent(q)
                stats = load_accessible_source(q)
                policy = json.loads(POLICY_PATH.read_text())
                policy_sha = digest(policy)
                evidence, evidence_sha = techm_evidence()
                hints = fetch_hints(q)
                events, classified = prepare_events(q, hints, evidence, evidence_sha)
                build_result_temp(q, events, classified)
                implementation_sha = digest({
                    "builder": sha_file(pathlib.Path(__file__)),
                    "policy_module": sha_file(ROOT / "tools/ElectiveCorporateActionPolicyV1.py"),
                    "policy_json": sha_file(POLICY_PATH),
                    "evidence_json": sha_file(EVIDENCE_PATH),
                })
                input_fingerprint = digest({
                    "v7_manifest": V7_FP, "v7_accessible_hashes": {
                        "universe": query_hash(q, "SELECT * FROM v8_source ORDER BY trade_date,security_id"),
                        "prices": query_hash(q, "SELECT * FROM v8_prices ORDER BY trade_date,security_id"),
                    },
                    "hint_observation_ids": sorted(h["observation_id"] for h in hints),
                })
                expected, fingerprint, report, events = make_manifest_report(
                    q, parent, stats, hints, events, classified, evidence, evidence_sha, policy_sha,
                    implementation_sha, input_fingerprint)
                expected["eligibility_sha256"] = query_hash(q, "SELECT * FROM v8_result ORDER BY trade_date,security_id")
                expected["buyback_events_sha256"] = query_hash(q, "SELECT * FROM v8_buyback_event_stage ORDER BY event_id")
                fingerprint = digest(expected)
                report["fingerprint"] = fingerprint
                report["eligibility_sha256"] = expected["eligibility_sha256"]
                report["buyback_events_sha256"] = expected["buyback_events_sha256"]
                report["materialization_additions"] = 0

                q.execute("""CREATE TABLE IF NOT EXISTS historical_v8_dataset(
                  dataset_version text PRIMARY KEY,dataset_tag text NOT NULL CHECK(dataset_tag='DEVELOPMENT_ONLY'),
                  fingerprint text NOT NULL,manifest_json text NOT NULL,report_json text NOT NULL,created_at timestamptz NOT NULL DEFAULT now())""")
                q.execute("""CREATE TABLE IF NOT EXISTS historical_v8_buyback_event(
                  event_id text PRIMARY KEY,security_id uuid,symbol text NOT NULL,isin text,
                  normalized_purpose text NOT NULL,purpose_raw_representative text NOT NULL,
                  source_reported_ex_date date,source_original_ex_date date,record_date date,
                  event_status text NOT NULL,event_category text NOT NULL,
                  mechanical_effective_date date,portfolio_effect text NOT NULL,strategy_election text NOT NULL,
                  price_adjustment_factor text,share_multiplier text,quantity_change text,cash_movement text,realized_pnl text,
                  source_observation_ids text NOT NULL,source_observation_count integer NOT NULL,
                  source_observation_fingerprint text NOT NULL,mapping_reason text,evidence_reference_sha256 text,evidence_json text,
                  discontinuity_conflict boolean NOT NULL,stronger_event_conflict boolean NOT NULL)""")
                q.execute("CREATE TABLE IF NOT EXISTS historical_v8_eligibility AS SELECT * FROM v8_result WHERE false")
                q.execute("CREATE UNIQUE INDEX IF NOT EXISTS historical_v8_eligibility_pk ON historical_v8_eligibility(trade_date,security_id)")
                q.execute("SELECT fingerprint,manifest_json,report_json FROM historical_v8_dataset WHERE dataset_version=%s", (V8,))
                existing = q.fetchone()
                if existing:
                    if existing[0] != fingerprint or json.loads(existing[1]) != expected:
                        raise ValueError("Frozen V8 fingerprint/manifest differs from deterministic rematerialization")
                    if query_hash(q, "SELECT * FROM historical_v8_eligibility WHERE dataset_version='"+V8+"' ORDER BY trade_date,security_id") != expected["eligibility_sha256"]:
                        raise ValueError("Persisted V8 eligibility rows changed")
                    if query_hash(q, "SELECT * FROM historical_v8_buyback_event ORDER BY event_id") != expected["buyback_events_sha256"]:
                        raise ValueError("Persisted V8 event rows changed")
                    report = json.loads(existing[2])
                    report["idempotent_skip"] = True
                    report["second_materialization_additions"] = 0
                    return expected, fingerprint, report, True

                q.execute("""INSERT INTO historical_v8_dataset(dataset_version,dataset_tag,fingerprint,manifest_json,report_json)
                  VALUES(%s,%s,%s,%s,%s)""", (V8, TAG, fingerprint, canonical(expected), canonical(report)))
                q.execute("""INSERT INTO historical_v8_buyback_event SELECT * FROM v8_buyback_event_stage ORDER BY event_id""")
                q.execute("""INSERT INTO historical_v8_eligibility SELECT * FROM v8_result ORDER BY trade_date,security_id""")
                install_reader_and_freeze(q)
                q.execute("SELECT count(*) FROM historical_v8_eligibility WHERE dataset_version=%s", (V8,))
                if q.fetchone()[0] != expected["row_counts"]["eligibility_rows"]:
                    raise ValueError("Persisted V8 eligibility count mismatch")
                q.execute("SELECT count(*) FROM historical_v8_buyback_event")
                if q.fetchone()[0] != expected["row_counts"]["canonical_buyback_events"]:
                    raise ValueError("Persisted V8 buyback event count mismatch")
                return expected, fingerprint, report, False
    finally:
        c.close()


def install_reader_and_freeze(q):
    q.execute("""CREATE OR REPLACE VIEW nse_free_development_v8_universe WITH(security_barrier=true) AS
      SELECT * FROM historical_v8_eligibility WHERE dataset_version='NSE-FREE-DEV-2015-2026-V8' AND NOT protected_window AND trade_date<='2023-01-02'""")
    q.execute("""CREATE OR REPLACE VIEW nse_free_development_v8_prices WITH(security_barrier=true) AS
      SELECT * FROM nse_free_development_v7_prices WHERE trade_date<='2023-01-02'""")
    q.execute("""CREATE OR REPLACE VIEW nse_free_development_v8_factors WITH(security_barrier=true) AS
      SELECT * FROM nse_free_development_v7_factors WHERE ex_date<='2023-01-02'""")
    q.execute("""CREATE OR REPLACE VIEW nse_free_development_v8_manifest WITH(security_barrier=true) AS
      SELECT dataset_version,dataset_tag,fingerprint,manifest_json FROM historical_v8_dataset WHERE dataset_version='NSE-FREE-DEV-2015-2026-V8'""")
    q.execute("""DO $$ BEGIN IF NOT EXISTS(SELECT 1 FROM pg_roles WHERE rolname='nse_free_dev_v8_reader') THEN
      CREATE ROLE nse_free_dev_v8_reader NOLOGIN NOINHERIT NOBYPASSRLS; END IF; END $$""")
    q.execute("GRANT USAGE ON SCHEMA public TO nse_free_dev_v8_reader")
    q.execute("GRANT SELECT ON nse_free_development_v8_universe,nse_free_development_v8_prices,nse_free_development_v8_factors,nse_free_development_v8_manifest TO nse_free_dev_v8_reader")
    for table in ("historical_v8_dataset", "historical_v8_eligibility", "historical_v8_buyback_event"):
        q.execute("SELECT has_table_privilege('nse_free_dev_v8_reader',%s,'SELECT')", (table,))
        if q.fetchone()[0]:
            raise ValueError("V8 reader has direct base-table access: " + table)
    q.execute("""CREATE OR REPLACE FUNCTION historical_v8_no_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
      BEGIN RAISE EXCEPTION 'Frozen V8 is immutable'; END $$""")
    for table in ("historical_v8_dataset", "historical_v8_eligibility", "historical_v8_buyback_event"):
        q.execute(f"DROP TRIGGER IF EXISTS {table}_v8_frozen ON {table}")
        q.execute(f"DROP TRIGGER IF EXISTS {table}_v8_frozen_truncate ON {table}")
        q.execute(f"CREATE TRIGGER {table}_v8_frozen BEFORE INSERT OR UPDATE OR DELETE ON {table} FOR EACH ROW EXECUTE FUNCTION historical_v8_no_mutation()")
        q.execute(f"CREATE TRIGGER {table}_v8_frozen_truncate BEFORE TRUNCATE ON {table} FOR EACH STATEMENT EXECUTE FUNCTION historical_v8_no_mutation()")


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--db-properties", default=str(ROOT / "src/main/resources/application.properties"))
    p.add_argument("--report", default=str(REPORT_PATH))
    p.add_argument("--manifest", default=str(MANIFEST_PATH))
    a = p.parse_args()
    expected, fingerprint, report, idempotent = build_once(a.db_properties)
    # Keep the deterministic V8 manifest in a distinct immutable file.
    mpath = pathlib.Path(a.manifest)
    if mpath.exists():
        if json.loads(mpath.read_text()) != expected:
            raise ValueError("Existing local V8 manifest differs; refusing to overwrite")
    else:
        mpath.write_text(json.dumps(expected, indent=2, sort_keys=True, default=str) + "\n")
    report["idempotent_skip"] = idempotent
    report["second_materialization_additions"] = 0 if idempotent else None
    report["fingerprint"] = fingerprint
    pathlib.Path(a.report).write_text(json.dumps(report, indent=2, sort_keys=True, default=str) + "\n")
    print(json.dumps({"dataset_version": V8, "fingerprint": fingerprint,
                      "idempotent_skip": idempotent, "report": report}, indent=2, sort_keys=True, default=str))


if __name__ == "__main__":
    main()
