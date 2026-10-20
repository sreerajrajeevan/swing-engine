#!/usr/bin/env python3
"""Read-only V5 repeat-materialization and accessible-coverage audit."""
import argparse, json, pathlib, sys

sys.path.insert(0, str(pathlib.Path(__file__).parent))
import BuildDevelopmentV5 as build
from DevelopmentUniverse import canonical, digest, query_hash, rows
from NsedataSeedImport import connect


def hash_recalculated_result(q):
    cols = build.V3_COLUMNS + ",history_observation_count,avg_turnover126,turnover_percentile,source_quality,classification,excluded_etf,excluded_sme,"
    temp_cols = cols + "v1_identity_conflict AS identity_conflict,v1_action_quarantine AS base_action_quarantine,restored_session"
    return query_hash(q, f"SELECT {temp_cols} FROM v5_result ORDER BY trade_date,security_id")


def accessible_yearly(q):
    return rows(q, """WITH daily AS (
      SELECT v5.trade_date,extract(year FROM v5.trade_date)::int yr,
        count(*) FILTER(WHERE old.base_eligible) v3_base,
        count(*) FILTER(WHERE old.quality_eligible) v3_quality,
        count(*) FILTER(WHERE old.development_research_eligible) v3_development,
        count(*) FILTER(WHERE v5.base_eligible) v5_base,
        count(*) FILTER(WHERE v5.quality_eligible) v5_quality,
        count(*) FILTER(WHERE v5.development_research_eligible) v5_development
      FROM historical_v5_eligibility v5
      LEFT JOIN historical_severity_eligibility old ON old.dataset_version='NSE-FREE-DEV-2015-2026-V3'
        AND old.security_id=v5.security_id AND old.trade_date=v5.trade_date
      WHERE v5.dataset_version='NSE-FREE-DEV-2015-2026-V5' AND NOT v5.protected_window
      GROUP BY v5.trade_date
    ) SELECT yr,count(*) accessible_sessions,
      percentile_cont(0.5) WITHIN GROUP(ORDER BY v3_base) v3_base_eligible_median,
      percentile_cont(0.5) WITHIN GROUP(ORDER BY v5_base) v5_base_eligible_median,
      percentile_cont(0.5) WITHIN GROUP(ORDER BY v3_quality) v3_quality_eligible_median,
      percentile_cont(0.5) WITHIN GROUP(ORDER BY v5_quality) v5_quality_eligible_median,
      percentile_cont(0.5) WITHIN GROUP(ORDER BY v3_development) v3_development_eligible_median,
      percentile_cont(0.5) WITHIN GROUP(ORDER BY v5_development) v5_development_eligible_median
      FROM daily GROUP BY yr ORDER BY yr""")


def quarantine_delta(q):
    return rows(q, """SELECT
      count(*) FILTER(WHERE old.security_id IS NOT NULL AND NOT old.action_quarantined AND v5.action_quarantined) added_on_shared_rows,
      count(*) FILTER(WHERE old.security_id IS NOT NULL AND old.action_quarantined AND NOT v5.action_quarantined) removed_on_shared_rows,
      count(*) FILTER(WHERE old.security_id IS NULL AND v5.action_quarantined) quarantined_restored_rows,
      count(*) FILTER(WHERE old.security_id IS NULL AND NOT v5.action_quarantined) clean_restored_rows
      FROM historical_v5_eligibility v5 LEFT JOIN historical_severity_eligibility old
        ON old.dataset_version='NSE-FREE-DEV-2015-2026-V3' AND old.security_id=v5.security_id AND old.trade_date=v5.trade_date
      WHERE v5.dataset_version='NSE-FREE-DEV-2015-2026-V5' AND NOT v5.protected_window""")


def jayagrogn_state(q):
    summary = rows(q, """SELECT count(*) rows,
      count(*) FILTER(WHERE development_research_eligible) development_research_eligible_rows,
      count(*) FILTER(WHERE action_quarantined) quarantined_rows,
      array_agg(DISTINCT data_quality_reason) FILTER(WHERE NOT development_research_eligible) ineligible_reasons
      FROM historical_v5_eligibility WHERE dataset_version='NSE-FREE-DEV-2015-2026-V5'
        AND security_id=%s AND trade_date BETWEEN '2017-08-01' AND '2018-08-03'""", (build.JAYA_SECURITY,))[0]
    around = rows(q, """SELECT trade_date::text,base_eligible,development_research_eligible,action_quarantined,
      official_adjustment_required,data_quality_reason,action_evidence_quality
      FROM historical_v5_eligibility WHERE dataset_version='NSE-FREE-DEV-2015-2026-V5'
       AND security_id=%s AND trade_date IN ('2017-07-31','2017-08-01','2018-08-03') ORDER BY trade_date""", (build.JAYA_SECURITY,))
    return {"affected_253_session_window":summary,"event_dates_and_window_end":around}


def run(args):
    selected = build.targeted_pr_rows(args.evidence_dir)
    conn = connect(args.db_properties)
    try:
        # PostgreSQL marks CREATE TEMP TABLE as a write. This verifier only
        # invokes temporary materialization/audit functions and explicitly
        # rolls the transaction back before returning; publish_v5 is never called.
        conn.set_session(isolation_level="REPEATABLE READ", readonly=False, autocommit=False)
        with conn:
            with conn.cursor() as q:
                q.execute("SELECT fingerprint,manifest_json,report_json,frozen_at::text FROM historical_v5_dataset WHERE dataset_version=%s", (build.V5,))
                stored = q.fetchone()
                if not stored:
                    raise ValueError("Frozen V5 artifact is missing")
                frozen_fingerprint, manifest_text, report_text, frozen_at = stored
                manifest = json.loads(manifest_text)
                if digest(manifest) != frozen_fingerprint or frozen_fingerprint != "47cc134b497c90d4396f3fb33dfeda8b0e69aec05d5af88b91d89e9ce0299676":
                    raise ValueError("Stored V5 fingerprint/manifest validation failed")
                if manifest["parent_v3_fingerprint"] != build.V3_FP or manifest["v4_fingerprint_audit_supersession_only"] != build.V4_FP:
                    raise ValueError("V5 parent/audit lineage differs from the frozen request")

                v3_manifest, _, source_rows = build.verify_inputs(q, selected)
                build.build_sql(q)
                attribution = build.audit_deltas(q)
                eligibility_hash = hash_recalculated_result(q)
                if eligibility_hash != manifest["eligibility_sha256"]:
                    raise ValueError("Read-only rerun eligibility fingerprint differs from frozen V5")

                q.execute("SELECT count(*),count(DISTINCT trade_date),count(*) FILTER(WHERE base_eligible),count(*) FILTER(WHERE quality_eligible),count(*) FILTER(WHERE development_research_eligible),count(DISTINCT security_id) FILTER(WHERE development_research_eligible),count(*) FILTER(WHERE instrument_excluded),count(*) FILTER(WHERE action_quarantined) FROM v5_result")
                totals=q.fetchone()
                if list(map(int,totals)) != [manifest["eligibility_row_count"],manifest["session_count"],manifest["base_eligible_row_count"],manifest["quality_eligible_row_count"],manifest["development_eligible_row_count"],manifest["development_eligible_security_count"],manifest["instrument_excluded_row_count"],manifest["action_quarantined_row_count"]]:
                    raise ValueError("Read-only rerun materialized counts differ from V5 manifest")
                if attribution != manifest["attribution_counts"]:
                    raise ValueError("Read-only rerun delta attribution differs from V5 manifest")

                q.execute("""SELECT
                  (SELECT count(*) FROM historical_v5_eligibility WHERE dataset_version=%s),
                  (SELECT count(*) FROM historical_v5_price_patch),
                  (SELECT count(*) FROM historical_v5_targeted_pr_patch WHERE dataset_version=%s),
                  (SELECT count(*) FROM historical_v5_official_factor WHERE dataset_version=%s),
                  (SELECT count(*) FROM historical_v5_row_attribution WHERE dataset_version=%s)""",(build.V5,build.V5,build.V5,build.V5))
                persisted_values=list(map(int,q.fetchone()))
                if [persisted_values[i] for i in (0,1,2,4)] != [manifest["eligibility_row_count"],manifest["price_rows_added"],4,sum(attribution.values())]:
                    raise ValueError("Persisted V5 row counts disagree with the manifest")

                q.execute("SELECT count(*),count(DISTINCT action_id) FROM v5_official_factor")
                factor_rows,factor_actions=map(int,q.fetchone())
                if persisted_values[3] != factor_rows or factor_rows != factor_actions:
                    raise ValueError("Persisted V5 factor IDs are not unique")
                q.execute("SELECT count(*) FROM historical_canonical_corporate_action")
                canonical_actions=q.fetchone()[0]
                if canonical_actions != manifest["canonical_action_count"]:
                    raise ValueError("Canonical action count differs from the frozen manifest")
                price_cols="id,security_id,trade_date,symbol,series,isin,open,high,low,close,last,prev_close,traded_quantity,traded_value,total_trades,source_artifact_id,source_row_number,raw_source_values,seed_source_values,source_storage_key"
                price_hash=query_hash(q,f"SELECT {price_cols} FROM historical_v5_price_patch ORDER BY trade_date,security_id")
                factor_hash=query_hash(q,"SELECT action_id,security_id,ex_date,first_observed_session,numerator,denominator FROM v5_official_factor ORDER BY action_id")
                patch_hash=query_hash(q,f"SELECT archive_filename,archive_sha256,archive_session_date,member_filename,member_sha256,source_row_number,raw_row,row_sha256,observation_fingerprint,symbol,series,resolved_isin,ex_date,purpose_raw,observation_id,action_id FROM historical_v5_targeted_pr_patch WHERE dataset_version='{build.V5}' ORDER BY archive_filename,series,source_row_number")
                attribution_hash=query_hash(q,"SELECT security_id,trade_date,attribution,coalesce(session_effect,false) AS session_effect,coalesce(jaya_effect,false) AS jayagrogn_action_effect FROM v5_attribution ORDER BY trade_date,security_id")
                hashes={"eligibility_sha256":eligibility_hash,"price_patch_sha256":price_hash,
                        "official_factor_sha256":factor_hash,"targeted_pr_patch_sha256":patch_hash,
                        "row_attribution_sha256":attribution_hash}
                for name,value in hashes.items():
                    if value != manifest[name]:
                        raise ValueError(f"Recomputed V5 {name} differs from frozen manifest")
                compact=[{k:r[k] for k in ("archive_filename","archive_sha256","archive_session_date","member_filename","member_sha256","source_row_number","row_sha256","observation_fingerprint","observation_id","series")} for r in selected]
                if compact != manifest["selected_bc_observation_hashes"]:
                    raise ValueError("Selected raw BC evidence hashes differ from the frozen manifest")
                scope=build.rows(q,"""SELECT
                  count(*) FILTER(WHERE old.security_id IS NOT NULL AND (base.excluded_etf IS DISTINCT FROM v5.excluded_etf OR base.excluded_sme IS DISTINCT FROM v5.excluded_sme)) etf_sme_changes,
                  count(*) FILTER(WHERE old.security_id IS NOT NULL AND (old.instrument_excluded IS DISTINCT FROM v5.instrument_excluded OR old.instrument_type IS DISTINCT FROM v5.instrument_type)) instrument_changes
                  FROM v5_result v5
                  JOIN historical_severity_eligibility old ON old.dataset_version=%s AND old.security_id=v5.security_id AND old.trade_date=v5.trade_date
                  JOIN historical_universe_eligibility base ON base.dataset_version='NSE-FREE-DEV-2015-2026-V1'
                    AND base.security_id=v5.security_id AND base.trade_date=v5.trade_date""",(build.V3,))[0]

                candidate=manifest.copy()
                candidate.update(hashes)
                candidate["attribution_counts"]=attribution
                candidate["session_count"]=int(totals[1]);candidate["price_row_count"]=int(totals[0])
                candidate["eligibility_row_count"]=int(totals[0]);candidate["base_eligible_row_count"]=int(totals[2])
                candidate["quality_eligible_row_count"]=int(totals[3]);candidate["development_eligible_row_count"]=int(totals[4])
                candidate["development_eligible_security_count"]=int(totals[5]);candidate["instrument_excluded_row_count"]=int(totals[6])
                candidate["action_quarantined_row_count"]=int(totals[7]);candidate["canonical_action_count"]=int(canonical_actions)
                candidate.pop("input_sha256",None);candidate["input_sha256"]=digest(candidate)
                candidate_fingerprint=digest(candidate)
                if candidate != manifest or candidate_fingerprint != frozen_fingerprint:
                    raise ValueError("Reconstructed V5 manifest/fingerprint differs from frozen artifact")
                audit={"dataset_version":build.V5,"frozen_at":frozen_at,"fingerprint_run_1":frozen_fingerprint,
                  "fingerprint_run_2":candidate_fingerprint,"manifest_identical":True,"run_2_new_persistent_rows":0,
                  "run_2_mode":"TEMP_MATERIALIZATION_ROLLED_BACK; no frozen tables written",
                  "recomputed_hashes":hashes,"recomputed_attribution_counts":attribution,
                  "persisted_row_counts":persisted_values,"factor_rows":factor_rows,
                  "yearly_accessible_eligible_medians":accessible_yearly(q),
                  "quarantine_delta_v3_to_v5":quarantine_delta(q),"jayagrogn_eligibility":jayagrogn_state(q),
                  "scope_audit":{"shared_row_etf_sme_classification_changes":int(scope["etf_sme_changes"]),
                    "shared_row_instrument_changes":int(scope["instrument_changes"]),"v5_report":json.loads(report_text)["scope_audit"]},
                  "protected_policy_version":manifest["protected_range_policy_version"],
                  "protected_strategy_outcomes_inspected":False,"strategy_run":False,
                  "restored_source_artifacts":[dict(filename=r[0],sha256=r[1],rows=r[2],sessions=r[3],first_date=r[4],last_date=r[5]) for r in source_rows]}
                if scope["etf_sme_changes"] or scope["instrument_changes"]:
                    raise ValueError("Shared-row V5 instrument/ETF/SME policy changed")
                # Save to a sidecar audit only after the read-only DB transaction succeeds.
                # Discard temp materialization and guarantee that the verifier
                # cannot publish a second copy or alter any persistent table.
                conn.rollback()
                return audit
    finally:
        conn.close()


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--db-properties",default="src/main/resources/application.properties")
    p.add_argument("--evidence-dir",default="docs/relative-strength-v1-evidence-audit/evidence")
    p.add_argument("--output",default="docs/nse-free-dev-2015-2026-v5-reproducibility.json")
    args=p.parse_args()
    result=run(args)
    pathlib.Path(args.output).write_text(json.dumps(result,sort_keys=True,indent=2,default=str)+"\n")
    print(json.dumps(result,sort_keys=True,indent=2,default=str))


if __name__=="__main__": main()
