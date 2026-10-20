"""Read-only source comparison. Never adjusts prices; archives exact-match approval hashes."""
import csv, json, hashlib
from pathlib import Path
from decimal import Decimal
from collections import defaultdict, Counter
ROOT=Path('build/reports/historical-2023'); CACHE=ROOT/'provider'
NSE=ROOT/'nse-official'
FIELDS=('OPEN_PRICE','HIGH_PRICE','LOW_PRICE','CLOSE_PRICE','TTL_TRD_QNTY')
calendar={r['trading_date'] for r in csv.DictReader(open('src/main/resources/market-data/nse-equity-sessions-2023-2026.csv'))}
bydate={}
for p in NSE.glob('*.csv'):
 rows=csv.DictReader(p.open()); grouped=defaultdict(list)
 for r in rows:
  r={k.strip():v.strip() for k,v in r.items()}
  if r['SERIES'] in ('EQ','BE','BZ'):grouped[r['SYMBOL']].append(r)
 bydate[p.stem]=grouped
stored=defaultdict(list)
for r in csv.DictReader((ROOT/'stored-seams.csv').open()): stored[r['symbol']].append(r)
approved=[]; results=[]; events=[];gaps=[]
for p in sorted(CACHE.glob('*-2023.json')):
 symbol=p.name[:-10];payload=json.loads(p.read_text());rows=payload.get('data') or []
 reasons=Counter(); examples=[];exact=0; dates=set();previous=None
 for a in rows:
  date=a[0][:10]; values=[Decimal(str(x)) for x in a[1:6]]
  if date in dates or date not in calendar or not '2023-01-02'<=date<='2023-12-29':reasons['INVALID_DATE']+=1
  dates.add(date)
  options=bydate.get(date,{}).get(symbol,[])
  matches=[r for r in options if [Decimal(r[k]) for k in FIELDS]==values]
  if len(matches)!=1:
   reason='NO_EXACT_SYMBOL_SERIES' if not options else 'OHLCV_MISMATCH'
   reasons[reason]+=1
   if len(examples)<3:examples.append({'date':date,'reason':reason,'angel':a[1:6],'nse':[[r[k] for k in FIELDS] for r in options]})
  else:
   exact+=1
   if previous:
    prev=Decimal(str(previous[4]));op=values[0];cl=values[3]
    if abs(op-prev)>=prev*Decimal('.10') or abs(cl-prev)>=prev*Decimal('.20'):
     officialprev=Decimal(matches[0]['PREV_CLOSE'])
     # Exact daily OHLCV confirms the observation, but cannot distinguish a corporate action from a market move.
     status='UNVERIFIED'
     events.append([symbol,date,status,str(prev),str(officialprev),'https://archives.nseindia.com/products/content/sec_bhavdata_full_'+date[8:10]+date[5:7]+date[:4]+'.csv'])
  previous=a
 # Refuse a raw/adjusted seam. Existing 2023 overlap is checked again by Java importer.
 for r in stored.get(symbol,[]):
  if r['date']<'2024-01-01': continue
  opts=bydate.get(r['date'],{}).get(symbol,[])
  values=[Decimal(r[k]) for k in ('open','high','low','close','volume')]
  if not any([Decimal(x[k]) for k in FIELDS]==values for x in opts):reasons['EXISTING_2024_SCALE_OR_IDENTITY_MISMATCH']+=1
 if rows and not any(r['date']>='2024-01-01' for r in stored.get(symbol,[])):reasons['NO_2024_SEAM_AVAILABLE']+=1
 if rows:
  for d in sorted(x for x in calendar if min(dates)<=x<=max(dates) and x not in dates):gaps.append([symbol,d])
 if not rows:status='NO_DATA'
 elif reasons:status='EXCLUDED'
 else:status='APPROVED';approved.append(symbol+'\t'+hashlib.sha256(p.read_bytes()).hexdigest())
 results.append({'symbol':symbol,'status':status,'rows':len(rows),'exact_rows':exact,'reasons':dict(reasons),'examples':examples})
(ROOT/'source-verification.json').write_text(json.dumps(results,indent=2))
(ROOT/'approved-symbols.tsv').write_text('\n'.join(approved)+'\n')
valid={r['symbol'] for r in results if r['status']=='APPROVED'}
with (ROOT/'new-events.csv').open('w') as f:
 w=csv.writer(f);w.writerow(['symbol','date','classification','stored_previous_close','official_previous_close','source']);w.writerows(e for e in events if e[0] in valid)
with (ROOT/'provider-gaps.csv').open('w') as f:
 w=csv.writer(f);w.writerow(['symbol','date']);w.writerows(e for e in gaps if e[0] in valid)
summary={'symbols':len(results),'status':dict(Counter(r['status'] for r in results)),'provider_rows':sum(r['rows'] for r in results),'approved_rows':sum(r['rows'] for r in results if r['status']=='APPROVED'),'excluded_reasons':dict(sum((Counter(r['reasons']) for r in results),Counter())),'approved_events':len([e for e in events if e[0] in valid]),'approved_gaps':len([e for e in gaps if e[0] in valid])}
print(json.dumps(summary,indent=2));(ROOT/'source-verification-summary.json').write_text(json.dumps(summary,indent=2)+'\n')
