#!/usr/bin/env python3
"""Retrospective, development-only quality shield; no returns or trading logic."""
import argparse, csv, hashlib, io, json, pathlib, re, zipfile
from collections import Counter
from datetime import date
from decimal import Decimal
from NsedataSeedImport import connect, COMMIT, SNAPSHOT_SHA, sha
from DevelopmentUniverse import canonical, digest, query_hash, rows, result_hash

VERSION='NSE-FREE-DEV-2015-2026-V2'; BASE='NSE-FREE-DEV-2015-2026-V1'
BASE_HASH='ea6a3cbf3bd404a92c06e812d91c744437ab1c3cd378ce904868c7bd50b75a1f'
HINT_RULE='NSEDATA-RAW-ACTION-HINTS-V1'; INSTRUMENT_RULE='RAW-STRUCTURAL-INSTRUMENT-V1'
POLICY='RESERVED-DATES-AND-LOOKBACK-ISOLATION-V1'
SQL_PATH=pathlib.Path(__file__).parent/'sql/development_shield_v2.sql'
RANGES=[('CONFIRMATION_2023','2023-01-03','2023-12-29'),
 ('DEV_B','2024-10-30','2025-03-27'),('NEW_FORWARD','2025-03-28','2025-05-16'),
 ('NEW_HISTORICAL_HOLDOUT','2025-05-19','2025-06-30'),
 ('OLD_FORWARD_1','2025-11-12','2026-01-16'),('OLD_FORWARD_2','2026-01-19','2026-03-23'),
 ('OLD_EXTERNAL_VALIDATION','2026-03-24','2026-06-24'),('OLD_HOLDOUT','2026-06-25','2026-09-18')]

def protected(day):return any(a<=str(day)<=b for _,a,b in RANGES)
def protected_window(start,end):return any(str(start)<=b and str(end)>=a for _,a,b in RANGES)
def normalized_day(value):return value.date().isoformat() if hasattr(value,'date') else str(value)[:10] if value is not None else None

def mechanical_components(purpose):
 """Exact textual operands for reconciliation only. Never reads numeric factors."""
 text=re.sub(r'\s+',' ',(purpose or '').upper().replace('/-','')).strip()
 text=re.sub(r'FACE VALUE SPLIT(?: \(SUB-DIVISION\))? -? ?FROM RS ','FV SPLT FRM RS ',text)
 text=text.replace(' PER SHARE','').replace(' PER SHARE','')
 out=[]
 for part in text.split('/'):
  part=part.strip();bonus=re.fullmatch(r'BONUS (\d+)\s*:\s*(\d+)',part)
  split=re.fullmatch(r'(?:FV SPLT FRM RS |FV SPL )(\d+(?:\.\d+)?) TO (?:RS |RE )?(\d+(?:\.\d+)?)',part)
  if bonus:a,b=map(Decimal,bonus.groups());kind='BONUS'
  elif split:a,b=map(Decimal,split.groups());kind='SPLIT' if a>b else 'REVERSE_SPLIT'
  else:return []
  if a<=0 or b<=0 or (kind!='BONUS' and a==b):return []
  out.append((kind,str(a.normalize()),str(b.normalize())))
 return sorted(out)

def price_inferred_only(hint):
 return hint.get('upstream_source')=='price' or bool(re.search(r'PRICE[_ -]INFER',hint.get('purpose') or '',re.I))

def reconciliation(hint,official):
 # Only independently parsed exact purpose operands may be compared.
 if price_inferred_only(hint):return 'PRICE_INFERRED_DIAGNOSTIC_ONLY'
 if not official:return 'UNRESOLVED_HINT'
 parts=mechanical_components(hint['purpose'])
 if hint['type'] not in ('SPLIT','BONUS','CONSOLIDATION'):return 'UNRESOLVED_HINT'
 if not parts:return 'UNRESOLVED_HINT'
 supported=[a for a in official if a['canonical_status']=='CONFIRMED' and a['security_id'] and a['adjustment_eligibility']=='MECHANICAL_ADJUSTABLE']
 exact=[a for a in supported if mechanical_components(a['purpose_raw_representative'])==parts]
 if exact:return 'MATCHED_OFFICIAL'
 if any(mechanical_components(a['purpose_raw_representative']) for a in supported):return 'SOURCE_CONFLICT'
 return 'UNRESOLVED_HINT'

def instrument(symbol,isin,series):
 """Structural row evidence, not current membership or mutable master status."""
 symbol=(symbol or '').upper();isin=(isin or '').upper();series=(series or '').upper()
 if series in ('SM','ST'):return 'SME','RAW_SME_SERIES'
 if series in ('RR',):return 'REIT','RAW_REIT_SERIES'
 if series in ('IV',):return 'INVIT','RAW_INVIT_SERIES'
 if series in ('RE',) or (re.search(r'-RE\d*$',symbol) and isin.startswith('IN')):return 'RIGHTS_ENTITLEMENT','SYMBOL_AND_ISIN'
 if re.search(r'-PP\d*$',symbol) and isin.startswith('IN9'):return 'PARTLY_PAID','SYMBOL_AND_PARTLY_PAID_ISIN'
 if re.fullmatch(r'N\d+',series) or (re.search(r'[-_]NCD\d*$',symbol) and isin.startswith('IN')):return 'DEBT','RAW_SERIES_OR_EXPLICIT_NCD'
 if re.fullmatch(r'P\d+',series) or (re.search(r'[-_]PREF\d*$',symbol) and isin.startswith('IN')):return 'PREFERENCE','RAW_SERIES_OR_EXPLICIT_PREFERENCE'
 if symbol.endswith('INVIT') and isin.startswith('INE'):return 'INVIT','SYMBOL_AND_ISIN'
 if symbol.endswith('REIT') and isin.startswith('INE'):return 'REIT','SYMBOL_AND_ISIN'
 fund=re.search(r'ETF|BEES|LIQUID|GOLD|SILV|GILT|GSEC|NIFT|SENSEX|NIF|SENX|FUND|MON100|MOM100|MAFANG|MAHK|ICICIB22|NV20',symbol)
 if isin.startswith('INF') and fund:return 'ETF_OR_MUTUAL_FUND','FUND_SYMBOL_AND_ISIN_FAMILY'
 return 'ORDINARY_EQUITY_CANDIDATE','UNRESOLVED_FUND_FAMILY' if isin.startswith('INF') else 'CANDIDATE_RAW_EQ_ONLY'

DDL='''
CREATE TABLE IF NOT EXISTS historical_third_party_action_observation(
 observation_id text PRIMARY KEY,repository text NOT NULL,pinned_commit text NOT NULL,storage_key text,
 symbol text,isin text,ex_date date,record_date date,original_ex_date date,action_type text,purpose_raw text,
 ratio_details text,source_classification text NOT NULL,upstream_source text,source_path text NOT NULL,
 source_sha256 text NOT NULL,source_row_number bigint NOT NULL,snapshot_imported_at timestamptz NOT NULL DEFAULT now());
CREATE TABLE IF NOT EXISTS historical_shield_dataset(
 dataset_version text PRIMARY KEY,dataset_tag text NOT NULL CHECK(dataset_tag='DEVELOPMENT_ONLY'),
 fingerprint text NOT NULL,manifest_json text NOT NULL,report_json text NOT NULL,frozen_at timestamptz DEFAULT now());
CREATE TABLE IF NOT EXISTS historical_shield_eligibility(
 dataset_version text NOT NULL,security_id uuid NOT NULL,trade_date date NOT NULL,symbol text,isin text,
 base_eligible boolean NOT NULL,action_evidence_quality text NOT NULL,instrument_evidence_quality text NOT NULL,
 development_research_eligible boolean NOT NULL,data_quality_reason text,quality_eligible boolean NOT NULL,
 action_quarantined boolean NOT NULL,source_conflict boolean NOT NULL,instrument_excluded boolean NOT NULL,
 instrument_type text NOT NULL,protected_window boolean NOT NULL,history_start date,
 source_artifact_id uuid,source_row_number bigint,PRIMARY KEY(dataset_version,security_id,trade_date));
CREATE TABLE IF NOT EXISTS historical_shield_protected_range(
 policy_version text NOT NULL,partition text NOT NULL,start_date date NOT NULL,end_date date NOT NULL,
 PRIMARY KEY(policy_version,partition));
CREATE TABLE IF NOT EXISTS historical_shield_reconciliation(
 dataset_version text,observation_id text,security_id uuid,status text NOT NULL,official_action_id uuid,
 official_first_observed date,PRIMARY KEY(dataset_version,observation_id,security_id));
CREATE TABLE IF NOT EXISTS historical_shield_discontinuity(
 dataset_version text,security_id uuid,trade_date date,symbol text,prior_security_id uuid,
 prior_date date,prior_close numeric,raw_open numeric,raw_close numeric,open_ratio numeric,close_ratio numeric,
 mechanical_ratio_hint text,evidence_class text,PRIMARY KEY(dataset_version,security_id,trade_date));
'''

COLS='security_id,trade_date,symbol,isin,base_eligible,action_evidence_quality,instrument_evidence_quality,development_research_eligible,data_quality_reason,quality_eligible,action_quarantined,source_conflict,instrument_excluded,instrument_type,protected_window,history_start,source_artifact_id,source_row_number'

def snapshot_data(snapshot):
 import pyarrow.parquet as pq
 import pyarrow.compute as pc
 if sha(snapshot)!=SNAPSHOT_SHA:raise ValueError('Pinned snapshot hash failed')
 with zipfile.ZipFile(snapshot) as z:
  if z.comment.decode()!=COMMIT:raise ValueError('Pinned commit failed')
  action_path=next(n for n in z.namelist() if n.endswith('/data/actions/actions.parquet'))
  data=z.read(action_path);action_hash=hashlib.sha256(data).hexdigest()
  table=pq.read_table(io.BytesIO(data),columns=['key','symbol','ex_date','rec_date','type','purpose','source','hash','orig_ex_date'])
  hints=[]
  for n,r in enumerate(table.to_pylist(),1):
   day=normalized_day(r['ex_date']);orig=normalized_day(r['orig_ex_date'])
   if day and day>'2026-09-23':continue
   # Earlier hints retained as evidence; only overlapping imported windows affect rows.
   value={'key':r['key'],'symbol':r['symbol'],'ex_date':day,'record_date':normalized_day(r['rec_date']),
    'original_ex_date':orig,'type':r['type'],'purpose':r['purpose'],'upstream_source':r['source'],
    'source_row_number':n,'source_path':action_path,'source_sha256':action_hash}
   value['observation_id']=digest(value);hints.append(value)
  # Dated SM/ST raw observations, not symbol_master.is_sme or today's status.
  sme={};file_count=0
  for name in z.namelist():
   if '/data/store/' not in name or not name.endswith('.parquet'):continue
   raw=pq.read_table(io.BytesIO(z.read(name)),columns=['date','symbol','isin','series'])
   filtered=raw.filter(pc.is_in(raw['series'],value_set=__import__('pyarrow').array(['SM','ST'])))
   for r in filtered.to_pylist():
    day=normalized_day(r['date'])
    if day>'2026-09-23':continue
    key=(r['symbol'],r['isin']);sme.setdefault(key,set()).add(day)
   file_count+=1
   if file_count%1000==0:print('Audited structural raw files',file_count,flush=True)
 return hints,sme,{'actions_parquet':{'path':action_path,'sha256':action_hash},'structural_files':file_count,'snapshot_sha256':SNAPSHOT_SHA}

def stage(cur,hints,sme,persist_observations=True):
 cur.execute('CREATE TEMP TABLE shield_hints(observation_id text,key text,symbol text,ex_date date,original_ex_date date,action_type text,reconciliation text,official_action_id uuid,official_first_observed date) ON COMMIT DROP')
 official=rows(cur,'SELECT action_id,security_id,symbol,ex_date,canonical_status,adjustment_eligibility,purpose_raw_representative,first_observed_session FROM historical_canonical_corporate_action')
 indexed={}
 for a in official:indexed.setdefault((a['symbol'],str(a['ex_date'])),[]).append(a)
 records=[];statuses=Counter()
 for h in hints:
  candidates=indexed.get((h['symbol'],h['ex_date']),[])
  status=reconciliation(h,candidates);a=None
  if status=='MATCHED_OFFICIAL':a=next(a for a in candidates if a['canonical_status']=='CONFIRMED' and mechanical_components(a['purpose_raw_representative'])==mechanical_components(h['purpose']))
  if h['original_ex_date'] and h['ex_date']!=h['original_ex_date']:
   status=('SOURCE_CONFLICT' if candidates else 'UNRESOLVED_HINT') if not price_inferred_only(h) else 'PRICE_INFERRED_DIAGNOSTIC_ONLY';a=None
  statuses[status]+=1
  records.append((h['observation_id'],h['key'],h['symbol'],h['ex_date'],h['original_ex_date'],h['type'],status,str(a['action_id']) if a else None,a['first_observed_session'] if a else None))
  if persist_observations:
   cur.execute('''INSERT INTO historical_third_party_action_observation(observation_id,repository,pinned_commit,storage_key,symbol,isin,ex_date,record_date,original_ex_date,action_type,purpose_raw,ratio_details,source_classification,upstream_source,source_path,source_sha256,source_row_number)
   VALUES(%s,%s,%s,%s,%s,NULL,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s) ON CONFLICT DO NOTHING''',
   (h['observation_id'],'ancap97/NSEDATA4ME',COMMIT,h['key'],h['symbol'],h['ex_date'],h['record_date'],h['original_ex_date'],h['type'],h['purpose'],canonical(mechanical_components(h['purpose'])),'PRICE_INFERRED_DIAGNOSTIC_ONLY' if price_inferred_only(h) else 'THIRD_PARTY_ACTION_HINT',h['upstream_source'],h['source_path'],h['source_sha256'],h['source_row_number']))
 from psycopg2.extras import execute_values
 execute_values(cur,'INSERT INTO shield_hints VALUES %s',records)
 cur.execute('CREATE TEMP TABLE shield_sme(symbol text,isin text,observed_on date) ON COMMIT DROP')
 if sme:execute_values(cur,'INSERT INTO shield_sme VALUES %s',[(s,i,d) for (s,i),days in sorted(sme.items()) for d in sorted(days)])
 cur.execute('CREATE TEMP TABLE shield_types(symbol text,isin text,series text,instrument_type text,evidence text) ON COMMIT DROP')
 pairs=rows(cur,'SELECT DISTINCT symbol,isin,series FROM historical_universe_eligibility WHERE dataset_version=\''+BASE+'\'')
 classified=[(p['symbol'],p['isin'],p['series'],*instrument(p['symbol'],p['isin'],p['series'])) for p in pairs]
 execute_values(cur,'INSERT INTO shield_types VALUES %s',classified)
 cur.execute('CREATE INDEX ON shield_types(symbol,isin,series)');cur.execute('CREATE INDEX ON shield_sme(symbol,isin,observed_on)')
 return {'hint_reconciliation':dict(statuses),'hint_observations':len(hints),'structural_sme_pairs':len(sme),'structural_sme_observations':sum(len(days) for days in sme.values()),
 'instrument_identity_audit':dict(Counter(t[3] for t in classified)),
 'unresolved_fund_family_pairs':sum(t[4]=='UNRESOLVED_FUND_FAMILY' for t in classified)}


def install_reader(cur):
 cur.execute("DO $$ BEGIN IF NOT EXISTS(SELECT 1 FROM pg_roles WHERE rolname='nse_free_dev_reader') THEN CREATE ROLE nse_free_dev_reader NOLOGIN NOINHERIT NOBYPASSRLS; END IF; END $$")
 cur.execute('GRANT USAGE ON SCHEMA public TO nse_free_dev_reader')
 cur.execute('''CREATE OR REPLACE VIEW nse_free_development_universe WITH (security_barrier=true) AS
 SELECT s.*,b.history_observation_count,b.avg_turnover126,b.turnover_percentile,b.source_quality,b.classification FROM historical_shield_eligibility s JOIN historical_universe_eligibility b ON b.dataset_version='NSE-FREE-DEV-2015-2026-V1' AND b.security_id=s.security_id AND b.trade_date=s.trade_date WHERE s.dataset_version='NSE-FREE-DEV-2015-2026-V2' AND NOT s.protected_window;
 CREATE OR REPLACE VIEW nse_free_development_prices WITH (security_barrier=true) AS
 SELECT p.security_id,p.trade_date,p.symbol,p.isin,p.series,p.open,p.high,p.low,p.close,p.prev_close,p.traded_quantity,p.traded_value,p.total_trades
 FROM historical_daily_price p JOIN historical_universe_eligibility v ON v.source_artifact_id=p.source_artifact_id AND v.source_row_number=p.source_row_number AND v.dataset_version='NSE-FREE-DEV-2015-2026-V1'
 WHERE NOT EXISTS(SELECT 1 FROM historical_shield_protected_range r WHERE r.policy_version='RESERVED-DATES-AND-LOOKBACK-ISOLATION-V1' AND p.trade_date BETWEEN r.start_date AND r.end_date);
 GRANT SELECT ON nse_free_development_universe,nse_free_development_prices TO nse_free_dev_reader;''')
 cur.execute("SELECT table_schema,table_name FROM information_schema.role_table_grants WHERE grantee='PUBLIC' AND privilege_type='SELECT' AND table_name IN ('historical_daily_price','historical_universe_eligibility','historical_shield_eligibility')")
 if cur.fetchall():raise ValueError('PUBLIC raw-table grants undermine reader isolation; explicit privilege review required')
 # Freeze only the new tables, never replace the V1 guard or its manifest.
 cur.execute("CREATE OR REPLACE FUNCTION historical_shield_no_mutation() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'Frozen V2 shield is immutable'; END $$")
 for table in ['historical_shield_dataset','historical_shield_eligibility','historical_third_party_action_observation','historical_shield_reconciliation','historical_shield_discontinuity','historical_shield_protected_range']:
  cur.execute('CREATE TRIGGER '+table+'_freeze BEFORE INSERT OR UPDATE OR DELETE ON '+table+' FOR EACH ROW EXECUTE FUNCTION historical_shield_no_mutation()')
  cur.execute('CREATE TRIGGER '+table+'_truncate_freeze BEFORE TRUNCATE ON '+table+' FOR EACH STATEMENT EXECUTE FUNCTION historical_shield_no_mutation()')

def report(cur):
 totals=rows(cur,"""SELECT count(*) rows,count(*) FILTER(WHERE base_eligible) base_eligible_rows,
 count(*) FILTER(WHERE quality_eligible) quality_eligible_rows,count(*) FILTER(WHERE development_research_eligible) development_research_eligible_rows,
 count(*) FILTER(WHERE action_quarantined) action_quarantined_rows,count(*) FILTER(WHERE source_conflict) source_conflict_rows,
 count(*) FILTER(WHERE instrument_excluded) instrument_excluded_rows,count(*) FILTER(WHERE protected_window) protected_lookback_rows FROM shield_result""")[0]
 yearly=rows(cur,"""WITH sizes AS(SELECT trade_date,count(*) FILTER(WHERE base_eligible) base,
 count(*) FILTER(WHERE quality_eligible) quality,count(*) FILTER(WHERE development_research_eligible) usable,
 count(*) FILTER(WHERE base_eligible AND action_quarantined) actions,count(*) FILTER(WHERE base_eligible AND instrument_excluded) instruments
 FROM shield_result GROUP BY trade_date)
 SELECT extract(year FROM trade_date)::int AS "year",count(*) sessions,
 min(base) base_min,percentile_cont(.5) WITHIN GROUP(ORDER BY base) base_median,max(base) base_max,
 min(quality) quality_min,percentile_cont(.5) WITHIN GROUP(ORDER BY quality) quality_median,max(quality) quality_max,
 min(usable) usable_min,percentile_cont(.5) WITHIN GROUP(ORDER BY usable) usable_median,max(usable) usable_max,
 sum(actions) action_quarantined_base_rows,sum(instruments) instrument_excluded_base_rows
 FROM sizes GROUP BY 1 ORDER BY 1""")
 growth=rows(cur,"""WITH identities AS(SELECT security_id,min(trade_date) first_observed,
 min(trade_date) FILTER(WHERE eligible) first_eligible,max(trade_date) last_observed FROM historical_universe_eligibility WHERE dataset_version='NSE-FREE-DEV-2015-2026-V1' GROUP BY security_id)
 SELECT extract(year FROM first_eligible)::int AS "year",count(*) newly_eligible_identities,
 count(*) FILTER(WHERE extract(year FROM first_observed)=extract(year FROM first_eligible)) first_observed_same_year,
 count(*) FILTER(WHERE extract(year FROM first_observed)<extract(year FROM first_eligible)) prior_history_maturation
 FROM identities WHERE first_eligible IS NOT NULL GROUP BY 1 ORDER BY 1""")
 inactive=rows(cur,"""WITH ending AS(SELECT security_id,max(trade_date) last_date FROM historical_universe_eligibility WHERE dataset_version='NSE-FREE-DEV-2015-2026-V1' GROUP BY 1)
 SELECT extract(year FROM last_date)::int AS "year",count(*) disappearing_histories FROM ending WHERE last_date<'2026-09-03' GROUP BY 1 ORDER BY 1""")
 diag=rows(cur,"SELECT extract(year FROM trade_date)::int AS \"year\",evidence_class,count(*) count FROM shield_discontinuity GROUP BY 1,2 ORDER BY 1,2")
 audit=rows(cur,'SELECT instrument_type,instrument_evidence_quality,count(*) rows,count(DISTINCT security_id) identities FROM shield_result GROUP BY 1,2 ORDER BY 1,2')
 for i,y in enumerate(yearly):
  y['structural_jump_flag']=bool(i and yearly[i-1]['base_median']>0 and y['base_median']/yearly[i-1]['base_median']>1.15)
 return {'totals':totals,'yearly':yearly,'growth':growth,'disappearing_histories':inactive,'discontinuities_yearly':diag,'instrument_audit':audit}


def build(conn,hints,sme,source):
 with conn:
  with conn.cursor() as cur:
   cur.execute('SET TRANSACTION ISOLATION LEVEL REPEATABLE READ');cur.execute('SELECT pg_advisory_xact_lock(48150003)');cur.execute("SET LOCAL work_mem='128MB'")
   cur.execute('SELECT fingerprint,manifest_json FROM historical_universe_dataset WHERE dataset_version=%s',(BASE,));base=cur.fetchone()
   if not base or base[0]!=BASE_HASH or digest(json.loads(base[1]))!=BASE_HASH:raise ValueError('Pinned V1 manifest failed')
   if result_hash(cur,'historical_universe_eligibility',"WHERE dataset_version='"+BASE+"'")!=json.loads(base[1])['eligibility_sha256']:raise ValueError('V1 rows changed')
   # Actual raw fields and official evidence are pinned, not only metadata claims.
   from DevelopmentUniverse import input_manifest
   if digest(input_manifest(cur))!=json.loads(base[1])['input_fingerprint']:raise ValueError('V1 source evidence changed')
   official_hash=query_hash(cur,'SELECT * FROM historical_canonical_corporate_action ORDER BY action_id')
   manifest={'dataset_version':VERSION,'dataset_tag':'DEVELOPMENT_ONLY','date_range':['2015-01-01','2026-09-23'],'v1_fingerprint':BASE_HASH,'source_commit':COMMIT,
    'action_hint_version':HINT_RULE,'instrument_classification_version':INSTRUMENT_RULE,'protected_range_policy_version':POLICY,'protected_ranges':RANGES,
    'source':source,'official_canonical_sha256':official_hash,'staged_hint_sha256':digest(hints),'sme_evidence_sha256':digest(sorted((s,i,d) for (s,i),days in sme.items() for d in days)),
    'implementation_sha256':hashlib.sha256(pathlib.Path(__file__).read_bytes()+SQL_PATH.read_bytes()+(pathlib.Path(__file__).parent/'DevelopmentDataReader.py').read_bytes()).hexdigest(),
    'limitations':['Hints are retrospective quarantine masks with no reliable public first-observation timestamp. They are not causal signal information.',
    'UNKNOWN candidates and no-action evidence are not authoritative equity/clean-history certifications.',
    'Raw discontinuities alone never exclude; unresolved diagnostics remain visible.',
    'First observations and identity maturation are not verified listings; storage keys never merge identities.']}
   input_hash=digest(manifest);cur.execute(DDL)
   cur.execute('SELECT fingerprint,manifest_json,report_json FROM historical_shield_dataset WHERE dataset_version=%s',(VERSION,));old=cur.fetchone()
   if old:
    m=json.loads(old[1])
    if digest(m)!=old[0] or m['input_sha256']!=input_hash:raise ValueError('V2 frozen input/manifest changed')
    output=query_hash(cur,"SELECT "+COLS+" FROM historical_shield_eligibility WHERE dataset_version='"+VERSION+"' ORDER BY trade_date,security_id")
    if output!=m['eligibility_sha256']:raise ValueError('V2 rows changed')
    return dict(json.loads(old[2]),idempotent_skip=True,rows_added=0)
   for name,a,b in RANGES:cur.execute('INSERT INTO historical_shield_protected_range VALUES(%s,%s,%s,%s)',(POLICY,name,a,b))
   summary=stage(cur,hints,sme);print('Building action and instrument shield',flush=True)
   cur.execute(SQL_PATH.read_text())
   coverage=report(cur);coverage.update(summary);manifest['input_sha256']=input_hash;manifest['row_counts']=coverage['totals']
   manifest['eligibility_sha256']=query_hash(cur,'SELECT '+COLS+' FROM shield_result ORDER BY trade_date,security_id')
   manifest['discontinuity_sha256']=query_hash(cur,'SELECT * FROM shield_discontinuity ORDER BY trade_date,security_id')
   fingerprint=digest(manifest);coverage.update(dataset_version=VERSION,dataset_tag='DEVELOPMENT_ONLY',fingerprint=fingerprint,idempotent_skip=False,rows_added=coverage['totals']['rows'])
   cur.execute('INSERT INTO historical_shield_dataset(dataset_version,dataset_tag,fingerprint,manifest_json,report_json) VALUES(%s,%s,%s,%s,%s)',(VERSION,'DEVELOPMENT_ONLY',fingerprint,canonical(manifest),canonical(coverage)))
   cur.execute('INSERT INTO historical_shield_eligibility SELECT %s,'+COLS+' FROM shield_result',(VERSION,))
   cur.execute('INSERT INTO historical_shield_reconciliation SELECT %s,observation_id,security_id,reconciliation,official_action_id,official_first_observed FROM shield_bindings',(VERSION,))
   cur.execute('INSERT INTO historical_shield_discontinuity SELECT %s,* FROM shield_discontinuity',(VERSION,))
   install_reader(cur)
   return coverage

def main():
 p=argparse.ArgumentParser(description=__doc__);p.add_argument('--snapshot',required=True);p.add_argument('--db-properties',default='src/main/resources/application.properties');p.add_argument('--report',required=True)
 a=p.parse_args();hints,sme,source=snapshot_data(a.snapshot);c=connect(a.db_properties)
 try:r=build(c,hints,sme,source)
 finally:c.close()
 pathlib.Path(a.report).write_text(json.dumps(r,indent=2,sort_keys=True,default=str)+'\n');print(json.dumps(r,indent=2,sort_keys=True,default=str))
if __name__=='__main__':main()
