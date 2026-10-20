#!/usr/bin/env python3
"""Persist the exact validated JAYAGROGN 2017 official action as V4 evidence."""
import csv, hashlib, json, pathlib, sys, uuid
from datetime import date
sys.path.insert(0, str(pathlib.Path(__file__).parent))
from NsedataSeedImport import connect
from psycopg2.extras import register_uuid

H={"PR310717.zip":"3bfdbf2c7d24662a3a31bb1027d33d49442f62b91f21230bcbd3311d0721e3cf",
   "PR010817.zip":"bddccf39f5c21fe2b58a40491e345a27985541e42c3104ee4c06675ea9c9616b",
   "cm31JUL2017bhav.csv.zip":"b54657b91665e2e449674be78efcca437206806e77a03332bcd8933f7368920a",
   "cm01AUG2017bhav.csv.zip":"32f88f91179a011361cfa75de112f63dcbef44bb8b2203268c87bd0b3e4e43bc"}
S,I="JAYAGROGN","INE785A01026"; EX=date(2017,8,1); REC=date(2017,8,2)

def sha(b): return hashlib.sha256(b).hexdigest()
def main():
 c=connect("src/main/resources/application.properties"); register_uuid(conn_or_curs=c); report={}
 try:
  with c:
   with c.cursor() as q:
    q.execute("SELECT source_filename,sha256 FROM historical_source_artifact WHERE source_filename=ANY(%s)",(list(H),))
    if dict(q.fetchall())!=H: raise ValueError("Pinned official archive hashes mismatch")
    q.execute("""SELECT o.id,o.archive_session_date,o.series,o.symbol,o.record_date,o.book_closure_start_date,
       o.book_closure_end_date,o.ex_date,o.no_delivery_start_date,o.no_delivery_end_date,o.purpose_raw,a.source_filename,a.sha256
       FROM historical_corporate_action_observation o JOIN historical_source_artifact a ON a.id=o.source_artifact_id
       WHERE o.symbol=%s AND o.ex_date=%s AND a.source_filename=ANY(%s) ORDER BY o.archive_session_date,o.series""",
       (S,EX,["PR310717.zip","PR010817.zip"]))
    obs=q.fetchall()
    if len(obs)!=4 or {r[2] for r in obs}!={"EQ","BE"}: raise ValueError("Expected four official EQ/BE PR observations")
    if any(r[12]!=H[r[11]] for r in obs) or any(r[10]!=obs[0][10] for r in obs): raise ValueError("PR provenance/PURPOSE conflict")
    if obs[0][10].strip().upper()!="BONUS 1:1": raise ValueError("PURPOSE is not exact BONUS 1:1")
    if any(r[3:11]!=obs[0][3:11] for r in obs): raise ValueError("Action details differ across observations")
    # Official CM rows remain import-quarantine evidence because immutable price rows
    # already hold third-party bars for those symbol/session keys.
    q.execute("""SELECT q.trade_date,a.source_filename,a.sha256,convert_from(lo_get(q.raw_row),'UTF8')
       FROM historical_import_quarantine q JOIN historical_source_artifact a ON a.id=q.source_artifact_id
       WHERE a.source_filename=ANY(%s) AND q.trade_date IN (%s,%s)
       AND convert_from(lo_get(q.raw_row),'UTF8') LIKE %s ORDER BY q.trade_date""",
       (["cm31JUL2017bhav.csv.zip","cm01AUG2017bhav.csv.zip"],date(2017,7,31),EX,S+",%"))
    bars=q.fetchall(); raw={}
    if len(bars)!=2: raise ValueError("Expected one official pre-event and one ex-date row")
    for d,fn,digest,record in bars:
     if digest!=H[fn]: raise ValueError("Official CM SHA mismatch")
     cells=next(csv.reader([record]))
     if cells[:2]!=[S,"EQ"] or cells[12]!=I: raise ValueError("Official CM row symbol/series/ISIN mismatch")
     raw[d.isoformat()]=cells
    q.execute("SELECT DISTINCT security_id FROM historical_daily_price WHERE symbol=%s AND isin=%s AND series='EQ'",(S,I))
    ids=[r[0] for r in q.fetchall()]
    if len(ids)!=1: raise ValueError("Symbol/ISIN continuity does not resolve to one securityId")
    security=ids[0]; first=min(r[1] for r in obs); last=max(r[1] for r in obs); purpose=obs[0][10]
    keytext="\x1f".join([S,EX.isoformat(),REC.isoformat(),"null","null","null","null","BONUS 1:1"])
    key=sha(keytext.encode()); action=uuid.uuid5(uuid.NAMESPACE_URL,"nse-canonical-action:"+key)
    expected=(action,security,"BONUS",EX,REC,first,last,purpose,"CONFIRMED",4,1,1,"MECHANICAL_ADJUSTABLE")
    q.execute("""SELECT action_id,security_id,action_type,ex_date,record_date,first_observed_session,last_observed_session,
       purpose_raw_representative,canonical_status,source_observation_count,bonus_new_shares,bonus_existing_shares,adjustment_eligibility
       FROM historical_canonical_corporate_action WHERE canonical_key=%s""",(key,)); old=q.fetchone()
    if old and old!=expected: raise ValueError("Conflicting canonical event already exists")
    if not old:
     q.execute("""INSERT INTO historical_canonical_corporate_action
       (action_id,canonical_key,security_id,resolution_reason,sufficient_price_evidence,symbol,action_type,ex_date,record_date,
        first_observed_session,last_observed_session,purpose_raw_representative,canonical_status,source_observation_count,
        bonus_new_shares,bonus_existing_shares,adjustment_eligibility)
       VALUES(%s,%s,%s,NULL,true,%s,'BONUS',%s,%s,%s,%s,%s,'CONFIRMED',4,1,1,'MECHANICAL_ADJUSTABLE')""",
       (action,key,security,S,EX,REC,first,last,purpose))
    q.executemany("INSERT INTO historical_canonical_action_evidence(action_id,observation_id) VALUES(%s,%s) ON CONFLICT DO NOTHING",[(action,r[0]) for r in obs])
    q.execute("INSERT INTO historical_canonical_action_component(action_id,component_type,operanda,operandb,component_index) VALUES(%s,'BONUS',1,1,0) ON CONFLICT DO NOTHING",(action,))
    q.execute("""CREATE TABLE IF NOT EXISTS historical_v4_official_factor(dataset_version text NOT NULL,action_id uuid NOT NULL,
       security_id uuid NOT NULL,ex_date date NOT NULL,first_observed_session date NOT NULL,numerator numeric NOT NULL,
       denominator numeric NOT NULL CHECK(denominator>0),PRIMARY KEY(dataset_version,action_id))""")
    q.execute("""INSERT INTO historical_v4_official_factor VALUES('NSE-FREE-DEV-2015-2026-V4',%s,%s,%s,%s,1,2)
       ON CONFLICT(dataset_version,action_id) DO NOTHING""",(action,security,EX,first))
    q.execute("SELECT count(*) FROM historical_canonical_action_evidence WHERE action_id=%s",(action,))
    if q.fetchone()[0]!=4: raise ValueError("Canonical action link set is incomplete")
    audit_id=uuid.uuid5(uuid.NAMESPACE_URL,"nse-jayagrogn-2016-claim-audit")
    q.execute("""CREATE TABLE IF NOT EXISTS historical_v4_action_audit(action_id uuid PRIMARY KEY,classification text NOT NULL,evidence_json text NOT NULL)""")
    q.execute("""INSERT INTO historical_v4_action_audit VALUES(%s,'REJECTED_NO_OFFICIAL_EVIDENCE',%s)
       ON CONFLICT(action_id) DO NOTHING""",(audit_id,json.dumps({"symbol":S,"claims":["2016-11-23 bonus","2016-12-13 split"],
       "official_pr_evidence":"unavailable","effect":"audit only"},sort_keys=True)))
    report={"action_id":str(action),"canonical_key":key,"security_id":str(security),"raw_observations":4,
      "status":"CONFIRMED","ratio":"BONUS 1:1","first_observed":first.isoformat(),"last_observed":last.isoformat(),
      "ex_date":EX.isoformat(),"historical_price_factor":"1/2","share_multiplier":"2","price_rows_modified":0,
      "official_prices":{d:{"open":r[2],"high":r[3],"low":r[4],"close":r[5],"prev_close":r[7],"isin":r[12]}
                         for d,r in sorted(raw.items())}}
 finally: c.close()
 print(json.dumps(report,indent=2,sort_keys=True))
if __name__=="__main__":main()
