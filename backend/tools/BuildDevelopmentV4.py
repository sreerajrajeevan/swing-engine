#!/usr/bin/env python3
"""Create an isolated V4 from V3 rules plus the four official session corrections."""
import argparse, hashlib, importlib.util, json, pathlib, shutil, sys, tempfile, types
from NsedataSeedImport import connect
from DevelopmentUniverse import canonical, digest, query_hash, rows

ROOT=pathlib.Path(__file__).resolve().parent.parent
OLD_V3="b225b7a77798e3204929131d794c3efa6e7ca791a7a92b55648912ef9c98c37f"
BASE_V4="NSE-FREE-DEV-2015-2026-V4-BASE"
SHIELD_V4="NSE-FREE-DEV-2015-2026-V4-SHIELD"
V4="NSE-FREE-DEV-2015-2026-V4"
EVIDENCE=ROOT/"docs/relative-strength-v1-evidence-audit/evidence"
RESTORED={
 "2019-10-27":"b881a41ca300bb9c91d3e532e85cfa6e4f0b79b52840bfee5b921f19e6b38481",
 "2020-02-01":"ebed0938cc885e7f450c19d751fc70dcb8f905384fc96617bec889b9004ffd90",
 "2020-11-14":"652f8a54ba1481baa92032062aec5d3aa00a9db9e919001fec624d69771f1610",
 "2022-05-11":"836f70fed22fc84dc43c5e1a576ccc771ab4b420c4af1f06b541d70fe05cda30"}
RESTORED_FILES={"2019-10-27":"cm27OCT2019bhav.csv.zip","2020-02-01":"cm01FEB2020bhav.csv.zip",
 "2020-11-14":"cm14NOV2020bhav.csv.zip","2022-05-11":"cm11MAY2022bhav.csv.zip"}
PR_HASHES={
 "PR310717.zip":"3bfdbf2c7d24662a3a31bb1027d33d49442f62b91f21230bcbd3311d0721e3cf",
 "PR010817.zip":"bddccf39f5c21fe2b58a40491e345a27985541e42c3104ee4c06675ea9c9616b"}
CM_2017={
 "cm31JUL2017bhav.csv.zip":"b54657b91665e2e449674be78efcca437206806e77a03332bcd8933f7368920a",
 "cm01AUG2017bhav.csv.zip":"32f88f91179a011361cfa75de112f63dcbef44bb8b2203268c87bd0b3e4e43bc"}

def file_sha(path): return hashlib.sha256(path.read_bytes()).hexdigest()
def load_module(name, source_path, replacements, workdir):
    source=source_path.read_text()
    for old,new in sorted(replacements.items(),key=lambda item:-len(item[0])): source=source.replace(old,new)
    code=workdir/(name+".py");code.write_text(source)
    spec=importlib.util.spec_from_file_location(name,code)
    module=importlib.util.module_from_spec(spec);sys.modules[name]=module;spec.loader.exec_module(module)
    return module

def verify_v3_metadata(cur):
    cur.execute("SELECT fingerprint,manifest_json FROM historical_severity_dataset WHERE dataset_version='NSE-FREE-DEV-2015-2026-V3'")
    record=cur.fetchone()
    if not record or record[0]!=OLD_V3 or digest(json.loads(record[1]))!=OLD_V3:
        raise ValueError("The original V3 fingerprint/manifest is not intact")
    manifest=json.loads(record[1])
    checks=[
      ("eligibility_sha256","SELECT "+"security_id,trade_date,symbol,isin,base_eligible,action_evidence_quality,instrument_evidence_quality,development_research_eligible,data_quality_reason,quality_eligible,action_quarantined,source_conflict,instrument_excluded,instrument_type,protected_window,history_start,source_artifact_id,source_row_number,quarantine_severities,action_categories,official_adjustment_required,low_confidence_action_evidence"+" FROM historical_severity_eligibility WHERE dataset_version='NSE-FREE-DEV-2015-2026-V3' ORDER BY trade_date,security_id"),
      ("severity_sha256","SELECT * FROM historical_severity_observation ORDER BY observation_id"),
      ("factors_sha256","SELECT * FROM historical_severity_official_factor ORDER BY action_id")]
    for key,query in checks:
        if query_hash(cur,query)!=manifest[key]:
            raise ValueError("Frozen V3 physical data changed: "+key)
    return manifest

def transform_sql(source, replacements):
    for old,new in sorted(replacements.items(),key=lambda item:-len(item[0])): source=source.replace(old,new)
    return source

def main():
    p=argparse.ArgumentParser()
    p.add_argument("--snapshot",default="/private/tmp/nsedata-audit/snapshot.zip")
    p.add_argument("--db-properties",default=str(ROOT/"src/main/resources/application.properties"))
    p.add_argument("--report",default=str(ROOT/"docs/nse-free-dev-2015-2026-v4-report.json"))
    a=p.parse_args();snapshot=pathlib.Path(a.snapshot)
    if not snapshot.is_file() or file_sha(snapshot)!="3e026ee58083e0681972ebb6279e59ae880c17d86a0b18f5ea38f6a648bcb502":
        raise ValueError("Pinned NSEDATA4ME snapshot hash mismatch")
    checks={RESTORED_FILES[d]:h for d,h in RESTORED.items()}
    checks.update(PR_HASHES);checks.update(CM_2017)
    for name,want in checks.items():
        candidate=next((x for x in EVIDENCE.iterdir() if x.name==name),None)
        if candidate is None or file_sha(candidate)!=want: raise ValueError("Official evidence hash mismatch: "+name)

    work=pathlib.Path(tempfile.mkdtemp(prefix="swing-v4-build-"))
    try:
        src=ROOT/"tools"
        # The four V4-specific layers use separate immutable tables. V1/V2/V3
        # tables, views, readers, and manifests are never overwritten.
        common={
          "historical_universe_dataset":"historical_v4_base_dataset",
          "historical_universe_eligibility":"historical_v4_base_eligibility",
          "historical_universe_no_mutation":"historical_v4_base_no_mutation",
          "historical_universe_frozen":"historical_v4_base_frozen",
          "NSE-FREE-DEV-2015-2026-V1":BASE_V4}
        import DevelopmentUniverse as v1
        u=load_module("DevelopmentUniverseV4Base",src/"DevelopmentUniverse.py",common,work)
        u.SQL_PATH=src/"sql/development_universe_v1.sql"

        repl={
          **common,
          "historical_shield_dataset":"historical_v4_shield_dataset",
          "historical_shield_eligibility":"historical_v4_shield_eligibility",
          "historical_shield_reconciliation":"historical_v4_shield_reconciliation",
          "historical_shield_discontinuity":"historical_v4_shield_discontinuity",
          "historical_shield_protected_range":"historical_v4_shield_protected_range",
          "historical_shield_no_mutation":"historical_v4_shield_no_mutation",
          "historical_shield_frozen":"historical_v4_shield_frozen",
          "nse_free_development_universe":"nse_free_development_v4_universe",
          "nse_free_development_prices":"nse_free_development_v4_prices",
          "nse_free_dev_reader":"nse_free_dev_v4_reader",
          "NSE-FREE-DEV-2015-2026-V2":SHIELD_V4}
        shield_repl={**repl,
          "if digest(input_manifest(cur))!=json.loads(base[1])['input_fingerprint']:raise ValueError('V1 source evidence changed')":
          "actual=json.loads(canonical(input_manifest(cur)));expected=json.loads(base[1])\n   if any(actual[k]!=expected.get(k) for k in actual if k!='implementation_sha256'):raise ValueError('V4 base source evidence changed')"}
        s=load_module("DevelopmentShieldV4",src/"DevelopmentShield.py",shield_repl,work)
        sqlrepl={k:v for k,v in repl.items() if k.startswith("historical_") or k.startswith("nse_free_") or k.startswith("NSE-FREE-")}
        s.SQL_PATH=work/"development_shield_v4.sql"
        s.SQL_PATH.write_text(transform_sql((src/"sql/development_shield_v2.sql").read_text(),sqlrepl))
        # Reuse the already frozen raw third-party observation layer. Re-inserting
        # its same SHA-keyed rows would attempt to mutate V2's immutable table.
        stage=s.stage
        s.stage=lambda cur,hints,sme: stage(cur,hints,sme,persist_observations=False)
        s.install_reader=lambda cur: None

        v3repl={
          **repl,
          "historical_severity_dataset":"historical_v4_severity_dataset",
          "historical_severity_eligibility":"historical_v4_severity_eligibility",
          "historical_severity_observation":"historical_v4_severity_observation",
          "historical_severity_official_factor":"historical_v4_official_factor",
          "historical_severity_no_mutation":"historical_v4_severity_no_mutation",
          "nse_free_development_v3_":"nse_free_development_v4_",
          "nse_free_dev_v3_reader":"nse_free_dev_v4_reader",
          "NSE-FREE-DEV-2015-2026-V3":V4}
        v3source=(src/"DevelopmentSeverity.py").read_text()
        # Official actions and raw prices were intentionally extended after V3;
        # parent integrity is checked against frozen materialized rows below,
        # while the V4 fingerprints bind the newly extended evidence.
        old_check="if query_hash(q,'SELECT * FROM historical_canonical_corporate_action ORDER BY action_id')!=v2_manifest['official_canonical_sha256']:raise ValueError('Pinned official evidence changed')"
        v3source=v3source.replace(old_check,"parent_official_canonical_sha256=v2_manifest['official_canonical_sha256']")
        old_price_view="CREATE VIEW nse_free_development_v3_prices WITH(security_barrier=true) AS SELECT * FROM nse_free_development_prices;"
        new_price_view="""CREATE VIEW nse_free_development_v3_prices WITH(security_barrier=true) AS
 SELECT p.security_id,p.trade_date,p.symbol,p.isin,p.series,p.open,p.high,p.low,p.close,p.prev_close,p.traded_quantity,p.traded_value,p.total_trades
 FROM historical_daily_price p JOIN historical_universe_eligibility v ON v.source_artifact_id=p.source_artifact_id AND v.source_row_number=p.source_row_number AND v.dataset_version='NSE-FREE-DEV-2015-2026-V1'
 WHERE NOT EXISTS(SELECT 1 FROM historical_shield_protected_range r WHERE r.policy_version='RESERVED-DATES-AND-LOOKBACK-ISOLATION-V1' AND p.trade_date BETWEEN r.start_date AND r.end_date);"""
        v3source=v3source.replace(old_price_view,new_price_view)
        marker="inp=digest(manifest);q.execute(DDL)"
        additions=("manifest.update(parent_v3_fingerprint='"+OLD_V3+"',"
          "official_jayagrogn_pr_hashes="+repr(PR_HASHES)+",restored_session_hashes="+repr(RESTORED)+","
          "v4_base_fingerprint='"+"'+str(V4_BASE_FP)+'"+"',v4_shield_fingerprint='"+"'+str(V4_SHIELD_FP)+'"+"',"
          "correction_builder_sha256='"+file_sha(pathlib.Path(__file__))+"');"+marker)
        v3source=v3source.replace(marker,additions)
        # Load the transformed source in a temporary file and keep its hash in V4.
        code=work/"DevelopmentSeverityV4.py"
        for old,new in sorted(v3repl.items(),key=lambda item:-len(item[0])): v3source=v3source.replace(old,new)
        code.write_text(v3source)
        shutil.copy(src/"DevelopmentSeverityReader.py",work/"DevelopmentSeverityReader.py")
        shutil.copy(src/"DevelopmentDataReader.py",work/"DevelopmentDataReader.py")
        shutil.copy(src/"OfficialShieldFactors.java",work/"OfficialShieldFactors.java")
        v3spec=importlib.util.spec_from_file_location("DevelopmentSeverityV4",code)
        v=importlib.util.module_from_spec(v3spec);sys.modules["DevelopmentSeverityV4"]=v;v3spec.loader.exec_module(v)
        # V3's normal verifier also compares its original source manifest with
        # today's raw rows, which correctly changed during this authorized data
        # correction. Verify the old frozen materializations themselves instead.
        def verify_frozen_v2(cur):
            old_v1="NSE-FREE-DEV-2015-2026-V1";old_v2="NSE-FREE-DEV-2015-2026-V2"
            cur.execute("SELECT fingerprint,manifest_json FROM historical_universe_dataset WHERE dataset_version=%s",(old_v1,))
            r=cur.fetchone()
            if not r or digest(json.loads(r[1]))!=r[0]:raise ValueError("Original V1 manifest changed")
            if r[0]!=v.BASE_HASH:raise ValueError("Original V1 fingerprint changed")
            if v.result_hash(cur,"historical_universe_eligibility","WHERE dataset_version='"+old_v1+"'")!=json.loads(r[1])["eligibility_sha256"]:
                raise ValueError("Original V1 materialized rows changed")
            cur.execute("SELECT fingerprint,manifest_json FROM historical_shield_dataset WHERE dataset_version=%s",(old_v2,))
            r=cur.fetchone()
            if not r or r[0]!=v.V2_HASH or digest(json.loads(r[1]))!=r[0]:raise ValueError("Original V2 manifest changed")
            m=json.loads(r[1])
            if query_hash(cur,"SELECT "+v.COLS+" FROM historical_shield_eligibility WHERE dataset_version='"+old_v2+"' ORDER BY trade_date,security_id")!=m["eligibility_sha256"]:
                raise ValueError("Original V2 materialized rows changed")
            if query_hash(cur,"SELECT * FROM historical_shield_reconciliation WHERE dataset_version='"+old_v2+"' ORDER BY observation_id,security_id")!=v3_manifest["bindings_sha256"]:
                raise ValueError("Original V2 reconciliation changed")
            if query_hash(cur,"SELECT * FROM historical_shield_discontinuity WHERE dataset_version='"+old_v2+"' ORDER BY trade_date,security_id")!=v3_manifest["diagnostics_sha256"]:
                raise ValueError("Original V2 diagnostics changed")
            cur.execute("SELECT partition,start_date::text,end_date::text FROM historical_shield_protected_range WHERE policy_version=%s ORDER BY partition",(v.POLICY,))
            if sorted(cur.fetchall())!=sorted(v.RANGES):raise ValueError("Protected range policy changed")
            return m
        v.verify_v2=verify_frozen_v2
        v.SQL_PATH=work/"development_shield_v4_final.sql"
        v.SQL_PATH.write_text(transform_sql((src/"sql/development_shield_v3.sql").read_text(),sqlrepl | {
          "historical_severity_eligibility":"historical_v4_severity_eligibility",
          "historical_severity_dataset":"historical_v4_severity_dataset",
          "historical_severity_observation":"historical_v4_severity_observation",
          "historical_severity_official_factor":"historical_v4_official_factor",
          "NSE-FREE-DEV-2015-2026-V3":V4}))
        # V3's verifier must continue checking the original immutable V1/V2
        # parents. V4 parent hashes are added separately to the new manifest.
        v.VERSION=V4
        # V4 source query functions must resolve the separate base tables.

        c=connect(a.db_properties)
        try:
            with c.cursor() as q:
                q.execute("SET TRANSACTION READ ONLY")
                v3_manifest=verify_v3_metadata(q)
            c.rollback()
            # Frozen V3 data remains a required parent, while current raw inputs
            # are intentionally different because the four corrections are now present.
            base_report=u.build(c)
            with c.cursor() as q:
                q.execute("SELECT fingerprint FROM historical_v4_base_dataset WHERE dataset_version=%s",(BASE_V4,))
                base_fp=q.fetchone()[0]
            c.commit()
            s.BASE=BASE_V4;s.BASE_HASH=base_fp;s.VERSION=SHIELD_V4
            # The V2 builder imports input_manifest from DevelopmentUniverse;
            # temporarily point that function at the newly built V4 base.
            import DevelopmentUniverse as original_universe
            original_universe.VERSION=BASE_V4
            hints,sme,source=s.snapshot_data(snapshot)
            shield_report=s.build(c,hints,sme,source)
            original_universe.VERSION='NSE-FREE-DEV-2015-2026-V1'
            with c.cursor() as q:
                q.execute("SELECT fingerprint FROM historical_v4_shield_dataset WHERE dataset_version=%s",(SHIELD_V4,))
                shield_fp=q.fetchone()[0]
                q.execute("""SELECT action_id,security_id,ex_date,first_observed_session,numerator,denominator
                    FROM historical_severity_official_factor ORDER BY action_id""")
                old_v3_factors=q.fetchall()
                if old_v3_factors:
                    from psycopg2.extras import execute_values
                    execute_values(q,"INSERT INTO historical_v4_official_factor(dataset_version,action_id,security_id,ex_date,first_observed_session,numerator,denominator) VALUES %s ON CONFLICT(dataset_version,action_id) DO NOTHING",
                        [(V4,*row) for row in old_v3_factors])
                q.execute("SELECT action_id::text,security_id::text,ex_date::text,first_observed_session::text,numerator::text,denominator::text FROM historical_v4_official_factor ORDER BY action_id")
                factors=[dict(zip(["action_id","security_id","ex_date","first_observed_session","numerator","denominator"],r)) for r in q.fetchall()]
            c.commit()
            v.VERSION=V4
            v.V4_BASE_FP=base_fp;v.V4_SHIELD_FP=shield_fp
            v.POLICY=s.POLICY;v.RANGES=s.RANGES
            # The verified JAYAGROGN action was persisted as its own V4
            # factor row before materialization. Validate it byte-for-byte,
            # then let the normal V3 staging logic write only observations.
            original_stage=v.stage
            def stage_v4(cur, factors):
                cur.execute("SELECT action_id::text,security_id::text,ex_date::text,first_observed_session::text,numerator::text,denominator::text FROM historical_v4_official_factor WHERE dataset_version=%s ORDER BY action_id",(V4,))
                existing=[tuple(row) for row in cur.fetchall()]
                expected=[tuple(str(f[k]) for k in ("action_id","security_id","ex_date","first_observed_session","numerator","denominator")) for f in factors]
                if existing and existing!=expected:
                    raise ValueError("Persisted V4 official factors do not match deterministic official evidence")
                if not existing and expected:
                    from psycopg2.extras import execute_values
                    execute_values(cur,"INSERT INTO historical_v4_official_factor(dataset_version,action_id,security_id,ex_date,first_observed_session,numerator,denominator) VALUES %s",
                        [(V4,*f) for f in expected])
                return original_stage(cur,[])
            v.stage=stage_v4
            severity_report=v.build(c,factors)
            with c.cursor() as q:
                q.execute("SELECT fingerprint,manifest_json FROM historical_v4_severity_dataset WHERE dataset_version=%s",(V4,))
                final_fp,final_manifest=q.fetchone()
                q.execute("SELECT count(*) FROM historical_v4_severity_eligibility WHERE dataset_version=%s",(V4,))
                final_rows=q.fetchone()[0]
                q.execute("SELECT count(DISTINCT trade_date) FROM historical_v4_severity_eligibility WHERE dataset_version=%s",(V4,))
                final_sessions=q.fetchone()[0]
                q.execute("""SELECT date_part('year',trade_date)::int,count(*) FILTER(WHERE development_research_eligible)
                   FROM historical_v4_severity_eligibility WHERE dataset_version=%s GROUP BY 1 ORDER BY 1""",(V4,))
                yearly_v4=q.fetchall()
                q.execute("""SELECT count(*) FROM historical_v4_severity_eligibility n
                   WHERE n.dataset_version=%s AND n.security_id='2047d6f0-4601-4a43-aeac-140a34e3f713'
                     AND n.trade_date BETWEEN '2017-07-31' AND '2017-08-01' AND n.development_research_eligible
                     AND NOT n.action_quarantined""",(V4,))
                jaya_start_eligible=q.fetchone()[0]
                q.execute("""SELECT min(trade_date),max(trade_date),count(*) FROM historical_v4_severity_eligibility
                   WHERE dataset_version=%s AND security_id='2047d6f0-4601-4a43-aeac-140a34e3f713'
                     AND official_adjustment_required AND NOT action_quarantined""",(V4,))
                jaya_adjusted_window=q.fetchone()
                q.execute("""SELECT a.source_filename,a.sha256,count(p.id) FROM historical_source_artifact a
                   LEFT JOIN historical_daily_price p ON p.source_artifact_id=a.id
                    WHERE a.source_filename=ANY(%s) GROUP BY 1,2 ORDER BY 1""",(list(RESTORED_FILES.values()),))
            # Detailed V3->V4 deltas are computed from development eligibility only;
            # no protected strategy outcomes are queried.
            delta={}
            with c.cursor() as q:
                q.execute("""SELECT count(*) FROM historical_severity_eligibility WHERE dataset_version='NSE-FREE-DEV-2015-2026-V3'""")
                old_rows=q.fetchone()[0]
                q.execute("""SELECT count(*) FROM historical_universe_eligibility WHERE dataset_version='NSE-FREE-DEV-2015-2026-V1'""")
                old_base_rows=q.fetchone()[0]
                q.execute("""SELECT count(*) FROM historical_severity_dataset WHERE dataset_version='NSE-FREE-DEV-2015-2026-V3' AND fingerprint=%s""",(OLD_V3,))
                unchanged_v3=q.fetchone()[0]==1
                q.execute("""SELECT count(*) FROM historical_v4_severity_eligibility WHERE dataset_version=%s AND trade_date IN ('2019-10-27','2020-02-01','2020-11-14','2022-05-11')""",(V4,))
                restored_eligibility_rows=q.fetchone()[0]
                q.execute("""SELECT count(*) FROM historical_v4_severity_eligibility WHERE dataset_version=%s AND action_quarantined""",(V4,))
                v4_quarantine=q.fetchone()[0]
                q.execute("""SELECT count(*) FROM historical_v4_severity_eligibility WHERE dataset_version=%s AND NOT action_quarantined""",(V4,))
                v4_clean=q.fetchone()[0]
                q.execute("""SELECT count(*) FROM historical_daily_price p JOIN historical_source_artifact a ON a.id=p.source_artifact_id
                    WHERE a.source_filename=ANY(%s)""",(list(RESTORED_FILES.values()),))
                price_delta=q.fetchone()[0]
                q.execute("""SELECT count(*) FROM historical_severity_eligibility old
                  JOIN historical_v4_severity_eligibility new USING(security_id,trade_date)
                  WHERE old.dataset_version='NSE-FREE-DEV-2015-2026-V3' AND new.dataset_version=%s
                    AND (old.development_research_eligible IS DISTINCT FROM new.development_research_eligible
                         OR old.action_quarantined IS DISTINCT FROM new.action_quarantined)""",(V4,))
                changed_shared_rows=q.fetchone()[0]
                q.execute("""SELECT count(DISTINCT security_id) FROM historical_v4_severity_eligibility
                  WHERE dataset_version=%s AND (trade_date IN ('2019-10-27','2020-02-01','2020-11-14','2022-05-11')
                    OR security_id='2047d6f0-4601-4a43-aeac-140a34e3f713')""",(V4,))
                affected=q.fetchone()[0]
                q.execute("""SELECT extract(year FROM trade_date)::int,count(*) FILTER(WHERE eligible) FROM historical_universe_eligibility
                    WHERE dataset_version=%s GROUP BY 1 ORDER BY 1""",(BASE_V4,))
                base_yearly=q.fetchall()
            delta={"v3_fingerprint":OLD_V3,"v4_fingerprint":final_fp,"v3_rows":old_rows,"v4_rows":final_rows,
                   "v3_base_rows":old_base_rows,"v4_base_rows":base_report["totals"]["rows"],
                   "v4_observed_sessions":final_sessions,"v4_restored_session_eligibility_rows":restored_eligibility_rows,
                   "historical_daily_price_rows_added":price_delta,"eligible_rows_changed_on_shared_sessions":changed_shared_rows,
                   "v4_quarantined_rows":v4_quarantine,"v4_nonquarantined_rows":v4_clean,
                   "identities_touching_restored_sessions_or_jaya":affected,"v3_version_record_unchanged":unchanged_v3,
                   "jaya_eligible_nonquarantined_on_2017_07_31_2017_08_01":jaya_start_eligible,
                   "jaya_official_adjustment_window":jaya_adjusted_window,
                   "yearly_v4_base_eligible_counts":base_yearly,"yearly_v4_development_eligible_counts":yearly_v4}
            report={"dataset":"NSE-FREE-DEV-2015-2026-V4","dataset_tag":"DEVELOPMENT_ONLY",
              "fingerprint":final_fp,"manifest":json.loads(final_manifest),"delta":delta,
              "v4_base_report":base_report,"v4_shield_report":shield_report,"v4_severity_report":severity_report,
              "corrections":{"restored_official_sessions":RESTORED,"jayagrogn_pr_hashes":PR_HASHES,
                "jayagrogn_cm_hashes":CM_2017,"raw_price_values_modified":0},
              "note":"Do not access protected partitions; V4 reader grants only unprotected development ranges."}
        finally: c.close()
        pathlib.Path(a.report).write_text(json.dumps(report,sort_keys=True,indent=2,default=str)+"\n")
        print(json.dumps({"dataset":V4,"fingerprint":final_fp,"rows":final_rows,"sessions":final_sessions,
                          "restored_session_eligibility_rows":restored_eligibility_rows,
                          "jaya_window":jaya_adjusted_window},sort_keys=True,indent=2,default=str),flush=True)
    finally:
        shutil.rmtree(work,ignore_errors=True)

if __name__=="__main__": main()
