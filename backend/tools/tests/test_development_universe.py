import importlib.util,os,pathlib,unittest,uuid
from datetime import date,timedelta
from decimal import Decimal
from unittest.mock import Mock
import sys
sys.path.insert(0,str(pathlib.Path(__file__).parents[1]))
import DevelopmentUniverse as u

class ManifestTests(unittest.TestCase):
 def test_canonical_fingerprint_ignores_dict_order(self):
  self.assertEqual(u.digest({'a':1,'b':2}),u.digest({'b':2,'a':1}))
  self.assertNotEqual(u.digest({'a':1}),u.digest({'a':2}))
 def test_identity_quarantine_requires_causal_evidence(self):
  self.assertEqual(u.quarantined_identity('{"symbol":"X","isin":"I"}',date(2015,1,2)),('X','I','2015-01-02'))
  with self.assertRaises(ValueError):u.quarantined_identity('broken',date(2015,1,2))
  with self.assertRaises(ValueError):u.quarantined_identity('{}',None)
 def test_exact_numeric_hash_no_tolerance(self):
  self.assertNotEqual(u.digest(Decimal('1')),u.digest(Decimal('1.000000000001')))
 def test_development_tag_and_fixed_scope(self):
  self.assertEqual(u.TAG,'DEVELOPMENT_ONLY')
  self.assertEqual((u.START,u.END),('2015-01-01','2026-09-23'))

@unittest.skipUnless(os.environ.get('UNIVERSE_TEST_DB_PROPERTIES'),'isolated PostgreSQL fixture is opt-in')
class CausalSqlTests(unittest.TestCase):
 @classmethod
 def setUpClass(cls):
  import psycopg2.extras
  from psycopg2 import sql
  cls.sql=sql;cls.conn=u.connect(os.environ['UNIVERSE_TEST_DB_PROPERTIES']);cls.schema='phase4b_fixture_'+uuid.uuid4().hex
  cls.ids=[uuid.uuid4() for _ in range(12)]
  cls.days=[];d=date(2015,1,1)
  while len(cls.days)<270:
   if d.weekday()<5:cls.days.append(d)
   d+=timedelta(days=1)
  with cls.conn.cursor() as q:
   q.execute(sql.SQL('CREATE SCHEMA {}').format(sql.Identifier(cls.schema)))
   q.execute(sql.SQL('SET search_path TO {},public').format(sql.Identifier(cls.schema)))
   q.execute('''CREATE TABLE historical_source_artifact(id uuid,source_type text,sha256 text);
    CREATE TABLE historical_daily_price(id uuid,security_id uuid,trade_date date,symbol text,series text,isin text,
    open numeric,high numeric,low numeric,close numeric,prev_close numeric,traded_quantity bigint,traded_value numeric,total_trades bigint,source_artifact_id uuid,source_row_number bigint);
    CREATE TABLE historical_instrument_classification_observation(symbol text,series text,observed_on date,classification text,source_artifact_id uuid);
    CREATE TABLE historical_corporate_action_observation(symbol text,archive_session_date date,ex_date date,action_key text,source_artifact_id uuid);''')
   cls.art=uuid.uuid4();cls.official=uuid.uuid4();cls.pr=uuid.uuid4()
   q.execute("INSERT INTO historical_source_artifact VALUES(%s,'THIRD_PARTY_NSEDATA4ME_SEED','seed'),(%s,'NSE_CM_BHAVCOPY','official'),(%s,'PR_ZIP','pr')",(str(cls.art),str(cls.official),str(cls.pr)))
   q.execute('ALTER TABLE historical_instrument_classification_observation ALTER COLUMN source_artifact_id SET DEFAULT %s',(str(cls.pr),))
   q.execute('ALTER TABLE historical_corporate_action_observation ALTER COLUMN source_artifact_id SET DEFAULT %s',(str(cls.pr),))
   records=[]
   for k,sid in enumerate(cls.ids):
    for j,d in enumerate(cls.days):records.append((str(uuid.uuid4()),str(sid),d,'S'+str(k),'EQ','ISIN'+str(k),10,12,9,11,10,100,(k+1)*100,5,str(cls.art),j+1))
   psycopg2.extras.execute_values(q,'INSERT INTO historical_daily_price VALUES %s',records)
  cls.conn.commit()
 @classmethod
 def tearDownClass(cls):
  cls.conn.rollback()
  with cls.conn.cursor() as q:q.execute(cls.sql.SQL('DROP SCHEMA {} CASCADE').format(cls.sql.Identifier(cls.schema)))
  cls.conn.commit();cls.conn.close()
 def tearDown(self):self.conn.rollback()
 def materialize(self,q):q.execute(u.SQL_PATH.read_text(),{'start':u.START,'end':u.END})
 def reset_temp(self,q):
  for name in ['universe_result','universe_ranked','universe_windows','universe_action_bindings','universe_action_evidence','universe_instrument_evidence','universe_identity_conflicts','universe_quarantined_identities','universe_prices']:
   q.execute('DROP TABLE IF EXISTS '+name)
 def test_frozen_rows_reject_mutation_and_truncate(self):
  import psycopg2
  with self.conn.cursor() as q:
   self.materialize(q);q.execute(u.DDL)
   q.execute("INSERT INTO historical_universe_dataset(dataset_version,dataset_tag,fingerprint,manifest_json,report_json) VALUES('FIXTURE','DEVELOPMENT_ONLY',%s,'{}','{}')",('0'*64,))
   q.execute("INSERT INTO historical_universe_eligibility SELECT 'FIXTURE',"+u.RESULT_COLUMNS+' FROM universe_result LIMIT 1')
   q.execute(u.FREEZE_GUARD)
   for statement in ["UPDATE historical_universe_eligibility SET eligible=NOT eligible", "DELETE FROM historical_universe_eligibility", "TRUNCATE historical_universe_eligibility", "INSERT INTO historical_universe_eligibility SELECT * FROM historical_universe_eligibility", "UPDATE historical_universe_dataset SET manifest_json='changed'"]:
    q.execute('SAVEPOINT mutation_probe')
    with self.assertRaises(psycopg2.Error):q.execute(statement)
    q.execute('ROLLBACK TO SAVEPOINT mutation_probe')
 def test_nonofficial_observations_never_classify_or_quarantine(self):
  with self.conn.cursor() as q:
   q.execute("INSERT INTO historical_instrument_classification_observation VALUES('S11','EQ',%s,'ETF',%s)",(self.days[255],str(self.art)))
   q.execute("INSERT INTO historical_corporate_action_observation VALUES('S11',%s,%s,'third party',%s)",(self.days[255],self.days[255],str(self.art)))
   self.materialize(q)
   q.execute("SELECT eligible,classification,corporate_action_clean FROM universe_result WHERE symbol='S11' AND trade_date=%s",(self.days[255],));self.assertEqual(q.fetchone(),(True,'ORDINARY_EQUITY_CANDIDATE',True))
 def test_coverage_report_sql_and_upstream_exclusions(self):
  with self.conn.cursor() as q:
   self.materialize(q)
   q.execute('CREATE TEMP TABLE historical_seed_snapshot(report_json text) ON COMMIT DROP')
   q.execute('INSERT INTO historical_seed_snapshot VALUES(%s)',('{"SME_exclusions":5,"official_ETF_SME_exclusions":2}',))
   report=u.coverage(q)
   self.assertEqual(report['totals']['sessions'],270)
   self.assertEqual(report['totals']['upstream_SME_rows_not_imported'],5)
   self.assertEqual(report['yearly'][0]['year'],2015)
   self.assertEqual(report['totals']['ever_eligible_securities'],11)
 def test_quarantined_identity_is_excluded_only_from_known_date(self):
  with self.conn.cursor() as q:
   q.execute('CREATE TEMP TABLE universe_quarantined_identities(symbol text,isin text,conflict_from date) ON COMMIT DROP')
   q.execute("INSERT INTO universe_quarantined_identities VALUES('S11','ISIN11',%s)",(self.days[255],))
   self.materialize(q)
   q.execute("SELECT eligible FROM universe_result WHERE symbol='S11' AND trade_date=%s",(self.days[254],));self.assertTrue(q.fetchone()[0])
   q.execute("SELECT exclusion_reason FROM universe_result WHERE symbol='S11' AND trade_date=%s",(self.days[255],));self.assertEqual(q.fetchone()[0],'IDENTITY_CONFLICT')
 def test_history_is_inclusive_253_and_turnover_126(self):
  with self.conn.cursor() as q:
   self.materialize(q)
   q.execute("SELECT history_observation_count,exclusion_reason FROM universe_result WHERE symbol='S11' AND trade_date=%s",(self.days[251],));self.assertEqual(q.fetchone(),(252,'INSUFFICIENT_HISTORY'))
   q.execute("SELECT history_observation_count,avg_turnover126,eligible FROM universe_result WHERE symbol='S11' AND trade_date=%s",(self.days[252],));self.assertEqual(q.fetchone(),(253,Decimal(1200),True))
 def test_decile_and_tie_handling(self):
  with self.conn.cursor() as q:
   self.materialize(q)
   q.execute('SELECT count(*) FROM universe_result WHERE trade_date=%s AND eligible',(self.days[252],));self.assertEqual(q.fetchone()[0],11)
   self.reset_temp(q);q.execute('UPDATE historical_daily_price SET traded_value=100')
   self.materialize(q);q.execute('SELECT count(*),min(turnover_percentile),max(turnover_percentile) FROM universe_result WHERE trade_date=%s AND eligible',(self.days[252],));n,low,high=q.fetchone();self.assertEqual((n,low,high),(12,Decimal('.5'),Decimal('.5')))
 def test_changing_future_prices_instruments_and_actions_cannot_change_t(self):
  with self.conn.cursor() as q:
   self.materialize(q);t=self.days[255]
   before=u.query_hash(q,"SELECT "+u.RESULT_COLUMNS+" FROM universe_result WHERE trade_date<='"+str(t)+"' ORDER BY trade_date,security_id")
   self.reset_temp(q)
   q.execute('UPDATE historical_daily_price SET traded_value=999999999,close=11.9 WHERE trade_date>%s',(t,))
   q.execute("INSERT INTO historical_instrument_classification_observation(symbol,series,observed_on,classification) VALUES('S11','EQ',%s,'ETF')",(self.days[256],))
   q.execute("INSERT INTO historical_corporate_action_observation(symbol,archive_session_date,ex_date,action_key) VALUES('S10',%s,%s,'future disclosure of old event')",(self.days[256],self.days[200]))
   # Conflicting identity appears only in the future, not retrospectively.
   q.execute('UPDATE historical_daily_price SET security_id=%s WHERE symbol=\'S9\' AND trade_date>%s',(str(uuid.uuid4()),t))
   self.materialize(q)
   after=u.query_hash(q,"SELECT "+u.RESULT_COLUMNS+" FROM universe_result WHERE trade_date<='"+str(t)+"' ORDER BY trade_date,security_id")
   self.assertEqual(before,after)
 def test_classification_only_from_observed_date(self):
  with self.conn.cursor() as q:
   q.execute("INSERT INTO historical_instrument_classification_observation(symbol,series,observed_on,classification) VALUES('S11','EQ',%s,'ETF')",(self.days[255],))
   self.materialize(q)
   q.execute("SELECT classification,eligible FROM universe_result WHERE symbol='S11' AND trade_date=%s",(self.days[254],));self.assertEqual(q.fetchone(),('ORDINARY_EQUITY_CANDIDATE',True))
   q.execute("SELECT classification,eligible,excluded_etf FROM universe_result WHERE symbol='S11' AND trade_date=%s",(self.days[255],));self.assertEqual(q.fetchone(),('ETF',False,True))
 def test_source_priority_and_one_security_date(self):
  with self.conn.cursor() as q:
   q.execute("INSERT INTO historical_daily_price SELECT gen_random_uuid(),security_id,trade_date,'OFFICIAL_SYMBOL',series,'OFFICIAL_ISIN',open,high,low,close,prev_close,traded_quantity,7777,total_trades,%s,99999 FROM historical_daily_price WHERE symbol='S11' AND trade_date=%s",(str(self.official),self.days[255]))
   self.materialize(q)
   q.execute('SELECT count(*),min(source_quality),min(symbol) FROM universe_result WHERE security_id=%s AND trade_date=%s',(str(self.ids[11]),self.days[255]));self.assertEqual(q.fetchone(),(1,'OFFICIAL_NSE','OFFICIAL_SYMBOL'))
 def test_unsupported_and_no_ex_date_actions_are_quarantined(self):
  with self.conn.cursor() as q:
   q.execute("INSERT INTO historical_corporate_action_observation(symbol,archive_session_date,ex_date,action_key) VALUES('S11',%s,%s,'rights'),('S10',%s,NULL,'unknown')",(self.days[255],self.days[255],self.days[255]))
   self.materialize(q)
   q.execute("SELECT count(*) FROM universe_result WHERE symbol IN ('S11','S10') AND trade_date=%s AND exclusion_reason='DATA_QUALITY_QUARANTINE'",(self.days[255],));self.assertEqual(q.fetchone()[0],2)
 def test_event_never_activates_before_ex_date_and_expires_outside_window(self):
  with self.conn.cursor() as q:
   q.execute("INSERT INTO historical_corporate_action_observation(symbol,archive_session_date,ex_date,action_key) VALUES('S11',%s,%s,'split'),('S10',%s,%s,'old event')",(self.days[254],self.days[256],self.days[0],self.days[5]))
   self.materialize(q)
   q.execute("SELECT corporate_action_clean FROM universe_result WHERE symbol='S11' AND trade_date=%s",(self.days[255],));self.assertTrue(q.fetchone()[0])
   q.execute("SELECT corporate_action_clean FROM universe_result WHERE symbol='S11' AND trade_date=%s",(self.days[256],));self.assertFalse(q.fetchone()[0])
   q.execute("SELECT corporate_action_clean FROM universe_result WHERE symbol='S10' AND trade_date=%s",(self.days[258],));self.assertTrue(q.fetchone()[0])
 def test_invalid_ohlcv_does_not_supply_warmup(self):
  with self.conn.cursor() as q:
   q.execute("UPDATE historical_daily_price SET close=100 WHERE symbol='S11' AND trade_date=%s",(self.days[0],))
   self.materialize(q)
   q.execute("SELECT history_observation_count,exclusion_reason FROM universe_result WHERE symbol='S11' AND trade_date=%s",(self.days[252],));self.assertEqual(q.fetchone(),(252,'INSUFFICIENT_HISTORY'))
 def test_future_symbol_evidence_does_not_expand_past_action_scope(self):
  with self.conn.cursor() as q:
   # Old action uses a symbol this identity only acquires in the future.
   q.execute("INSERT INTO historical_corporate_action_observation(symbol,archive_session_date,ex_date,action_key) VALUES('FUTURE',%s,%s,'unknown')",(self.days[253],self.days[250]))
   self.materialize(q)
   q.execute("SELECT corporate_action_clean FROM universe_result WHERE symbol='S11' AND trade_date=%s",(self.days[255],));self.assertTrue(q.fetchone()[0])
   self.reset_temp(q);q.execute("UPDATE historical_daily_price SET symbol='FUTURE' WHERE symbol='S11' AND trade_date>%s",(self.days[255],))
   self.materialize(q)
   q.execute("SELECT corporate_action_clean FROM universe_result WHERE symbol='S11' AND trade_date=%s",(self.days[255],));self.assertTrue(q.fetchone()[0])
if __name__=='__main__':unittest.main()
