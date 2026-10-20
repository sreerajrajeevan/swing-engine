"""Pinned third-party development seed. Never executes external project code."""
import argparse, csv, io, json, hashlib, math, pathlib, sys, tempfile, zipfile, uuid
from collections import Counter, defaultdict
from datetime import date, datetime, timezone
from decimal import Decimal

COMMIT = 'a13d8112c71528183fff44ac8b27a1458bea3da4'
SNAPSHOT_SHA = '3e026ee58083e0681972ebb6279e59ae880c17d86a0b18f5ea38f6a648bcb502'
REPOSITORY = 'https://github.com/ancap97/NSEDATA4ME'
SOURCE = 'THIRD_PARTY_NSEDATA4ME_SEED'
TAG = 'DEVELOPMENT_SEED_ONLY'
START, END = '2015-01-01', '2026-09-23'
FIELDS = ['date','symbol','isin','series','open','high','low','close','prev_close','volume','turnover','trades']
NUMBERS = ['open','high','low','close','prev_close','volume','turnover','trades']
CM = dict(date='TIMESTAMP',symbol='SYMBOL',isin='ISIN',series='SERIES',open='OPEN',high='HIGH',low='LOW',close='CLOSE',prev_close='PREVCLOSE',volume='TOTTRDQTY',turnover='TOTTRDVAL',trades='TOTALTRADES')
PD = dict(date=None,symbol='SYMBOL',series='SERIES',open='OPEN_PRICE',high='HIGH_PRICE',low='LOW_PRICE',close='CLOSE_PRICE',prev_close='PREV_CL_PR',volume='NET_TRDQTY',turnover='NET_TRDVAL',trades='TRADES')

def sha(path):
 h=hashlib.sha256()
 with open(path,'rb') as f:
  for block in iter(lambda:f.read(1024*1024),b''): h.update(block)
 return h.hexdigest()

def text(v):
 if v is None:return None
 if isinstance(v,float) and not math.isfinite(v):return None
 if hasattr(v,'date'):return v.date().isoformat()
 return str(v)

def raw_row(row,key):
 # The storage key is metadata only, never a security identity or a replacement symbol.
 out={f:text(row.get(f)) for f in FIELDS}
 out['key']=text(row.get('key')) or key
 return out

def row_issues(r):
 issues=[]
 if not r['symbol'] or len(r['symbol'])>64:issues.append('INVALID_SYMBOL')
 if not r['isin']:issues.append('MISSING_ISIN')
 if r['series'] not in ('EQ','BE','BZ','SM','ST'):issues.append('UNSUPPORTED_SERIES')
 try:
  n={f:Decimal(r[f]) for f in NUMBERS}
  if any(not v.is_finite() or max(-v.as_tuple().exponent,0)>12 or v.adjusted()>=26 for v in n.values()):issues.append('INVALID_NUMERIC_PRECISION')
  if any(n[f]<=0 for f in ['open','high','low','close','prev_close']) or n['low']>min(n['open'],n['close']) or n['high']<max(n['open'],n['close']) or n['high']<n['low']:issues.append('INVALID_PRICES')
  if any(n[f]<0 for f in ['volume','turnover','trades']):issues.append('NEGATIVE_ACTIVITY')
  if any(n[f]!=n[f].to_integral_value() or n[f]>9223372036854775807 for f in ['volume','trades']):issues.append('INVALID_INTEGER')
 except (ValueError,TypeError,ArithmeticError):issues.append('INVALID_NUMERIC_VALUE')
 return issues

def compare(seed,official):
 return [f for f,v in official.items() if f in FIELDS and v is not None and
         ((seed.get(f)!=v) if f not in NUMBERS else seed.get(f) is None or Decimal(seed[f])!=Decimal(v))]

def resolve_pair(pair,known):
 ids=known.get(pair,set())
 if len(ids)>1:return None,True
 return (next(iter(ids)) if ids else str(uuid.uuid4())),False

def official_anchors(paths):
 anchors={}; hashes=[]; outside=0
 for root in paths:
  root=pathlib.Path(root)
  if not root.exists():raise ValueError('Missing required anchor path: '+str(root))
  files=[root] if root.is_file() else sorted(p for p in root.iterdir() if p.is_file() and p.suffix.lower() in ('.csv','.zip'))
  for path in files:
   if path.name.lower().startswith('cm') and path.suffix.lower()=='.csv':
    with open(path,newline='') as f:rows=list(csv.DictReader(f))
    if not rows or not set(CM.values()).issubset(rows[0]):raise ValueError('Unknown official anchor schema: '+str(path))
    dates={datetime.strptime(r['TIMESTAMP'].strip(),'%d-%b-%Y').date().isoformat() for r in rows}
    if len(dates)!=1:raise ValueError('Mixed official dates: '+str(path))
    session=next(iter(dates));mapping=CM
   elif path.name.upper().startswith('PR') and path.suffix.lower()=='.zip':
    session=datetime.strptime(path.stem[2:],'%d%m%y').date().isoformat()
    with zipfile.ZipFile(path) as z:
     members=[n for n in z.namelist() if pathlib.PurePosixPath(n).name.lower().startswith('pd') and n.lower().endswith('.csv')]
     if len(members)!=1:raise ValueError('Unknown PR price member schema: '+str(path))
     rows=list(csv.DictReader(io.StringIO(z.read(members[0]).decode())))
    if not rows or not set(v for v in PD.values() if v).issubset(rows[0]):raise ValueError('Unknown PR anchor schema: '+str(path))
    mapping=PD
   else:continue
   hashes.append({'path':str(path.resolve()),'sha256':sha(path),'date':session})
   if not START<=session<=END:outside+=len(rows);continue
   for r in rows:
    if not r['SYMBOL'].strip() or r['SERIES'].strip() not in ('EQ','BE','BZ','SM','ST') or '-RE' in r['SYMBOL']:continue
    o={f:r[c].strip() for f,c in mapping.items() if c and f!='date'};o['date']=session
    key=(session,o['symbol'],o['series'])
    prior=anchors.get(key)
    if prior and compare(prior,o):raise ValueError('Conflicting official anchors: '+str(key))
    # Keep the ISIN-rich CM version when PR repeats a session.
    if prior and 'isin' in prior:o['isin']=prior['isin']
    anchors[key]=o
 if not anchors:raise ValueError('No official anchors: refusing import')
 return anchors,hashes,outside

def prepare(snapshot,anchor_paths,stage):
 import pyarrow.parquet as pq
 if sha(snapshot)!=SNAPSHOT_SHA:raise ValueError('Snapshot SHA mismatch')
 anchors,anchor_hashes,outside=official_anchors(anchor_paths)
 counts=Counter();sessions=set();keys=set();histories={};seen=set();differences=[];manifest=[]
 with zipfile.ZipFile(snapshot) as z,open(stage/'rows.csv','w',newline='') as out:
  if z.comment.decode()!=COMMIT:raise ValueError('Snapshot commit mismatch')
  prefix='NSEDATA4ME-data/data/';names=sorted(n for n in z.namelist() if n.startswith(prefix+'store/') and n.endswith('.parquet'))
  if len(names)!=4539:raise ValueError('Pinned snapshot store file count mismatch')
  writer=csv.writer(out)
  for index,name in enumerate(names):
   content=z.read(name);path=name[len('NSEDATA4ME-data/'):];file_sha=hashlib.sha256(content).hexdigest();artifact=str(uuid.uuid4());key=pathlib.PurePosixPath(path).stem.upper()
   table=pq.read_table(io.BytesIO(content),columns=FIELDS)
   # Select by Arrow before converting to Python records; no loader or adjustment columns.
   import pyarrow.compute as pc,pyarrow as pa
   table=table.append_column('_source_row',pa.array(range(1,len(table)+1)))
   table=table.filter(pc.and_(pc.greater_equal(table['date'],pa.scalar(datetime.fromisoformat(START))),pc.less_equal(table['date'],pa.scalar(datetime.fromisoformat(END)))))
   manifest.append({'path':path,'sha256':file_sha,'artifact_id':artifact,'key':key,'rows_in_range':len(table)})
   if len(table):keys.add(key)
   for number,row in enumerate(table.to_pylist(),1):
    number=row['_source_row'];r=raw_row(row,key);session=r['date'];counts['source_rows']+=1;sessions.add(session);histories[key]=max(histories.get(key,''),session)
    if not r['isin']:counts['missing_isin_rows']+=1
    anchor_key=(session,r['symbol'],r['series'])
    if anchor_key in anchors:
     if anchor_key in seen:raise ValueError('Duplicate seed anchor: '+str(anchor_key))
     seen.add(anchor_key);diff=compare(r,anchors[anchor_key]);counts['official_mismatches' if diff else 'official_exact_matches']+=1
     if diff:differences.append({'key':anchor_key,'fields':diff})
    issues=row_issues(r)
    if issues:counts['invalid_rows']+=1
    writer.writerow([artifact,number]+[r[f] if r[f] is not None else '' for f in FIELDS]+[r['key'],json.dumps(r,separators=(',',':')), '|'.join(issues)])
   if index%500==0:print('Prepared Parquet files',index,flush=True)
 missing=sorted(set(anchors)-seen);counts['official_missing_rows']=len(missing)
 report={'repository':REPOSITORY,'pinned_commit':COMMIT,'snapshot_sha256':SNAPSHOT_SHA,'tag':TAG,'start':START,'end':END,'sessions':len(sessions),'securities':len(keys),'inactive_histories':sum(last<'2026-09-03' for last in histories.values()),'counts':dict(counts),'official_anchors':anchor_hashes,'official_outside_range_rows':outside,'mismatches':differences,'missing_rows':missing,'files':manifest,'stage_sha256':sha(stage/'rows.csv')}
 # Recheck official anchors after reading, before allowing any database write.
 if any(sha(a['path'])!=a['sha256'] for a in anchor_hashes):raise ValueError('Official anchor changed during validation')
 if counts['official_mismatches'] or missing:raise ValueError('Official anchor gate failed: '+json.dumps({'mismatches':differences,'missing_rows':missing}))
 (stage/'manifest.json').write_text(json.dumps(report,sort_keys=True,indent=2));return report

DDL="""
CREATE TABLE IF NOT EXISTS historical_seed_snapshot (
 id uuid PRIMARY KEY, repository text NOT NULL, pinned_commit text NOT NULL,
 imported_at timestamptz NOT NULL, snapshot_sha256 varchar(64) UNIQUE NOT NULL,
 manifest_sha256 varchar(64) NOT NULL, manifest_json text NOT NULL,
 dataset_tag text NOT NULL CHECK(dataset_tag='DEVELOPMENT_SEED_ONLY'), report_json text NOT NULL);
CREATE TABLE IF NOT EXISTS historical_seed_artifact (
 snapshot_id uuid NOT NULL REFERENCES historical_seed_snapshot(id),
 source_artifact_id uuid PRIMARY KEY REFERENCES historical_source_artifact(id),
 parquet_path text NOT NULL, parquet_sha256 varchar(64) NOT NULL, original_storage_key text NOT NULL);
ALTER TABLE historical_source_artifact DROP CONSTRAINT IF EXISTS historical_source_artifact_source_type_check;
ALTER TABLE historical_source_artifact ADD CONSTRAINT historical_source_artifact_source_type_check
 CHECK(source_type IN ('NSE_CM_BHAVCOPY','PR_ZIP','THIRD_PARTY_NSEDATA4ME_SEED'));
ALTER TABLE historical_daily_price ADD COLUMN IF NOT EXISTS seed_source_values text;
ALTER TABLE historical_daily_price ADD COLUMN IF NOT EXISTS source_storage_key text;
ALTER TABLE historical_daily_price ALTER COLUMN last DROP NOT NULL;
ALTER TABLE historical_daily_price ALTER COLUMN raw_source_values DROP NOT NULL;
"""

def connect(properties):
 import psycopg2
 props={}
 for line in pathlib.Path(properties).read_text().splitlines():
  if line.strip() and not line.lstrip().startswith('#') and '=' in line:
   k,v=line.split('=',1);props[k.strip()]=v.strip()
 url=props['spring.datasource.url'].removeprefix('jdbc:')
 return psycopg2.connect(url,user=props['spring.datasource.username'],password=props['spring.datasource.password'])

def apply(conn,stage,report):
 # Single atomic import. No schema or data writes precede the anchor gate.
 if report['counts'].get('official_mismatches',0) or report['counts'].get('official_missing_rows',0):raise ValueError('Anchor gate failed')
 if sha(stage/'rows.csv')!=report['stage_sha256']:raise ValueError('Staged raw rows changed')
 with conn:
  with conn.cursor() as c:
   c.execute('SELECT pg_advisory_xact_lock(48150001)')
   c.execute("SET LOCAL work_mem='128MB'")
   c.execute("SET LOCAL maintenance_work_mem='128MB'")
   c.execute(DDL)
   c.execute('SELECT id,report_json FROM historical_seed_snapshot WHERE snapshot_sha256=%s',(SNAPSHOT_SHA,));existing=c.fetchone()
   if existing:return {'idempotent_skip':True,'price_rows_added':0,'identities_created':0,'artifacts_added':0,'snapshot_id':str(existing[0]),'original_report':json.loads(existing[1])}
   # Snapshot is not in the frozen research registry. No final/protected eligibility exists.
   sid=str(uuid.uuid4());manifest=(stage/'manifest.json').read_text();now=datetime.now(timezone.utc)
   c.execute('INSERT INTO historical_seed_snapshot VALUES(%s,%s,%s,%s,%s,%s,%s,%s,%s)',(sid,REPOSITORY,COMMIT,now,SNAPSHOT_SHA,sha(stage/'manifest.json'),manifest,TAG,'{}'))
   for f in report['files']:
    c.execute('INSERT INTO historical_source_artifact(id,source_filename,trade_date,sha256,imported_at,format_version,source_type) VALUES(%s,%s,%s,%s,%s,%s,%s)',(f['artifact_id'],f['path'],END,f['sha256'],now,'NSEDATA4ME_RAW_PARQUET_V1',SOURCE))
    c.execute('INSERT INTO historical_seed_artifact VALUES(%s,%s,%s,%s,%s)',(sid,f['artifact_id'],f['path'],f['sha256'],f['key']))
   c.execute('''CREATE TEMP TABLE seed_stage(artifact uuid,row_no bigint,trade_date date,symbol text,isin text,series text,
 open numeric,high numeric,low numeric,close numeric,prev_close numeric,volume bigint,turnover numeric,trades bigint,
 storage_key text,raw_json text,issues text) ON COMMIT DROP''')
   with open(stage/'rows.csv') as f:c.copy_expert('COPY seed_stage FROM STDIN WITH (FORMAT CSV)',f)
   print('Raw seed staging loaded; resolving our identities',flush=True)
   c.execute('CREATE INDEX ON seed_stage(symbol,isin,trade_date)')
   # Append only. Official rows are never updated/deleted. Other-source conflicts are quarantined.
   c.execute('''CREATE TEMP TABLE seed_pairs ON COMMIT DROP AS
 SELECT s.symbol,s.isin,min(s.trade_date) first_date,
 (SELECT count(DISTINCT p.security_id) FROM historical_daily_price p WHERE p.symbol=s.symbol AND p.isin=s.isin) matches,
 (SELECT min(p.security_id::text)::uuid FROM historical_daily_price p WHERE p.symbol=s.symbol AND p.isin=s.isin) security_id
 FROM seed_stage s WHERE s.issues IS NULL AND s.series IN ('EQ','BE','BZ') GROUP BY s.symbol,s.isin''')
   c.execute('CREATE UNIQUE INDEX ON seed_pairs(symbol,isin)')
   c.execute('UPDATE seed_pairs SET security_id=gen_random_uuid() WHERE matches=0')
   # One observed symbol/ISIN pair is one independent identity; never use third-party key to merge pairs.
   c.execute("INSERT INTO historical_security_identity(security_id,created_at,instrument_classification) SELECT security_id,%s,'UNKNOWN' FROM seed_pairs WHERE matches=0",(now,));new_ids=c.rowcount
   c.execute('''UPDATE seed_stage s SET issues='MULTIPLE_IDENTITIES' FROM seed_pairs p WHERE s.symbol=p.symbol AND s.isin=p.isin AND p.matches>1''');identity_conflicts=c.rowcount
   c.execute("UPDATE seed_stage SET issues=concat_ws('|',issues,'SME_EXCLUSION') WHERE series IN ('SM','ST')");sme=c.rowcount
   c.execute('''UPDATE seed_stage s SET issues=concat_ws('|',s.issues,'OFFICIAL_CLASSIFICATION_EXCLUSION')
 WHERE EXISTS(SELECT 1 FROM historical_instrument_classification_observation o JOIN historical_source_artifact a ON a.id=o.source_artifact_id
 WHERE o.symbol=s.symbol AND o.observed_on=s.trade_date AND o.classification IN ('ETF','SME') AND a.source_type='PR_ZIP')''');etf=c.rowcount
   # Record first causal observation per accepted pair without replacing existing official observation provenance.
   c.execute('''INSERT INTO historical_symbol_history(id,security_id,symbol,observed_on,source_artifact_id)
 SELECT gen_random_uuid(),p.security_id,p.symbol,p.first_date,
 (SELECT s.artifact FROM seed_stage s WHERE s.symbol=p.symbol AND s.isin=p.isin AND s.trade_date=p.first_date LIMIT 1)
 FROM seed_pairs p WHERE p.matches<=1 ON CONFLICT DO NOTHING''')
   c.execute('''INSERT INTO historical_identifier_history(id,security_id,identifier_type,identifier_value,observed_on,source_artifact_id)
 SELECT gen_random_uuid(),p.security_id,'ISIN',p.isin,p.first_date,
 (SELECT s.artifact FROM seed_stage s WHERE s.symbol=p.symbol AND s.isin=p.isin AND s.trade_date=p.first_date LIMIT 1)
 FROM seed_pairs p WHERE p.matches<=1 ON CONFLICT DO NOTHING''')
   c.execute('CREATE INDEX ON seed_stage(trade_date,symbol,series)');c.execute('CREATE INDEX ON seed_stage(trade_date,isin,series)')
   c.execute('''UPDATE seed_stage s SET issues=concat_ws('|',s.issues,'EXISTING_PRICE_PRIORITY') WHERE EXISTS
 (SELECT 1 FROM historical_daily_price p WHERE p.trade_date=s.trade_date AND p.series=s.series AND (p.symbol=s.symbol OR p.isin=s.isin))''');priority=c.rowcount
   c.execute("""CREATE TEMP TABLE seed_duplicates ON COMMIT DROP AS SELECT artifact,row_no FROM
 (SELECT artifact,row_no,count(*) OVER(PARTITION BY trade_date,symbol,series) symbol_rank,
 count(*) OVER(PARTITION BY trade_date,isin,series) isin_rank FROM seed_stage) ranked
 WHERE symbol_rank>1 OR isin_rank>1""")
   c.execute('CREATE UNIQUE INDEX ON seed_duplicates(artifact,row_no)')
   c.execute("""UPDATE seed_stage s SET issues=concat_ws('|',s.issues,'DUPLICATE_SEED_DATE')
 FROM seed_duplicates d WHERE s.artifact=d.artifact AND s.row_no=d.row_no""")
   c.execute("SELECT count(*) FROM seed_stage WHERE issues LIKE '%DUPLICATE_SEED_DATE%'");duplicates=c.fetchone()[0]
   c.execute("SELECT EXISTS(SELECT 1 FROM pg_proc p JOIN pg_namespace n ON n.oid=p.pronamespace WHERE p.proname='uuidv7' AND n.nspname='pg_catalog')")
   price_uuid='pg_catalog.uuidv7()' if c.fetchone()[0] else 'gen_random_uuid()'
   c.execute(f'''INSERT INTO historical_daily_price(id,security_id,source_artifact_id,source_row_number,trade_date,symbol,series,isin,
 open,high,low,close,last,prev_close,traded_quantity,traded_value,total_trades,raw_source_values,seed_source_values,source_storage_key)
 SELECT {price_uuid},p.security_id,s.artifact,s.row_no,s.trade_date,s.symbol,s.series,s.isin,
 s.open,s.high,s.low,s.close,NULL,s.prev_close,s.volume,s.turnover,s.trades,NULL,s.raw_json,s.storage_key
 FROM seed_stage s JOIN seed_pairs p ON p.symbol=s.symbol AND p.isin=s.isin WHERE s.issues IS NULL ORDER BY s.trade_date,s.symbol,s.series''');added=c.rowcount
   # Persist exclusions/conflicts as raw evidence; omit expected official overlaps from quarantine bloat.
   c.execute('''INSERT INTO historical_import_quarantine(id,source_artifact_id,source_row_number,trade_date,issue_code,raw_row)
 SELECT gen_random_uuid(),artifact,row_no,trade_date,issues,lo_from_bytea(0,convert_to(raw_json,'UTF8'))
 FROM seed_stage WHERE issues IS NOT NULL AND issues<>'EXISTING_PRICE_PRIORITY' ''');quarantined=c.rowcount
   c.execute('SELECT count(DISTINCT security_id) FROM historical_daily_price WHERE source_artifact_id IN (SELECT source_artifact_id FROM historical_seed_artifact WHERE snapshot_id=%s)',(sid,));securities=c.fetchone()[0]
   result={'snapshot_id':sid,'dataset_tag':TAG,'price_rows_added':added,'identities_created':new_ids,'securities_imported':securities,'UNKNOWN_classification_rows':added,'identity_conflicts':identity_conflicts,'SME_exclusions':sme,'official_ETF_SME_exclusions':etf,'existing_price_priority_skips':priority,'duplicate_seed_rows':duplicates,'quarantined_rows':quarantined,'artifacts_added':len(report['files']),'idempotent_skip':False}
   c.execute('UPDATE historical_seed_snapshot SET report_json=%s WHERE id=%s',(json.dumps(result),sid))
   return result

def existing_import(conn,snapshot,anchor_paths):
 """Cheap rerun: identical pinned bytes and identical anchors reuse the proven gate."""
 if sha(snapshot)!=SNAPSHOT_SHA:raise ValueError('Snapshot SHA mismatch')
 with zipfile.ZipFile(snapshot) as z:
  if z.comment.decode()!=COMMIT:raise ValueError('Snapshot commit mismatch')
 with conn.cursor() as c:
  c.execute("SELECT to_regclass('historical_seed_snapshot')")
  if c.fetchone()[0] is None:return None
  c.execute('SELECT id,manifest_json,manifest_sha256,report_json FROM historical_seed_snapshot WHERE snapshot_sha256=%s',(SNAPSHOT_SHA,));row=c.fetchone()
  if not row:return None
  if hashlib.sha256(row[1].encode()).hexdigest()!=row[2]:raise ValueError('Stored seed manifest changed')
  report=json.loads(row[1]);_,anchors,_=official_anchors(anchor_paths)
  if {(a['path'],a['sha256']) for a in anchors}!={(a['path'],a['sha256']) for a in report['official_anchors']}:return None
  c.execute('SELECT count(*) FROM historical_seed_artifact WHERE snapshot_id=%s',(row[0],));artifact_count=c.fetchone()[0]
  c.execute('SELECT count(*) FROM historical_daily_price WHERE source_artifact_id IN (SELECT source_artifact_id FROM historical_seed_artifact WHERE snapshot_id=%s)',(row[0],));price_count=c.fetchone()[0]
  previous=json.loads(row[3])
  if artifact_count!=previous['artifacts_added'] or price_count!=previous['price_rows_added']:raise ValueError('Stored seed row counts changed')
  report['import']={'idempotent_skip':True,'price_rows_added':0,'identities_created':0,'artifacts_added':0,'snapshot_id':str(row[0]),'existing_price_rows':price_count,'existing_artifacts':artifact_count}
  return report

def main():
 parser=argparse.ArgumentParser(description=__doc__);parser.add_argument('--snapshot',required=True,type=pathlib.Path);parser.add_argument('--anchors',required=True,action='append');parser.add_argument('--db-properties',type=pathlib.Path);parser.add_argument('--report',required=True,type=pathlib.Path);parser.add_argument('--audit-only',action='store_true');args=parser.parse_args()
 if not args.audit_only and args.db_properties:
  conn=connect(args.db_properties)
  try:prior=existing_import(conn,args.snapshot,args.anchors)
  finally:conn.close()
  if prior:
   args.report.parent.mkdir(parents=True,exist_ok=True);args.report.write_text(json.dumps(prior,sort_keys=True,indent=2));print(json.dumps(prior['import'],indent=2));return
 with tempfile.TemporaryDirectory(prefix='nsedata-seed-') as tmp:
  stage=pathlib.Path(tmp);report=prepare(args.snapshot,args.anchors,stage)
  print('Official anchor gate passed',report['counts'],flush=True)
  if not args.audit_only:
   if not args.db_properties:raise ValueError('--db-properties required for import')
   conn=connect(args.db_properties)
   try:report['import']=apply(conn,stage,report)
   finally:conn.close()
  args.report.parent.mkdir(parents=True,exist_ok=True);args.report.write_text(json.dumps(report,indent=2,sort_keys=True));print(json.dumps({k:v for k,v in report.items() if k not in ['files','official_anchors']},indent=2),flush=True)

if __name__=='__main__':main()
