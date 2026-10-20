#!/usr/bin/env python3
"""V3 severity refinement of immutable V2 evidence. No strategy or source mutation."""
import argparse,hashlib,json,pathlib,re
from collections import Counter
from DevelopmentUniverse import canonical,digest,query_hash,rows,result_hash,input_manifest
from DevelopmentShield import BASE,BASE_HASH,VERSION as V2,POLICY,RANGES,COLS,protected_window
from NsedataSeedImport import connect,COMMIT
VERSION='NSE-FREE-DEV-2015-2026-V3'
V2_HASH='864e79d273787780108376e9fa7324e4add9300f919a1f6cc31830a306b1ecf2'
SEVERITY_POLICY='ACTION-SEVERITY-RETURN-CONTINUITY-V1'
SQL_PATH=pathlib.Path(__file__).parent/'sql/development_shield_v3.sql'
EXTRA='quarantine_severities,action_categories,official_adjustment_required,low_confidence_action_evidence'

def classify(action_type,purpose):
 t=(action_type or '').upper();p=(purpose or '').upper();text=t+' '+p
 # Price-affecting components take precedence over incidental DIV/AGM wording.
 if re.search(r'DEMERG',text):return 'COMPLEX_PRICE_EVENT','DEMERGER',True
 if re.search(r'(?<!DE)MERG|AMALGAM',text):return 'COMPLEX_PRICE_EVENT','MERGER',True
 if re.search(r'RIGHTS?|RHTS',text):return 'COMPLEX_PRICE_EVENT','RIGHTS',True
 if re.search(r'CAPITAL.?REDUC|SCHEME|SCH OF|RESTRUCT|ARRANG',text):return 'COMPLEX_PRICE_EVENT','CAPITAL_REDUCTION/SCHEME',True
 if re.search(r'SPLIT|SPLT|FV SPL|SUB.?DIVIS|BONUS|CONSOLIDAT',text):return 'MECHANICAL_PRICE_EVENT','MECHANICAL',True
 if re.search(r'SYMBOL.?CHANGE|NAME.?CHANGE|ISIN.?CHANGE|CHANGE.{0,12}(SYMBOL|NAME|ISIN)',text):return 'IDENTITY_EVENT','IDENTITY',False
 if t=='DIVIDEND' or re.search(r'\bDIV(?:IDEND)?\b',p):return 'NON_PRICE_CONTAMINATING','DIVIDEND',False
 if t in ('AGM','INTEREST') or re.search(r'\bAGM\b|INTEREST|ANNUAL GENERAL|GENERAL MEETING',p):return 'NON_PRICE_CONTAMINATING','AGM/INTEREST',False
 if re.search(r'BOOK.?CLOSURE|BOARD MEETING|ROUTINE MEETING',text):return 'NON_PRICE_CONTAMINATING','other',False
 return 'UNKNOWN','UNKNOWN',bool(re.search(r'BUY.?BACK|CAPITAL|WARRANT|CONVERT|REDEMP|DISTRIBUTION|DIST\.-',text))

def quarantine(severity,*,diagnostic_only=False,source_conflict=False,official_safe=False,identity_resolved=False,supported_unknown=False):
 if diagnostic_only:return False
 if source_conflict:return True
 if severity=='NON_PRICE_CONTAMINATING':return False
 if severity=='MECHANICAL_PRICE_EVENT':return not official_safe
 if severity=='COMPLEX_PRICE_EVENT':return True
 if severity=='IDENTITY_EVENT':return not identity_resolved
 return supported_unknown

DDL='''
CREATE TABLE IF NOT EXISTS historical_severity_dataset (LIKE historical_shield_dataset INCLUDING ALL);
CREATE TABLE IF NOT EXISTS historical_severity_eligibility (LIKE historical_shield_eligibility INCLUDING ALL);
ALTER TABLE historical_severity_eligibility ADD COLUMN IF NOT EXISTS quarantine_severities text[] NOT NULL;
ALTER TABLE historical_severity_eligibility ADD COLUMN IF NOT EXISTS action_categories text[] NOT NULL;
ALTER TABLE historical_severity_eligibility ADD COLUMN IF NOT EXISTS official_adjustment_required boolean NOT NULL;
ALTER TABLE historical_severity_eligibility ADD COLUMN IF NOT EXISTS low_confidence_action_evidence boolean NOT NULL;
CREATE TABLE IF NOT EXISTS historical_severity_observation(observation_id text PRIMARY KEY,severity text NOT NULL,category text NOT NULL,price_affecting_wording boolean NOT NULL,diagnostic_only boolean NOT NULL);
CREATE TABLE IF NOT EXISTS historical_severity_official_factor(action_id uuid PRIMARY KEY,security_id uuid NOT NULL,ex_date date NOT NULL,first_observed_session date NOT NULL,numerator numeric NOT NULL,denominator numeric NOT NULL CHECK(denominator>0));
'''

def verify_v2(q):
 q.execute('SELECT fingerprint,manifest_json FROM historical_shield_dataset WHERE dataset_version=%s',(V2,));v=q.fetchone()
 if not v or v[0]!=V2_HASH or digest(json.loads(v[1]))!=V2_HASH:raise ValueError('Frozen V2 manifest failed')
 m=json.loads(v[1])
 if query_hash(q,'SELECT '+COLS+" FROM historical_shield_eligibility WHERE dataset_version='"+V2+"' ORDER BY trade_date,security_id")!=m['eligibility_sha256']:raise ValueError('V2 eligibility changed')
 q.execute('SELECT fingerprint,manifest_json FROM historical_universe_dataset WHERE dataset_version=%s',(BASE,));b=q.fetchone()
 if not b or b[0]!=BASE_HASH or digest(json.loads(b[1]))!=BASE_HASH:raise ValueError('V1 manifest failed')
 bm=json.loads(b[1])
 if result_hash(q,'historical_universe_eligibility',"WHERE dataset_version='"+BASE+"'")!=bm['eligibility_sha256'] or digest(input_manifest(q))!=bm['input_fingerprint']:raise ValueError('V1 rows/source changed')
 q.execute('SELECT partition,start_date::text,end_date::text FROM historical_shield_protected_range WHERE policy_version=%s ORDER BY partition',(POLICY,))
 if sorted(q.fetchall())!=sorted(RANGES):raise ValueError('Protected range policy changed')
 return m

def stage(q,factors):
 from psycopg2.extras import execute_values
 observations=rows(q,'SELECT observation_id,action_type,purpose_raw,source_classification FROM historical_third_party_action_observation ORDER BY observation_id')
 records=[(o['observation_id'],*classify(o['action_type'],o['purpose_raw']),o['source_classification']=='PRICE_INFERRED_DIAGNOSTIC_ONLY') for o in observations]
 execute_values(q,'INSERT INTO historical_severity_observation VALUES %s',records)
 if factors:execute_values(q,'INSERT INTO historical_severity_official_factor VALUES %s',[tuple(f[k] for k in ('action_id','security_id','ex_date','first_observed_session','numerator','denominator')) for f in factors])
 return dict(Counter(r[1] for r in records))

def report(q):
 total=rows(q,"""SELECT count(*) rows,count(*) FILTER(WHERE base_eligible) base_eligible_rows,count(*) FILTER(WHERE quality_eligible) quality_eligible_rows,
 count(*) FILTER(WHERE development_research_eligible) development_research_eligible_rows,count(DISTINCT security_id) FILTER(WHERE quality_eligible) quality_eligible_securities_at_least_once,
 count(DISTINCT security_id) FILTER(WHERE development_research_eligible) accessible_eligible_securities_at_least_once,
 count(*) FILTER(WHERE action_quarantined) action_quarantined_rows,count(*) FILTER(WHERE source_conflict) source_conflict_rows,
 count(*) FILTER(WHERE instrument_excluded) instrument_excluded_rows,count(*) FILTER(WHERE protected_window) protected_lookback_rows FROM severity_result""")[0]
 yearly=rows(q,"""WITH daily AS(SELECT s.trade_date,count(*) FILTER(WHERE s.base_eligible) v1,count(*) FILTER(WHERE v.quality_eligible) v2,
 count(*) FILTER(WHERE s.quality_eligible) v3,count(*) FILTER(WHERE s.development_research_eligible) usable,
 count(*) FILTER(WHERE s.quality_eligible AND NOT v.quality_eligible) recovered,
 count(*) FILTER(WHERE s.development_research_eligible AND NOT v.development_research_eligible) accessible_recovered,
 count(*) FILTER(WHERE s.base_eligible AND s.action_quarantined) quarantined
 FROM severity_result s JOIN historical_shield_eligibility v USING(security_id,trade_date) WHERE v.dataset_version='NSE-FREE-DEV-2015-2026-V2' GROUP BY 1)
 SELECT extract(year FROM trade_date)::int AS "year",count(*) sessions,percentile_cont(.5) WITHIN GROUP(ORDER BY v1) v1_median,
 percentile_cont(.5) WITHIN GROUP(ORDER BY v2) v2_median,percentile_cont(.5) WITHIN GROUP(ORDER BY v3) v3_median,
 min(usable) accessible_min,percentile_cont(.5) WITHIN GROUP(ORDER BY usable) accessible_median,max(usable) accessible_max,
 sum(recovered) recovered_quality_rows,sum(accessible_recovered) recovered_accessible_rows,sum(quarantined) still_quarantined_base_rows
 FROM daily GROUP BY 1 ORDER BY 1""")
 attribution=rows(q,"""SELECT category,count(*) overlapping_v2_action_lost_rows,
 count(*) FILTER(WHERE NOT s.protected_window) overlapping_v2_accessible_lost_rows
 FROM severity_result s JOIN historical_shield_eligibility v USING(security_id,trade_date)
 CROSS JOIN LATERAL unnest(s.action_categories) category
 WHERE v.dataset_version='NSE-FREE-DEV-2015-2026-V2' AND v.base_eligible AND NOT v.instrument_excluded AND v.action_quarantined GROUP BY 1 ORDER BY 1""")
 primary=rows(q,"""SELECT coalesce(s.action_categories[1],'other') category,count(*) exclusive_v2_action_lost_rows
 FROM severity_result s JOIN historical_shield_eligibility v USING(security_id,trade_date)
 WHERE v.dataset_version='NSE-FREE-DEV-2015-2026-V2' AND v.base_eligible AND NOT v.instrument_excluded AND v.action_quarantined GROUP BY 1 ORDER BY 1""")
 severity=rows(q,"""SELECT extract(year FROM trade_date)::int AS "year",severity,count(*) rows,count(*) FILTER(WHERE base_eligible) base_rows
 FROM severity_result CROSS JOIN LATERAL unnest(quarantine_severities) severity GROUP BY 1,2 ORDER BY 1,2""")
 transitions=rows(q,"""SELECT count(*) FILTER(WHERE v.quality_eligible AND NOT s.quality_eligible) newly_quality_quarantined_rows,
 count(*) FILTER(WHERE v.protected_window IS DISTINCT FROM s.protected_window) protected_policy_differences,
 count(*) FILTER(WHERE v.instrument_excluded IS DISTINCT FROM s.instrument_excluded) instrument_policy_differences
 FROM severity_result s JOIN historical_shield_eligibility v USING(security_id,trade_date) WHERE v.dataset_version='NSE-FREE-DEV-2015-2026-V2'""")[0]
 if transitions['protected_policy_differences'] or transitions['instrument_policy_differences']:raise ValueError('V3 changed protected/instrument policy')
 return {'totals':total,'yearly':yearly,'v2_exclusion_attribution_overlapping':attribution,'v2_exclusion_attribution_exclusive':primary,'quarantines_yearly_by_severity':severity,'transitions':transitions,
 'attribution_note':'Overlapping categories do not add; exclusive attribution uses sorted first category, a reproducible accounting convention, not causal dominance.'}

def install(q):
 q.execute("CREATE ROLE nse_free_dev_v3_reader NOLOGIN NOINHERIT NOBYPASSRLS")
 q.execute('GRANT USAGE ON SCHEMA public TO nse_free_dev_v3_reader')
 q.execute('''CREATE VIEW nse_free_development_v3_universe WITH(security_barrier=true) AS
 SELECT s.*,b.history_observation_count,b.avg_turnover126,b.turnover_percentile,b.source_quality,b.classification FROM historical_severity_eligibility s
 JOIN historical_universe_eligibility b ON b.dataset_version='NSE-FREE-DEV-2015-2026-V1' AND b.security_id=s.security_id AND b.trade_date=s.trade_date
 WHERE s.dataset_version='NSE-FREE-DEV-2015-2026-V3' AND NOT s.protected_window;
 CREATE VIEW nse_free_development_v3_prices WITH(security_barrier=true) AS SELECT * FROM nse_free_development_prices;
 CREATE VIEW nse_free_development_v3_factors WITH(security_barrier=true) AS SELECT f.* FROM historical_severity_official_factor f
 WHERE NOT EXISTS(SELECT 1 FROM historical_shield_protected_range r WHERE r.policy_version='RESERVED-DATES-AND-LOOKBACK-ISOLATION-V1' AND f.ex_date BETWEEN r.start_date AND r.end_date);
 CREATE VIEW nse_free_development_v3_manifest WITH(security_barrier=true) AS SELECT dataset_version,dataset_tag,fingerprint,manifest_json FROM historical_severity_dataset WHERE dataset_version='NSE-FREE-DEV-2015-2026-V3';
 GRANT SELECT ON nse_free_development_v3_universe,nse_free_development_v3_prices,nse_free_development_v3_factors,nse_free_development_v3_manifest TO nse_free_dev_v3_reader;''')
 for table in ['historical_daily_price','historical_universe_eligibility','historical_shield_eligibility','historical_severity_eligibility']:
  q.execute("SELECT has_table_privilege('nse_free_dev_v3_reader',%s,'SELECT')",(table,))
  if q.fetchone()[0]:raise ValueError('Underlying table access undermines V3 reader isolation')
 q.execute("CREATE FUNCTION historical_severity_no_mutation() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'Frozen V3 shield is immutable'; END $$")
 for table in ['historical_severity_dataset','historical_severity_eligibility','historical_severity_observation','historical_severity_official_factor']:
  q.execute('CREATE TRIGGER '+table+'_freeze BEFORE INSERT OR UPDATE OR DELETE ON '+table+' FOR EACH ROW EXECUTE FUNCTION historical_severity_no_mutation()')
  q.execute('CREATE TRIGGER '+table+'_truncate BEFORE TRUNCATE ON '+table+' FOR EACH STATEMENT EXECUTE FUNCTION historical_severity_no_mutation()')


def validate_official_factors(q,factors):
 from fractions import Fraction
 from decimal import Decimal
 from DevelopmentShield import mechanical_components
 accepted={}
 for a in rows(q,'SELECT * FROM historical_canonical_corporate_action ORDER BY action_id'):
  if a['canonical_status']!='CONFIRMED' or not a['security_id'] or not a['ex_date'] or not a['first_observed_session'] or a['adjustment_eligibility']!='MECHANICAL_ADJUSTABLE':continue
  parts=mechanical_components(a['purpose_raw_representative'])
  if not parts:continue
  if len(parts)==1:
   typ,x,y=parts[0]
   n,d=(a['bonus_new_shares'],a['bonus_existing_shares']) if typ=='BONUS' else (a['old_face_value'],a['new_face_value'])
   if n is None or d is None or Decimal(x)!=n or Decimal(y)!=d:continue
  ratio=Fraction(1)
  for typ,x,y in parts:
   x,y=Fraction(Decimal(x)),Fraction(Decimal(y));ratio*=y/(x+y) if typ=='BONUS' else y/x
  accepted[str(a['action_id'])]=(str(a['security_id']),str(a['ex_date']),str(a['first_observed_session']),ratio)
 seen=set()
 for f in factors:
  if f['action_id'] in seen:raise ValueError('Duplicate official factor')
  seen.add(f['action_id']);actual=(str(f['security_id']),str(f['ex_date']),str(f['first_observed_session']),Fraction(int(f['numerator']),int(f['denominator'])))
  if accepted.get(f['action_id'])!=actual:raise ValueError('Factor does not match exact confirmed official evidence')
 if seen!=set(accepted):raise ValueError('Official engine export incomplete; no silent action drops')

def build(c,factors):
 with c:
  with c.cursor() as q:
   q.execute('SET TRANSACTION ISOLATION LEVEL REPEATABLE READ');q.execute('SELECT pg_advisory_xact_lock(48150004)');q.execute("SET LOCAL work_mem='128MB'")
   v2_manifest=verify_v2(q)
   if query_hash(q,'SELECT * FROM historical_canonical_corporate_action ORDER BY action_id')!=v2_manifest['official_canonical_sha256']:raise ValueError('Pinned official evidence changed')
   validate_official_factors(q,factors)
   manifest={'dataset_version':VERSION,'dataset_tag':'DEVELOPMENT_ONLY','date_range':['2015-01-01','2026-09-23'],
    'v1_fingerprint':BASE_HASH,'v2_fingerprint':V2_HASH,'source_commit':COMMIT,'action_severity_policy_version':SEVERITY_POLICY,
    'protected_range_policy_version':POLICY,'protected_ranges':RANGES,'official_factors_sha256':digest(factors),
    'official_canonical_sha256':query_hash(q,'SELECT * FROM historical_canonical_corporate_action ORDER BY action_id'),
    'hints_sha256':query_hash(q,'SELECT * FROM historical_third_party_action_observation ORDER BY observation_id'),
    'bindings_sha256':query_hash(q,"SELECT * FROM historical_shield_reconciliation WHERE dataset_version='"+V2+"' ORDER BY observation_id,security_id"),
    'diagnostics_sha256':query_hash(q,"SELECT * FROM historical_shield_discontinuity WHERE dataset_version='"+V2+"' ORDER BY trade_date,security_id"),
    'implementation_sha256':hashlib.sha256(pathlib.Path(__file__).read_bytes()+SQL_PATH.read_bytes()+pathlib.Path(__file__).with_name('DevelopmentSeverityReader.py').read_bytes()+pathlib.Path(__file__).with_name('OfficialShieldFactors.java').read_bytes()).hexdigest(),
    'limitations':['Third-party hints are retrospective quality masks, not point-in-time public announcements.',
     'Non-price cash dividends are not adjusted for price momentum. UNKNOWN alone is low confidence, not certified clean.',
     'Official factors are generated only by existing AnalyticalSplitSeries.factor; V1 normal base gates remain unchanged.',
     'No official trust, identity merges, or adjustment factors are generated from third-party evidence.']}
   inp=digest(manifest);q.execute(DDL)
   q.execute('SELECT fingerprint,manifest_json,report_json FROM historical_severity_dataset WHERE dataset_version=%s',(VERSION,));old=q.fetchone()
   if old:
    m=json.loads(old[1])
    if digest(m)!=old[0] or m['input_sha256']!=inp:raise ValueError('Frozen V3 inputs changed')
    if query_hash(q,'SELECT '+COLS+','+EXTRA+" FROM historical_severity_eligibility WHERE dataset_version='"+VERSION+"' ORDER BY trade_date,security_id")!=m['eligibility_sha256']:raise ValueError('Frozen V3 rows changed')
    if query_hash(q,'SELECT * FROM historical_severity_observation ORDER BY observation_id')!=m['severity_sha256'] or query_hash(q,'SELECT * FROM historical_severity_official_factor ORDER BY action_id')!=m['factors_sha256']:raise ValueError('Frozen V3 evidence changed')
    return dict(json.loads(old[2]),idempotent_skip=True,rows_added=0)
   hint_counts=stage(q,factors);print('Materializing refined action severity',flush=True);q.execute(SQL_PATH.read_text())
   r=report(q);r['hint_severity_counts']=hint_counts;manifest['input_sha256']=inp;manifest['row_counts']=r['totals'];manifest['quarantine_counts']=r['quarantines_yearly_by_severity']
   manifest['eligibility_sha256']=query_hash(q,'SELECT '+COLS+','+EXTRA+' FROM severity_result ORDER BY trade_date,security_id')
   manifest['severity_sha256']=query_hash(q,'SELECT * FROM historical_severity_observation ORDER BY observation_id');manifest['factors_sha256']=query_hash(q,'SELECT * FROM historical_severity_official_factor ORDER BY action_id')
   fp=digest(manifest);r.update(dataset_version=VERSION,dataset_tag='DEVELOPMENT_ONLY',fingerprint=fp,rows_added=r['totals']['rows'],idempotent_skip=False)
   q.execute('INSERT INTO historical_severity_dataset(dataset_version,dataset_tag,fingerprint,manifest_json,report_json) VALUES(%s,%s,%s,%s,%s)',(VERSION,'DEVELOPMENT_ONLY',fp,canonical(manifest),canonical(r)))
   q.execute('INSERT INTO historical_severity_eligibility SELECT %s,'+COLS+','+EXTRA+' FROM severity_result',(VERSION,));install(q)
   return r

def main():
 p=argparse.ArgumentParser(description=__doc__);p.add_argument('--official-factors',required=True);p.add_argument('--db-properties',default='src/main/resources/application.properties');p.add_argument('--report',required=True);a=p.parse_args()
 factors=json.loads(pathlib.Path(a.official_factors).read_text());c=connect(a.db_properties)
 try:r=build(c,factors)
 finally:c.close()
 pathlib.Path(a.report).write_text(json.dumps(r,indent=2,sort_keys=True,default=str)+'\n');print(json.dumps(r,indent=2,sort_keys=True,default=str))
if __name__=='__main__':main()
