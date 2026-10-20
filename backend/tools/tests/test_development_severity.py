import sys,pathlib,unittest,os,uuid
from decimal import Decimal
sys.path.insert(0,str(pathlib.Path(__file__).parents[1]))
import DevelopmentSeverity as v
import DevelopmentShield as s
import test_development_shield as fixture
from DevelopmentSeverityReader import adjusted_prices,DevelopmentSeverityReader

class SeverityPureTests(unittest.TestCase):
 def test_all_categories_and_price_components_take_precedence(self):
  for t,p,expected in [('DIVIDEND','Dividend','NON_PRICE_CONTAMINATING'),('AGM','AGM','NON_PRICE_CONTAMINATING'),('INTEREST','Interest','NON_PRICE_CONTAMINATING'),('','Book Closure','NON_PRICE_CONTAMINATING'),('SPLIT','FV SPLT','MECHANICAL_PRICE_EVENT'),('BONUS','BONUS 1:1','MECHANICAL_PRICE_EVENT'),('CONSOLIDATION','Consolidation','MECHANICAL_PRICE_EVENT'),('RIGHTS','Rights','COMPLEX_PRICE_EVENT'),('SCHEME','Scheme of demerger','COMPLEX_PRICE_EVENT'),('MERGER','Merger','COMPLEX_PRICE_EVENT'),('CAPITAL_REDUCTION','','COMPLEX_PRICE_EVENT'),('SYMBOL_CHANGE','','IDENTITY_EVENT'),('ISIN_CHANGE','','IDENTITY_EVENT'),('NAME_CHANGE','','IDENTITY_EVENT'),('OTHER','unclassified','UNKNOWN'),('DIVIDEND','Div/Bonus 1:1','MECHANICAL_PRICE_EVENT')]:
   with self.subTest(t=t,p=p):self.assertEqual(v.classify(t,p)[0],expected)
 def test_policy_predicates(self):
  self.assertFalse(v.quarantine('NON_PRICE_CONTAMINATING'))
  self.assertTrue(v.quarantine('MECHANICAL_PRICE_EVENT'))
  self.assertFalse(v.quarantine('MECHANICAL_PRICE_EVENT',official_safe=True))
  self.assertTrue(v.quarantine('COMPLEX_PRICE_EVENT'))
  self.assertFalse(v.quarantine('IDENTITY_EVENT',identity_resolved=True))
  self.assertTrue(v.quarantine('IDENTITY_EVENT'))
  self.assertFalse(v.quarantine('UNKNOWN'))
  self.assertTrue(v.quarantine('UNKNOWN',supported_unknown=True))
  self.assertFalse(v.quarantine('MECHANICAL_PRICE_EVENT',diagnostic_only=True,source_conflict=True))
 def test_official_factor_is_causal_and_pre_ex_only(self):
  raw=[{'security_id':'s','trade_date':'2015-01-05','close':Decimal('100')},{'security_id':'s','trade_date':'2015-01-06','close':Decimal('20')},{'security_id':'s','trade_date':'2015-01-07','close':Decimal('21')}]
  f={'action_id':'a','security_id':'s','ex_date':'2015-01-06','first_observed_session':'2015-01-02','numerator':1,'denominator':5}
  self.assertEqual(adjusted_prices(raw,[f],'2015-01-05')[0]['close'],100)
  self.assertEqual([r['close'] for r in adjusted_prices(raw,[f],'2015-01-06')],[20,20])
  self.assertEqual(adjusted_prices(raw,[dict(f,first_observed_session='2015-01-07')],'2015-01-06')[0]['close'],100)
  self.assertEqual(raw[0]['close'],100)
 def test_third_party_or_tampered_factor_rejected(self):
  from unittest.mock import patch
  f={'action_id':'fake','security_id':'s','ex_date':'2015-01-06','first_observed_session':'2015-01-02','numerator':1,'denominator':5}
  with patch.object(v,'rows',return_value=[]):
   with self.assertRaises(ValueError):v.validate_official_factors(None,[f])
 def test_reader_protected_boundaries(self):
  reader=object.__new__(DevelopmentSeverityReader)
  for _,a,b in s.RANGES:
   with self.assertRaises(PermissionError):reader.read(a,b)

@unittest.skipUnless(os.environ.get('UNIVERSE_TEST_DB_PROPERTIES'),'isolated PostgreSQL fixture opt-in')
class SeveritySqlTests(unittest.TestCase):
 @classmethod
 def setUpClass(cls):fixture.ShieldSqlTests.setUpClass.__func__(cls)
 @classmethod
 def tearDownClass(cls):fixture.ShieldSqlTests.tearDownClass.__func__(cls)
 def tearDown(self):self.conn.rollback()
 def hint(self,typ,purpose=None,**kw):
  h={'observation_id':'h','key':'S11','symbol':'S11','ex_date':str(self.days[254]),'record_date':None,'original_ex_date':None,'type':typ,'purpose':purpose or typ,'upstream_source':'seed','source_path':'fixture','source_sha256':'a'*64,'source_row_number':1};h.update(kw);return h
 def run_policy(self,q,hints,factors=None):
  s.stage(q,hints,{})
  q.execute(s.SQL_PATH.read_text())
  q.execute('INSERT INTO historical_shield_eligibility SELECT %s,'+s.COLS+' FROM shield_result',(s.VERSION,))
  q.execute('INSERT INTO historical_shield_reconciliation SELECT %s,observation_id,security_id,reconciliation,official_action_id,official_first_observed FROM shield_bindings',(s.VERSION,))
  q.execute('INSERT INTO historical_shield_discontinuity SELECT %s,* FROM shield_discontinuity',(s.VERSION,))
  q.execute(v.DDL);v.stage(q,factors or []);q.execute(v.SQL_PATH.read_text())
 def state(self,q,day=None):
  q.execute("SELECT action_quarantined,quality_eligible,development_research_eligible,official_adjustment_required,low_confidence_action_evidence FROM severity_result WHERE security_id=%s AND trade_date=%s",(str(self.ids[11]),day or self.days[255]));return q.fetchone()
 def test_dividend_retained_and_attribution(self):
  with self.conn.cursor() as q:
   self.run_policy(q,[self.hint('DIVIDEND')]);self.assertEqual(self.state(q)[:3],(False,True,True));r=v.report(q)
   self.assertGreater(next(x for x in r['v2_exclusion_attribution_overlapping'] if x['category']=='DIVIDEND')['overlapping_v2_action_lost_rows'],0)
 def test_agm_interest_retained(self):
  with self.conn.cursor() as q:
   self.run_policy(q,[self.hint('AGM','AGM/Interest')]);self.assertEqual(self.state(q)[:3],(False,True,True))
 def test_unresolved_split_bonus_crossing_only(self):
  with self.conn.cursor() as q:
   self.run_policy(q,[self.hint('BONUS','BONUS 1:1')]);self.assertFalse(self.state(q,self.days[253])[0]);self.assertTrue(self.state(q)[0])
 def test_unresolved_split(self):
  with self.conn.cursor() as q:self.run_policy(q,[self.hint('SPLIT','FV SPLT FRM RS 10 TO RS 2')]);self.assertTrue(self.state(q)[0])
 def test_confirmed_bonus_factor_gate_and_observation_causality(self):
  with self.conn.cursor() as q:
   aid=str(uuid.uuid4());q.execute("INSERT INTO historical_canonical_corporate_action VALUES(%s,%s,'S11',%s,'CONFIRMED','MECHANICAL_ADJUSTABLE','BONUS 1:1',%s)",(aid,str(self.ids[11]),self.days[254],self.days[255]))
   f={'action_id':aid,'security_id':str(self.ids[11]),'ex_date':str(self.days[254]),'first_observed_session':str(self.days[255]),'numerator':1,'denominator':2}
   self.run_policy(q,[self.hint('BONUS','BONUS 1:1')],[f]);self.assertTrue(self.state(q,self.days[254])[0]);self.assertEqual(self.state(q)[:4],(False,True,True,True))
 def test_conflicting_official_ratio_never_clears_mask(self):
  with self.conn.cursor() as q:
   aid=str(uuid.uuid4());q.execute("INSERT INTO historical_canonical_corporate_action VALUES(%s,%s,'S11',%s,'CONFIRMED','MECHANICAL_ADJUSTABLE','BONUS 1:1',%s)",(aid,str(self.ids[11]),self.days[254],self.days[253]))
   f={'action_id':aid,'security_id':str(self.ids[11]),'ex_date':str(self.days[254]),'first_observed_session':str(self.days[253]),'numerator':1,'denominator':2}
   self.run_policy(q,[self.hint('BONUS','BONUS 1:2')],[f]);self.assertTrue(self.state(q)[0])
 def test_confirmed_split_not_quarantined(self):
  with self.conn.cursor() as q:
   aid=str(uuid.uuid4());q.execute("INSERT INTO historical_canonical_corporate_action VALUES(%s,%s,'S11',%s,'CONFIRMED','MECHANICAL_ADJUSTABLE','FV SPLT FRM RS 10 TO RS 2',%s)",(aid,str(self.ids[11]),self.days[254],self.days[253]))
   f={'action_id':aid,'security_id':str(self.ids[11]),'ex_date':str(self.days[254]),'first_observed_session':str(self.days[253]),'numerator':1,'denominator':5}
   self.run_policy(q,[self.hint('SPLIT','FV SPLT FRM RS 10 TO RS 2')],[f]);self.assertEqual(self.state(q)[:4],(False,True,True,True))
 def test_complex_events_remain_quarantined(self):
  with self.conn.cursor() as q:
   hints=[self.hint(t,observation_id=t,source_row_number=i) for i,t in enumerate(['RIGHTS','MERGER','DEMERGER'],1)]
   self.run_policy(q,hints);self.assertTrue(self.state(q)[0]);q.execute("SELECT quarantine_severities FROM severity_result WHERE symbol='S11' AND trade_date=%s",(self.days[255],));self.assertEqual(q.fetchone()[0],['COMPLEX_PRICE_EVENT'])
 def test_resolved_symbol_change_no_automatic_quarantine(self):
  with self.conn.cursor() as q:
   q.execute("UPDATE historical_daily_price SET symbol='NEWS11' WHERE symbol='S11' AND trade_date>=%s",(self.days[254],))
   q.execute("UPDATE historical_universe_eligibility SET symbol='NEWS11' WHERE symbol='S11' AND trade_date>=%s",(self.days[254],))
   self.run_policy(q,[self.hint('SYMBOL_CHANGE')]);self.assertEqual(self.state(q)[:3],(False,True,True))
 def test_unresolved_identity_change_quarantined(self):
  with self.conn.cursor() as q:
   q.execute("UPDATE historical_daily_price SET isin='CHANGED' WHERE symbol='S11' AND trade_date>=%s",(self.days[254],))
   # Shield copy uses V1 identifier evidence; update disposable V1 fixture only.
   q.execute("UPDATE historical_universe_eligibility SET isin='CHANGED' WHERE symbol='S11' AND trade_date>=%s",(self.days[254],))
   self.run_policy(q,[self.hint('ISIN_CHANGE')]);self.assertTrue(self.state(q)[0])
 def test_unknown_alone_retained_low_confidence(self):
  with self.conn.cursor() as q:self.run_policy(q,[self.hint('OTHER','unclassified')]);self.assertEqual(self.state(q),(False,True,True,False,True))
 def test_unknown_supported_discontinuity_and_no_future_leakage(self):
  with self.conn.cursor() as q:
   q.execute("UPDATE historical_daily_price SET open=2,close=2 WHERE symbol='S11' AND trade_date=%s",(self.days[255],))
   self.run_policy(q,[self.hint('OTHER','unclassified')]);self.assertFalse(self.state(q,self.days[254])[0]);self.assertTrue(self.state(q)[0])
 def test_unknown_price_affecting_wording_quarantined(self):
  with self.conn.cursor() as q:self.run_policy(q,[self.hint('OTHER','Capital repayment')]);self.assertTrue(self.state(q)[0])
 def test_price_inferred_diagnostic_alone_never_excludes(self):
  with self.conn.cursor() as q:self.run_policy(q,[self.hint('SPLIT','PRICE_INFERRED split',upstream_source='price')]);self.assertFalse(self.state(q)[0])
 def test_protected_lookback_unchanged_despite_dividend_recovery(self):
  with self.conn.cursor() as q:
   q.execute("INSERT INTO historical_shield_protected_range VALUES(%s,'TEST',%s,%s)",(s.POLICY,self.days[250],self.days[251]))
   self.run_policy(q,[self.hint('DIVIDEND')]);self.assertEqual(self.state(q)[:3],(False,True,False));self.assertEqual(v.report(q)['transitions']['protected_policy_differences'],0)

@unittest.skipUnless(os.environ.get('SEVERITY_REAL_VALIDATION'),'frozen V3 reader validation opt-in')
class SeverityRealTests(unittest.TestCase):
 def test_raw_and_protected_access_denied(self):
  import psycopg2
  r=DevelopmentSeverityReader(os.environ['UNIVERSE_TEST_DB_PROPERTIES'])
  try:
   for t in ['historical_daily_price','historical_shield_eligibility','historical_severity_eligibility','historical_severity_official_factor']:
    with r.connection.cursor() as q:
     with self.assertRaises(psycopg2.errors.InsufficientPrivilege):q.execute('SELECT * FROM '+t+' LIMIT 0')
    r.connection.rollback()
   with r.connection.cursor() as q:
    q.execute('SELECT count(*) FROM nse_free_development_v3_universe WHERE protected_window');self.assertEqual(q.fetchone()[0],0)
    q.execute("SELECT count(*) FROM nse_free_development_v3_prices WHERE trade_date BETWEEN '2025-03-28' AND '2025-06-30'");self.assertEqual(q.fetchone()[0],0)
    q.execute('SHOW transaction_read_only');self.assertEqual(q.fetchone()[0],'on')
  finally:r.close()

if __name__=='__main__':unittest.main()
