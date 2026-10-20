import sys,pathlib,unittest,os,uuid
from datetime import date
sys.path.insert(0,str(pathlib.Path(__file__).parents[1]))
import DevelopmentShield as s
from DevelopmentDataReader import DevelopmentDataReader
import DevelopmentUniverse as u
import test_development_universe as fixture

class ShieldPureTests(unittest.TestCase):
 def test_mechanical_operands_only_and_no_factor_input(self):
  self.assertEqual(s.mechanical_components('Face Value Split (Sub-Division) - From Rs 10/- Per Share To Rs 2/- Per Share'),[('SPLIT','1E+1','2')])
  self.assertEqual(s.mechanical_components('BONUS 1:2'),[('BONUS','1','2')])
  self.assertEqual(s.mechanical_components('BONUS 1:1/FV SPL 10 TO 2'),[('BONUS','1','1'),('SPLIT','1E+1','2')])
  self.assertEqual(s.mechanical_components('Unspecified split'),[])
 def test_inferred_ratio_is_not_independent_action_evidence(self):
  h={'purpose':'FV SPLT FRM RS 10 TO RS 2','type':'SPLIT','upstream_source':'price'}
  self.assertEqual(s.reconciliation(h,[]),'PRICE_INFERRED_DIAGNOSTIC_ONLY')
 def test_instrument_signals_require_corroboration(self):
  self.assertEqual(s.instrument('GOLDBEES','INF123456789','EQ')[0],'ETF_OR_MUTUAL_FUND')
  self.assertEqual(s.instrument('APOLLOTYRE','INE438A01022','EQ')[0],'ORDINARY_EQUITY_CANDIDATE')
  self.assertEqual(s.instrument('EQUIPPP','INE217G01035','EQ')[0],'ORDINARY_EQUITY_CANDIDATE')
  self.assertEqual(s.instrument('CLOUD-PP','IN90JOO01011','EQ')[0],'PARTLY_PAID')
  self.assertEqual(s.instrument('ABC-RE','INE00120000','EQ')[0],'RIGHTS_ENTITLEMENT')
  self.assertEqual(s.instrument('ABCINVIT','INE00123000','EQ')[0],'INVIT')
  self.assertEqual(s.instrument('ABCREIT','INE00123000','EQ')[0],'REIT')
  self.assertEqual(s.instrument('DEBT-NCD','INE00107000','EQ')[0],'DEBT')
  self.assertEqual(s.instrument('ABC-PREF','INE00104000','EQ')[0],'PREFERENCE')
  self.assertEqual(s.instrument('FIRM','INE00101000','SM')[0],'SME')
 def test_unverified_fund_family_is_not_automatically_excluded(self):
  self.assertEqual(s.instrument('AMBIGUOUS','INF123456789','EQ')[0],'ORDINARY_EQUITY_CANDIDATE')
 def test_official_match_never_uses_upstream_factor(self):
  official={'canonical_status':'CONFIRMED','security_id':'id','adjustment_eligibility':'MECHANICAL_ADJUSTABLE','purpose_raw_representative':'FV SPLT FRM RS 10 TO RS 2'}
  h={'purpose':'FV SPLT FRM RS 10 TO RS 2','type':'SPLIT','factor':999}
  self.assertEqual(s.reconciliation(h,[official]),'MATCHED_OFFICIAL')
  self.assertEqual(s.reconciliation(dict(h,purpose='FV SPLT FRM RS 10 TO RS 5'),[official]),'SOURCE_CONFLICT')
  self.assertEqual(s.reconciliation(h,[dict(official,canonical_status='AMBIGUOUS')]),'UNRESOLVED_HINT')
 def test_every_protected_boundary_and_crossing_range_is_blocked(self):
  for _,a,b in s.RANGES:
   self.assertTrue(s.protected(a));self.assertTrue(s.protected(b));self.assertTrue(s.protected_window(a,b))
  reader=object.__new__(DevelopmentDataReader)
  for _,a,b in s.RANGES:
   with self.assertRaises(PermissionError):reader.read(a,b)
  with self.assertRaises(PermissionError):reader.read('2022-12-29','2023-01-04')

@unittest.skipUnless(os.environ.get('UNIVERSE_TEST_DB_PROPERTIES'),'isolated PostgreSQL fixture is opt-in')
class ShieldSqlTests(unittest.TestCase):
 @classmethod
 def setUpClass(cls):
  fixture.CausalSqlTests.setUpClass.__func__(cls)
  with cls.conn.cursor() as q:
   q.execute('ALTER TABLE historical_daily_price ADD COLUMN source_storage_key text')
   q.execute("UPDATE historical_daily_price SET source_storage_key=symbol,source_row_number=source_row_number+1000*substring(symbol from 2)::int")
   q.execute(u.SQL_PATH.read_text(),{'start':u.START,'end':u.END})
   q.execute(u.DDL)
   q.execute("INSERT INTO historical_universe_dataset(dataset_version,dataset_tag,fingerprint,manifest_json,report_json) VALUES(%s,'DEVELOPMENT_ONLY','x','{}','{}')",(s.BASE,))
   q.execute('INSERT INTO historical_universe_eligibility SELECT %s,'+u.RESULT_COLUMNS+' FROM universe_result',(s.BASE,))
   q.execute('''CREATE TABLE historical_canonical_corporate_action(action_id uuid PRIMARY KEY,security_id uuid,symbol text,ex_date date,canonical_status text,adjustment_eligibility text,purpose_raw_representative text,first_observed_session date)''')
   q.execute(s.DDL)
  cls.conn.commit()
 @classmethod
 def tearDownClass(cls):fixture.CausalSqlTests.tearDownClass.__func__(cls)
 def tearDown(self):self.conn.rollback()
 def materialize(self,q,hints=None):
  q.execute('CREATE TEMP TABLE shield_hints(observation_id text,key text,symbol text,ex_date date,original_ex_date date,action_type text,reconciliation text,official_action_id uuid,official_first_observed date) ON COMMIT DROP')
  if hints:q.executemany('INSERT INTO shield_hints VALUES(%s,%s,%s,%s,%s,%s,%s,%s,%s)',hints)
  q.execute('CREATE TEMP TABLE shield_sme(symbol text,isin text,observed_on date) ON COMMIT DROP')
  q.execute('CREATE TEMP TABLE shield_types(symbol text,isin text,series text,instrument_type text,evidence text) ON COMMIT DROP')
  q.execute("INSERT INTO shield_types SELECT DISTINCT symbol,isin,series,'ORDINARY_EQUITY_CANDIDATE','CANDIDATE_RAW_EQ_ONLY' FROM historical_universe_eligibility")
  q.execute(s.SQL_PATH.read_text())
 def test_staging_keeps_price_hints_diagnostic_and_has_no_factor_column(self):
  with self.conn.cursor() as q:
   h={'observation_id':'test-hint','key':'S11','symbol':'S11','ex_date':str(self.days[255]),'record_date':None,'original_ex_date':str(self.days[255]),'type':'SPLIT','purpose':'PRICE_INFERRED split 5:1','upstream_source':'price','source_path':'fixture/actions.parquet','source_sha256':'a'*64,'source_row_number':1}
   summary=s.stage(q,[h],{})
   self.assertEqual(summary['hint_reconciliation'],{'PRICE_INFERRED_DIAGNOSTIC_ONLY':1})
   q.execute("SELECT source_classification,isin FROM historical_third_party_action_observation");self.assertEqual(q.fetchone(),('PRICE_INFERRED_DIAGNOSTIC_ONLY',None))
   q.execute(s.SQL_PATH.read_text())
   q.execute("SELECT action_quarantined,development_research_eligible FROM shield_result WHERE symbol='S11' AND trade_date=%s",(self.days[255],));self.assertEqual(q.fetchone(),(False,True))
 def test_unknown_candidate_passes_without_action_evidence(self):
  with self.conn.cursor() as q:
   self.materialize(q)
   q.execute("SELECT development_research_eligible,action_evidence_quality FROM shield_result WHERE symbol='S11' AND trade_date=%s",(self.days[255],));self.assertEqual(q.fetchone(),(True,'NO_ACTION_EVIDENCE'))
 def test_hint_quarantines_and_no_future_event_leakage(self):
  with self.conn.cursor() as q:
   hint=('h','S11','S11',self.days[256],None,'BONUS','UNRESOLVED_HINT',None,None)
   self.materialize(q,[hint])
   q.execute("SELECT development_research_eligible FROM shield_result WHERE symbol='S11' AND trade_date=%s",(self.days[255],));self.assertTrue(q.fetchone()[0])
   q.execute("SELECT development_research_eligible,action_evidence_quality FROM shield_result WHERE symbol='S11' AND trade_date=%s",(self.days[256],));self.assertEqual(q.fetchone(),(False,'THIRD_PARTY_ACTION_HINT'))
 def test_matched_official_only_same_identity_and_observed_in_time(self):
  with self.conn.cursor() as q:
   aid=uuid.uuid4();q.execute("INSERT INTO historical_canonical_corporate_action VALUES(%s,%s,'S11',%s,'CONFIRMED','MECHANICAL_ADJUSTABLE','BONUS 1:1',%s)",(str(aid),str(self.ids[11]),self.days[254],self.days[255]))
   h=('h','S11','S11',self.days[254],None,'BONUS','MATCHED_OFFICIAL',str(aid),self.days[255])
   self.materialize(q,[h])
   q.execute("SELECT action_quarantined FROM shield_result WHERE symbol='S11' AND trade_date=%s",(self.days[254],));self.assertTrue(q.fetchone()[0])
   q.execute("SELECT action_quarantined,action_evidence_quality FROM shield_result WHERE symbol='S11' AND trade_date=%s",(self.days[255],));self.assertEqual(q.fetchone(),(False,'OFFICIAL_PR_CONFIRMED'))
 def test_price_inferred_action_is_diagnostic_only(self):
  with self.conn.cursor() as q:
   self.materialize(q,[('h','S11','S11',self.days[255],None,'SPLIT','PRICE_INFERRED_DIAGNOSTIC_ONLY',None,None)])
   q.execute("SELECT action_quarantined,development_research_eligible FROM shield_result WHERE symbol='S11' AND trade_date=%s",(self.days[255],));self.assertEqual(q.fetchone(),(False,True))
 def test_conflict_always_quarantines(self):
  with self.conn.cursor() as q:
   self.materialize(q,[('h','S11','S11',self.days[255],None,'SPLIT','SOURCE_CONFLICT',None,None)])
   q.execute("SELECT source_conflict,development_research_eligible FROM shield_result WHERE symbol='S11' AND trade_date=%s",(self.days[255],));self.assertEqual(q.fetchone(),(True,False))
 def test_protected_lookback_excluded_after_range_end(self):
  with self.conn.cursor() as q:
   q.execute("INSERT INTO historical_shield_protected_range VALUES(%s,'TEST',%s,%s)",(s.POLICY,self.days[250],self.days[251]))
   self.materialize(q)
   q.execute("SELECT protected_window,development_research_eligible FROM shield_result WHERE symbol='S11' AND trade_date=%s",(self.days[255],));self.assertEqual(q.fetchone(),(True,False))
 def test_large_price_movement_diagnostic_never_excludes_alone(self):
  with self.conn.cursor() as q:
   q.execute("UPDATE historical_daily_price SET open=2,close=2 WHERE symbol='S11' AND trade_date=%s",(self.days[255],))
   self.materialize(q)
   q.execute("SELECT evidence_class FROM shield_discontinuity WHERE symbol='S11' AND trade_date=%s",(self.days[255],));self.assertEqual(q.fetchone()[0],'UNEXPLAINED')
   q.execute("SELECT development_research_eligible FROM shield_result WHERE symbol='S11' AND trade_date=%s",(self.days[255],));self.assertTrue(q.fetchone()[0])
 def test_coverage_report_executes(self):
  with self.conn.cursor() as q:
   self.materialize(q);r=s.report(q);self.assertEqual(r['totals']['rows'],3240);self.assertTrue(r['yearly'])

@unittest.skipUnless(os.environ.get('SHIELD_REAL_VALIDATION'),'post-freeze reader checks are opt-in')
class RestrictedReaderTests(unittest.TestCase):
 def test_role_cannot_select_any_raw_or_frozen_underlying_table(self):
  import psycopg2
  conn=s.connect(os.environ['UNIVERSE_TEST_DB_PROPERTIES'])
  try:
   with conn.cursor() as q:q.execute('SET ROLE nse_free_dev_reader')
   conn.commit()
   for table in ['historical_daily_price','historical_universe_eligibility','historical_shield_eligibility','historical_shield_discontinuity']:
    with conn.cursor() as q:
     with self.assertRaises(psycopg2.errors.InsufficientPrivilege):q.execute('SELECT * FROM '+table+' LIMIT 0')
    conn.rollback()
   with conn.cursor() as q:
    q.execute("SELECT count(*) FROM nse_free_development_prices WHERE trade_date BETWEEN '2025-03-28' AND '2025-06-30'");self.assertEqual(q.fetchone()[0],0)
    q.execute('SELECT count(*) FROM nse_free_development_universe WHERE protected_window');self.assertEqual(q.fetchone()[0],0)
  finally:conn.close()
 def test_supported_reader_is_readonly_and_rejects_protected_request(self):
  reader=DevelopmentDataReader(os.environ['UNIVERSE_TEST_DB_PROPERTIES'])
  try:
   self.assertTrue(all(not r['protected_window'] for r in reader.read('2015-01-01','2015-01-01')))
   for _,a,b in s.RANGES:
    with self.assertRaises(PermissionError):reader.read(a,b,'prices')
   with reader.connection.cursor() as q:
    q.execute('SHOW transaction_read_only');self.assertEqual(q.fetchone()[0],'on')
  finally:reader.close()

if __name__=='__main__':unittest.main()
