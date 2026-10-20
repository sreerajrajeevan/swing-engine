#!/usr/bin/env python3
"""Isolated, development-only historical universe materialization and freeze."""
import argparse, hashlib, json, pathlib, sys
from datetime import date
from decimal import Decimal
from NsedataSeedImport import connect, COMMIT

VERSION='NSE-FREE-DEV-2015-2026-V1'
TAG='DEVELOPMENT_ONLY'
START='2015-01-01'; END='2026-09-23'
RULE='PIT-UNIVERSE-OBS253-TURNOVER126-MIDRANK-V1'
CA_RULE='IMMUTABLE-PR-ASOF-WINDOW253-CONSERVATIVE-V1'
SQL_PATH=pathlib.Path(__file__).parent/'sql/development_universe_v1.sql'
DDL='''
CREATE TABLE IF NOT EXISTS historical_universe_dataset(
 dataset_version text PRIMARY KEY, dataset_tag text NOT NULL CHECK(dataset_tag='DEVELOPMENT_ONLY'),
 frozen_at timestamptz NOT NULL DEFAULT now(), fingerprint varchar(64) NOT NULL,
 manifest_json text NOT NULL, report_json text NOT NULL);
CREATE TABLE IF NOT EXISTS historical_universe_eligibility(
 dataset_version text NOT NULL REFERENCES historical_universe_dataset(dataset_version),
 security_id uuid NOT NULL,trade_date date NOT NULL,symbol text NOT NULL,series text NOT NULL,isin text,
 eligible boolean NOT NULL,classification text NOT NULL,history_observation_count bigint NOT NULL,
 avg_turnover126 numeric,turnover_percentile numeric,source_quality text NOT NULL,
 corporate_action_clean boolean NOT NULL,exclusion_reason text,
 excluded_etf boolean NOT NULL,excluded_sme boolean NOT NULL,identity_conflict boolean NOT NULL,
 action_quarantine boolean NOT NULL,source_artifact_id uuid NOT NULL,source_row_number bigint NOT NULL,
 PRIMARY KEY(dataset_version,security_id,trade_date));
'''

FREEZE_GUARD='''CREATE OR REPLACE FUNCTION historical_universe_no_mutation() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'Frozen development universe is immutable'; END $$;
   DROP TRIGGER IF EXISTS historical_universe_frozen ON historical_universe_eligibility;
   CREATE TRIGGER historical_universe_frozen BEFORE INSERT OR UPDATE OR DELETE ON historical_universe_eligibility FOR EACH ROW EXECUTE FUNCTION historical_universe_no_mutation();
   DROP TRIGGER IF EXISTS historical_universe_manifest_frozen ON historical_universe_dataset;
   CREATE TRIGGER historical_universe_manifest_frozen BEFORE UPDATE OR DELETE ON historical_universe_dataset FOR EACH ROW EXECUTE FUNCTION historical_universe_no_mutation();
DROP TRIGGER IF EXISTS historical_universe_truncate_frozen ON historical_universe_eligibility;
CREATE TRIGGER historical_universe_truncate_frozen BEFORE TRUNCATE ON historical_universe_eligibility FOR EACH STATEMENT EXECUTE FUNCTION historical_universe_no_mutation();
DROP TRIGGER IF EXISTS historical_universe_manifest_truncate_frozen ON historical_universe_dataset;
CREATE TRIGGER historical_universe_manifest_truncate_frozen BEFORE TRUNCATE ON historical_universe_dataset FOR EACH STATEMENT EXECUTE FUNCTION historical_universe_no_mutation();
'''

def canonical(value):
 return json.dumps(value,sort_keys=True,separators=(',',':'),default=str)
def digest(value):return hashlib.sha256(canonical(value).encode()).hexdigest()
class HashWriter:
 def __init__(self):self.hash=hashlib.sha256()
 def write(self,chunk):
  self.hash.update(chunk.encode() if isinstance(chunk,str) else chunk)
 def hexdigest(self):return self.hash.hexdigest()
def query_hash(cur,query):
 w=HashWriter();cur.copy_expert('COPY ('+query+') TO STDOUT WITH (FORMAT CSV)',w);return w.hexdigest()
def rows(cur,query,parameters=None):
 cur.execute(query,parameters);names=[d.name for d in cur.description]
 return [dict(zip(names,r)) for r in cur.fetchall()]

def quarantined_identity(raw,trade_date):
 try:value=json.loads(raw)
 except (ValueError,TypeError) as e:raise ValueError('Unparseable identity quarantine requires manual reconciliation') from e
 symbol=value.get('symbol') or value.get('SYMBOL')
 isin=value.get('isin') or value.get('ISIN')
 day=trade_date or value.get('date') or value.get('tradeDate')
 if not symbol or not day:raise ValueError('Identity quarantine has no causal symbol/date evidence')
 return str(symbol),str(isin) if isin else None,str(day)

def stage_identity_quarantines(cur):
 cur.execute('CREATE TEMP TABLE universe_quarantined_identities(symbol text,isin text,conflict_from date) ON COMMIT DROP')
 cur.execute("SELECT trade_date,convert_from(lo_get(raw_row),'UTF8') FROM historical_import_quarantine WHERE issue_code ~* '(IDENTITY|MAPPING|ISIN_CONFLICT)' AND (trade_date IS NULL OR trade_date<='2026-09-23')")
 records=[quarantined_identity(raw,day) for day,raw in cur.fetchall()]
 if records:cur.executemany('INSERT INTO universe_quarantined_identities VALUES(%s,%s,%s)',records)

def input_manifest(cur):
 cur.execute('SELECT pinned_commit,snapshot_sha256,manifest_sha256,manifest_json FROM historical_seed_snapshot')
 seeds=cur.fetchall()
 if len(seeds)!=1 or seeds[0][0]!=COMMIT:raise ValueError('Exactly the pinned Phase 4A snapshot is required')
 if hashlib.sha256(seeds[0][3].encode()).hexdigest()!=seeds[0][2]:raise ValueError('Pinned seed manifest integrity failed')
 seed=json.loads(seeds[0][3])

 price_hash=query_hash(cur,"""SELECT p.security_id,p.trade_date,p.symbol,p.series,p.isin,p.open,p.high,p.low,p.close,
 p.prev_close,p.traded_quantity,p.traded_value,p.total_trades,a.source_type,a.sha256,p.source_row_number
 FROM historical_daily_price p JOIN historical_source_artifact a ON a.id=p.source_artifact_id
 WHERE p.trade_date BETWEEN '2015-01-01' AND '2026-09-23'
 ORDER BY p.trade_date,p.security_id,a.sha256,p.source_row_number""")
 instrument_hash=query_hash(cur,"SELECT symbol,series,observed_on,classification,source_artifact_id,source_row_number FROM historical_instrument_classification_observation WHERE observed_on<='2026-09-23' ORDER BY observed_on,symbol,source_artifact_id,source_row_number")
 action_hash=query_hash(cur,"SELECT symbol,series,archive_session_date,ex_date,record_date,purpose_raw,action_key,source_artifact_id,source_row_number FROM historical_corporate_action_observation WHERE archive_session_date<='2026-09-23' ORDER BY archive_session_date,symbol,source_artifact_id,source_row_number")
 # All quarantine evidence is frozen, including excluded rows absent from prices.
 quarantine_hash=query_hash(cur,"SELECT trade_date,issue_code,source_artifact_id,source_row_number,CASE WHEN issue_code ~* '(IDENTITY|MAPPING|ISIN_CONFLICT)' THEN convert_from(lo_get(raw_row),'UTF8') END FROM historical_import_quarantine ORDER BY source_artifact_id,source_row_number")
 official=rows(cur,"SELECT source_filename,trade_date,sha256,format_version,source_type FROM historical_source_artifact WHERE source_type IN ('NSE_CM_BHAVCOPY','PR_ZIP') ORDER BY sha256")
 return {'dataset_version':VERSION,'dataset_tag':TAG,'date_range':[START,END],
 'source_repository':'ancap97/NSEDATA4ME','source_commit':COMMIT,'snapshot_sha256':seeds[0][1],
 'seed_manifest_sha256':seeds[0][2],'official_anchor_hashes':seed.get('official_anchors',[]),
 'official_artifacts':official,'eligibility_rule_version':RULE,'corporate_action_rule_version':CA_RULE,
 'implementation_sha256':hashlib.sha256(pathlib.Path(__file__).read_bytes()+SQL_PATH.read_bytes()).hexdigest(),
 'input_hashes':{'raw_price_fields':price_hash,'instrument_observations':instrument_hash,'raw_action_observations':action_hash,'import_quarantines':quarantine_hash},
 'history_policy':'253 valid EQ observations inclusive, trailing 126 available-session turnover, no calendar gap synthesis',
 'classification_policy':'official observations available through t, candidate classification only',
 'corporate_action_policy':'known raw PR events quarantine affected 253-observation windows, including mechanical events; no factors generated',
 'limitations':['Incomplete official instrument and corporate-action coverage; absence of evidence does not prove ordinary equity or clean adjusted momentum.',
 'Segmentation IDs are conservative observed symbol/ISIN identities, not verified legal issuer continuity.',
 'Observed sessions, not an independently verified complete NSE calendar.',
 'This dataset cannot be used for protected/final validation or represented as an unbiased complete historical listing universe.']}

RESULT_COLUMNS='security_id,trade_date,symbol,series,isin,eligible,classification,history_observation_count,avg_turnover126,turnover_percentile,source_quality,corporate_action_clean,exclusion_reason,excluded_etf,excluded_sme,identity_conflict,action_quarantine,source_artifact_id,source_row_number'
def result_hash(cur,table,where=''):
 return query_hash(cur,'SELECT '+RESULT_COLUMNS+' FROM '+table+' '+where+' ORDER BY trade_date,security_id')

def coverage(cur):
 totals=rows(cur,"""SELECT count(*) rows,count(DISTINCT trade_date) sessions,count(DISTINCT security_id) securities,
 count(DISTINCT security_id) FILTER(WHERE classification='ORDINARY_EQUITY_CANDIDATE') candidate_securities,
 count(DISTINCT security_id) FILTER(WHERE eligible) ever_eligible_securities,
 count(*) FILTER(WHERE eligible) eligible_rows,count(*) FILTER(WHERE excluded_etf) excluded_etf_rows,
 count(*) FILTER(WHERE excluded_sme) excluded_sme_rows,
 count(*) FILTER(WHERE history_observation_count<253 AND classification='ORDINARY_EQUITY_CANDIDATE') insufficient_history_rows,
 count(*) FILTER(WHERE exclusion_reason='BOTTOM_LIQUIDITY_DECILE') bottom_liquidity_decile_rows,
 count(*) FILTER(WHERE action_quarantine) corporate_action_quarantine_rows,
 count(*) FILTER(WHERE identity_conflict) identity_exclusion_rows,
 min(trade_date) first_session,max(trade_date) last_session FROM universe_result""")[0]
 yearly=rows(cur,"""WITH sizes AS(SELECT trade_date,count(*) FILTER(WHERE eligible) n FROM universe_result GROUP BY trade_date)
 SELECT extract(year FROM trade_date)::int AS "year",count(*) sessions,min(n) min_eligible,
 percentile_cont(0.5) WITHIN GROUP(ORDER BY n) median_eligible,max(n) max_eligible FROM sizes GROUP BY 1 ORDER BY 1""")
 sources=rows(cur,"SELECT source_quality,count(*) rows,count(*) FILTER(WHERE eligible) eligible_rows FROM universe_result GROUP BY 1 ORDER BY 1")
 reasons=rows(cur,"SELECT coalesce(exclusion_reason,'ELIGIBLE') reason,count(*) rows FROM universe_result GROUP BY 1 ORDER BY 1")
 cur.execute("SELECT report_json FROM historical_seed_snapshot");seed_import=json.loads(cur.fetchone()[0])
 totals['upstream_SME_rows_not_imported']=seed_import.get('import',seed_import).get('SME_exclusions')
 totals['upstream_official_ETF_SME_rows_not_imported']=seed_import.get('import',seed_import).get('official_ETF_SME_exclusions')
 return {'totals':totals,'yearly':yearly,'source_breakdown':sources,'exclusions':reasons}

def build(conn):
 with conn:
  with conn.cursor() as cur:
   cur.execute('SET TRANSACTION ISOLATION LEVEL REPEATABLE READ')
   cur.execute('SELECT pg_advisory_xact_lock(48150002)')
   cur.execute("SET LOCAL work_mem='128MB'")
   cur.execute(DDL)
   print('Fingerprinting immutable input evidence',flush=True)
   manifest=input_manifest(cur);input_fingerprint=digest(manifest)
   cur.execute('SELECT fingerprint,manifest_json,report_json FROM historical_universe_dataset WHERE dataset_version=%s',(VERSION,));previous=cur.fetchone()
   if previous:
    old=json.loads(previous[1])
    if digest(old)!=previous[0]:raise ValueError('Frozen manifest fingerprint changed')
    if old['input_fingerprint']!=input_fingerprint:raise ValueError('Frozen input changed; V1 is immutable. Use an explicitly new reviewed version.')
    if result_hash(cur,'historical_universe_eligibility',"WHERE dataset_version='"+VERSION+"'")!=old['eligibility_sha256']:raise ValueError('Frozen eligibility rows changed')
    return dict(json.loads(previous[2]),idempotent_skip=True,rows_added=0)
   print('Building causal windows and cross-sectional liquidity ranks',flush=True)
   stage_identity_quarantines(cur)
   cur.execute(SQL_PATH.read_text(),{'start':START,'end':END})
   report=coverage(cur);manifest['input_fingerprint']=input_fingerprint
   manifest['eligibility_sha256']=result_hash(cur,'universe_result');manifest['row_counts']=report['totals']
   fingerprint=digest(manifest);report.update(dataset_version=VERSION,dataset_tag=TAG,fingerprint=fingerprint,idempotent_skip=False,rows_added=report['totals']['rows'])
   cur.execute('INSERT INTO historical_universe_dataset(dataset_version,dataset_tag,fingerprint,manifest_json,report_json) VALUES(%s,%s,%s,%s,%s)',(VERSION,TAG,fingerprint,canonical(manifest),canonical(report)))
   cur.execute('INSERT INTO historical_universe_eligibility SELECT %s,'+RESULT_COLUMNS+' FROM universe_result',(VERSION,))
   # Frozen rows are append-only even if application code later attempts mutation.
   cur.execute(FREEZE_GUARD)
   return report

def main():
 parser=argparse.ArgumentParser(description=__doc__)
 parser.add_argument('--db-properties',default='src/main/resources/application.properties')
 parser.add_argument('--report',required=True)
 args=parser.parse_args();conn=connect(args.db_properties)
 try:report=build(conn)
 finally:conn.close()
 pathlib.Path(args.report).write_text(json.dumps(report,sort_keys=True,indent=2,default=str)+'\n')
 print(json.dumps(report,sort_keys=True,indent=2,default=str))
if __name__=='__main__':main()
