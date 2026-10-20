import importlib.util,pathlib,unittest,tempfile,csv,json,uuid
from unittest.mock import Mock
from datetime import datetime
spec=importlib.util.spec_from_file_location('seed',pathlib.Path(__file__).parents[1]/'NsedataSeedImport.py');seed=importlib.util.module_from_spec(spec);spec.loader.exec_module(seed)
class SeedTests(unittest.TestCase):
 def row(self):return dict(date='2015-01-02',symbol='OLD_SYMBOL',isin='INE001A01010',series='EQ',open='10.1',high='11.1',low='9.1',close='10.5',prev_close='10',volume='100',turnover='1050.25',trades='5',key='CURRENT_SYMBOL')
 def test_raw_values_ignore_adjustment_and_current_key(self):
  r=self.row();r['adj_factor']=999;r['date']=datetime(2015,1,2);out=seed.raw_row(r,'CURRENT_SYMBOL');self.assertEqual(out['symbol'],'OLD_SYMBOL');self.assertEqual(out['key'],'CURRENT_SYMBOL');self.assertNotIn('adj_factor',out);self.assertNotIn('last',out);self.assertEqual(out['open'],'10.1')
 def test_exact_anchor_no_tolerance(self):
  r=self.row();self.assertEqual(seed.compare(r,r),[]);other=dict(r,turnover='1050.250000000001');self.assertEqual(seed.compare(r,other),['turnover']);self.assertEqual(seed.compare(r,dict(r,isin='OTHER')),['isin'])
 def test_identity_never_uses_storage_key_or_isin_alone(self):
  known={('OLD','ISIN'):{'official-id'}};self.assertEqual(seed.resolve_pair(('OLD','ISIN'),known),('official-id',False));new,conflict=seed.resolve_pair(('NEW','ISIN'),known);self.assertFalse(conflict);self.assertNotEqual(new,'official-id');known[('OLD','ISIN')].add('second-id');self.assertEqual(seed.resolve_pair(('OLD','ISIN'),known),(None,True))
 def test_validation_missing_and_invalid(self):
  self.assertEqual(seed.row_issues(self.row()),[]);self.assertIn('MISSING_ISIN',seed.row_issues(dict(self.row(),isin=None)));self.assertIn('INVALID_PRICES',seed.row_issues(dict(self.row(),close='100')));self.assertIn('INVALID_INTEGER',seed.row_issues(dict(self.row(),volume='1.5')))
 def test_anchor_failure_precedes_every_database_write(self):
  conn=Mock()
  with self.assertRaises(ValueError):seed.apply(conn,pathlib.Path('/unused'),{'counts':{'official_mismatches':1}})
  conn.assert_not_called();self.assertEqual(conn.mock_calls,[])
 def test_no_anchor_refuses_import(self):
  with tempfile.TemporaryDirectory() as root:
   with self.assertRaises(ValueError):seed.official_anchors([root])
 def test_fixture_official_anchor_isin_preserved(self):
  with tempfile.TemporaryDirectory() as root:
   p=pathlib.Path(root)/'cm02JAN2015bhav.csv';r=self.row();official={v:r[k] for k,v in seed.CM.items()};official['TIMESTAMP']='02-JAN-2015'
   with p.open('w',newline='') as f:w=csv.DictWriter(f,fieldnames=official);w.writeheader();w.writerow(official)
   anchors,hashes,outside=seed.official_anchors([p]);self.assertEqual(outside,0);self.assertEqual(anchors[('2015-01-02','OLD_SYMBOL','EQ')]['isin'],r['isin']);self.assertEqual(len(hashes),1)
 def test_tag_not_final_validation(self):self.assertEqual(seed.TAG,'DEVELOPMENT_SEED_ONLY');self.assertNotIn('adj_factor',seed.FIELDS)
if __name__=='__main__':unittest.main()
