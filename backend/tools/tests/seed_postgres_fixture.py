import sys,pathlib,tempfile,uuid,json,csv
sys.path.insert(0,'tools');import NsedataSeedImport as s
from psycopg2 import sql
c=s.connect(sys.argv[1] if len(sys.argv)>1 else 'src/main/resources/application.properties');name='phase4a_fixture_'+uuid.uuid4().hex
try:
 with c:
  with c.cursor() as q:
   q.execute(sql.SQL('CREATE SCHEMA {}').format(sql.Identifier(name)))
   tables=['historical_source_artifact','historical_security_identity','historical_symbol_history','historical_identifier_history','historical_daily_price','historical_import_quarantine','historical_instrument_classification_observation']
   for table in tables:q.execute(sql.SQL('CREATE TABLE {}.{} (LIKE public.{} INCLUDING ALL)').format(sql.Identifier(name),sql.Identifier(table),sql.Identifier(table)))
   q.execute(sql.SQL('SET search_path TO {},public').format(sql.Identifier(name)))
 with tempfile.TemporaryDirectory() as tmp:
  p=pathlib.Path(tmp);artifact=str(uuid.uuid4());r=dict(date='2015-01-02',symbol='TEST',isin='INE000A01001',series='EQ',open='10',high='11',low='9',close='10',prev_close='10',volume='100',turnover='1000',trades='2',key='MUTABLE')
  with open(p/'rows.csv','w',newline='') as f:
   w=csv.writer(f);w.writerow([artifact,1]+[r[k] for k in s.FIELDS]+['MUTABLE',json.dumps(r),''])
   # Same upstream storage key, changed ISIN must yield another independent identity.
   changed=dict(r,date='2015-01-05',isin='INE000A01002');w.writerow([artifact,2]+[changed[k] for k in s.FIELDS]+['MUTABLE',json.dumps(changed),''])
   # Official anchor exists: seed must not replace it, even when seed OHLC differs.
   official=dict(r,symbol='OFFICIAL',isin='INE000Z01001');w.writerow([artifact,3]+[official[k] for k in s.FIELDS]+['MUTABLE',json.dumps(official),''])
  report={'counts':{},'stage_sha256':s.sha(p/'rows.csv'),'files':[{'artifact_id':artifact,'path':'data/store/mutable.parquet','sha256':'d'*64,'key':'MUTABLE'}]};(p/'manifest.json').write_text(json.dumps(report))
  with c:
   with c.cursor() as q:
    sid=str(uuid.uuid4());aid=str(uuid.uuid4())
    q.execute("INSERT INTO historical_security_identity(security_id,created_at,instrument_classification) VALUES(%s,now(),'UNKNOWN')",(sid,))
    q.execute("INSERT INTO historical_source_artifact(id,source_filename,trade_date,sha256,imported_at,format_version,source_type) VALUES(%s,'official.csv','2015-01-02',%s,now(),'OLD_CM_BHAVCOPY','NSE_CM_BHAVCOPY')",(aid,'a'*64))
    q.execute("INSERT INTO historical_daily_price(id,security_id,source_artifact_id,source_row_number,trade_date,symbol,series,isin,open,high,low,close,last,prev_close,traded_quantity,traded_value,total_trades,raw_source_values) VALUES(gen_random_uuid(),%s,%s,1,'2015-01-02','OFFICIAL','EQ','INE000Z01001',12,12,12,12,12,12,100,1200,2,lo_from_bytea(0,convert_to('official','UTF8')))",(sid,aid))
  a=s.apply(c,p,report);b=s.apply(c,p,report);print('FIXTURE',a,b);assert a['price_rows_added']==2 and a['existing_price_priority_skips']==1 and b['price_rows_added']==0
  with c.cursor() as q:q.execute("SELECT last,seed_source_values,source_storage_key FROM historical_daily_price WHERE symbol='TEST'");row=q.fetchone();assert row[0] is None and row[2]=='MUTABLE'
  with c.cursor() as q:
   q.execute("SELECT count(DISTINCT security_id) FROM historical_daily_price WHERE symbol='TEST'");assert q.fetchone()[0]==2
   q.execute("SELECT close,raw_source_values FROM historical_daily_price WHERE symbol='OFFICIAL'");row=q.fetchone();assert row[0]==12;q.execute('SELECT lo_unlink(%s)',(row[1],));c.commit()
finally:
 c.rollback()
 with c:
  with c.cursor() as q:q.execute(sql.SQL('DROP SCHEMA IF EXISTS {} CASCADE').format(sql.Identifier(name)))
 c.close()
