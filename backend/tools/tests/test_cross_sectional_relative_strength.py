import pathlib,sys,unittest,math,tempfile,json
from datetime import date,timedelta
from decimal import Decimal as D
from unittest.mock import Mock, MagicMock
sys.path.insert(0,str(pathlib.Path(__file__).resolve().parents[1]))
import CrossSectionalRelativeStrengthV1 as s

class RelativeStrengthTests(unittest.TestCase):
 def bar(self,key,day,o='100',lo='99',close='101'):
  return s.Bar(key,day,key,D(o),max(D(o),D(close))+1,D(lo),D(close))
 def days(self,n):return [date(2016,1,4)+timedelta(days=i) for i in range(n)]
 def test_returns_and_volatility(self):
  closes=[100.0]
  returns=[.01,-.02,.03,-.01]*63
  for r in returns:closes.append(closes[-1]*(1+r))
  import statistics
  for n in [126,252]:
   expected=(closes[-1]/closes[-n-1]-1)/statistics.pstdev(returns[-n:])
   self.assertAlmostEqual(s.momentum(closes,n),expected)
 def test_future_prices_cannot_change_momentum(self):
  closes=[D(100)+D(i%7)+D(i)/10 for i in range(253)]
  before=s.momentum(closes,252);future=closes+[D(1000000)]
  self.assertEqual(before,s.momentum(future[:253],252))
 def test_missing_history_and_invalid_prices(self):
  with self.assertRaises(ValueError):s.momentum([1]*252,252)
  with self.assertRaises(ValueError):s.momentum([0]*253,252)
  self.assertIsNone(s.momentum([1]*253,252))
 def test_percentiles_and_ties(self):
  self.assertEqual(s.ranks({'a':1,'b':2,'c':2,'d':4}),{'a':0,'b':.5,'c':.5,'d':1})
 def test_combined_rank_and_security_tie(self):
  self.assertEqual(s.rank_universe({'b':(2,1),'a':(1,2)})[0][0],'a')
 def test_entry_decile_and_hold_quartile(self):
  ranked=[(str(i),1-i/100) for i in range(100)]
  entries,held=s.buckets(ranked);self.assertEqual(len(entries),10);self.assertEqual(len(held),25)
  self.assertIn('24',held);self.assertNotIn('25',held)
 def test_calendar_holiday_special_and_evidence(self):
  cal,manifest=s.calendar();weekly=s.weekly_sessions(cal)
  self.assertIn(date(2015,2,28),weekly);self.assertNotIn(date(2015,2,27),weekly)
  self.assertIn(date(2015,4,2),{date.fromisoformat(x) for x in manifest['holidays']['2015']})
  self.assertIn(date(2015,4,1),weekly)
  self.assertNotIn(date(2019,4,29),cal);self.assertIn(date(2019,10,27),cal)
  self.assertIn(date(2020,2,1),weekly)
 def test_next_open_not_same_close(self):
  p=s.Portfolio();a,b=self.days(2)
  p.step(a,{'a':self.bar('a',a)}, {'a':True},[('a',1)],{'a':D(90)})
  self.assertEqual(p.fills,0)
  p.step(b,{'a':self.bar('a',b,o='102')},{'a':True})
  self.assertEqual(p.fills,1);self.assertEqual(p.positions['a'].entry,D('102')*D('1.0005'))
 def test_next_open_stop_cancels(self):
  p=s.Portfolio();a,b=self.days(2);p.entries=[('a',a,D(100))]
  p.step(b,{'a':self.bar('a',b)},{'a':True});self.assertEqual(p.fills,0)
 def test_risk_and_stock_cap(self):
  self.assertEqual(s.quantity(D(1000000),D(1000000),D(100),D(90),D(0),D('.001')),500)
  self.assertEqual(s.quantity(D(1000000),D(1000000),D(100),D(99),D(0),D('.001')),1250)
 def test_capital_with_fees_and_no_leverage(self):
  self.assertEqual(s.quantity(D(1000),D(50),D(100),D(90),D(0),D('.001')),0)
  p=s.Portfolio();a,b=self.days(2);p.entries=[(str(i),a,D('99.5')) for i in range(15)]
  p.step(b,{str(i):self.bar(str(i),b,lo='100') for i in range(15)},{str(i):True for i in range(15)})
  self.assertGreaterEqual(p.cash,0);self.assertLessEqual(len(p.positions),10)
  self.assertLessEqual(sum(x.quantity*x.entry for x in p.positions.values()),p.initial)
 def test_ten_position_cap(self):
  p=s.Portfolio();a,b=self.days(2);p.entries=[(str(i),a,D(80)) for i in range(11)]
  p.step(b,{str(i):self.bar(str(i),b) for i in range(11)},{str(i):True for i in range(11)})
  self.assertEqual(len(p.positions),10);self.assertEqual(p.skips['POSITION_CAP'],1)
 def test_rank_exit_hysteresis(self):
  p=s.Portfolio();a,b,c=self.days(3);p.entries=[('a',a,D(90))]
  ranked=[(str(i),1) for i in range(20)]+[('a',.5)]+[(str(i),0) for i in range(20,99)]
  p.step(b,{'a':self.bar('a',b)},{'a':True},ranked,{})
  self.assertNotIn('a',p.exits)
  p.step(c,{'a':self.bar('a',c)},{'a':True},ranked[:-80],{})
  self.assertIn('a',p.exits);self.assertEqual(len(p.trades),0)
 def test_twenty_session_exit_next_open(self):
  p=s.Portfolio();days=self.days(22);p.entries=[('a',days[0],D(90))]
  for day in days[1:21]:p.step(day,{'a':self.bar('a',day)},{'a':True})
  self.assertEqual(len(p.trades),0);self.assertEqual(p.positions['a'].held,20)
  p.step(days[21],{'a':self.bar('a',days[21],o='105',close='500')},{'a':True})
  self.assertEqual(p.trades[0]['exit'],D(105)*D('.9995'));self.assertEqual(p.trades[0]['reason'],'TIME')
 def test_gap_and_intraday_stops(self):
  for op,low,expected in [('85','80','85'),('100','89','90')]:
   p=s.Portfolio();a,b,c=self.days(3);p.entries=[('a',a,D(90))]
   p.step(b,{'a':self.bar('a',b)},{'a':True})
   p.step(c,{'a':self.bar('a',c,o=op,lo=low,close=op)},{'a':True})
   self.assertEqual(p.trades[0]['exit'],D(expected)*D('.9995'))
 def test_missing_or_quarantined_holding_fails_closed(self):
  for bars,q,reason in [({}, {},'MISSING_BAR'),({'a':self.bar('a',self.days(3)[2])},{'a':False},'UNRESOLVED_DATA_QUALITY')]:
   p=s.Portfolio();a,b,c=self.days(3);p.entries=[('a',a,D(90))]
   p.step(b,{'a':self.bar('a',b)},{'a':True});self.assertFalse(p.step(c,bars,q))
   self.assertEqual(p.abort['reason'],reason);self.assertEqual(p.trades,[])
 def test_protected_ranges_and_lookbacks(self):
  for a,b in [('2025-03-28','2025-05-16'),('2025-05-19','2025-06-30'),('2022-12-29','2023-01-03'),('2024-10-30','2025-03-27')]:
   with self.assertRaises(PermissionError):s.validate_range(a,b)
 def test_feed_refuses_protected_range_before_query(self):
  reader=MagicMock(fingerprint=s.FP);reader.connection.cursor.return_value.__enter__.return_value.fetchall.return_value=[]
  reader.connection.cursor.return_value.__enter__.return_value.description=[]
  feed=s.GuardedFeed(reader,[])
  with self.assertRaises(PermissionError):list(feed.days(date(2025,3,28),date(2025,5,16)))
  reader.read.assert_not_called()
 def test_wrong_fingerprint_rejected(self):
  with self.assertRaises(ValueError):s.GuardedFeed(Mock(fingerprint='changed'),[])
 def test_claim_one_time(self):
  with tempfile.TemporaryDirectory() as folder:
   p=pathlib.Path(folder)/'claim.json';s.claim(p,{'strategy':'x'})
   with self.assertRaises(FileExistsError):s.claim(p,{'strategy':'x'})
 def test_deterministic_rerun_and_order(self):
  def run(reverse):
   p=s.Portfolio();a,b,c=self.days(3)
   f={'a':(1,2),'b':(2,1)};f=dict(reversed(list(f.items()))) if reverse else f
   ranking=s.rank_universe(f);p.step(a,{}, {},ranking,{k:D(90) for k in f})
   p.step(b,{k:self.bar(k,b) for k in f},{k:True for k in f})
   p.step(c,{k:self.bar(k,c,lo='85') for k in f},{k:True for k in f})
   return s.digest(p.trades)
  self.assertEqual(run(False),run(True))
 def test_initial_stop_only_last_ten_completed(self):
  # Exercise the same causal analytical-history calculation used by simulation.
  raw=[dict(security_id='a',trade_date=day,low=D(100+i),close=D(110+i)) for i,day in enumerate(self.days(253))]
  asof=raw[-1]['trade_date'];adjusted=s.adjusted_prices(raw,[],asof)
  stop=min(x['low'] for x in adjusted[-10:]);self.assertEqual(stop,D(343))
  raw.append(dict(security_id='a',trade_date=asof+timedelta(days=1),low=D(1),close=D(1)))
  self.assertEqual(min(x['low'] for x in s.adjusted_prices(raw,[],asof)[-10:]),stop)

if __name__=='__main__':unittest.main()
