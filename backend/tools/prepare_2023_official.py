"""Prepare verbatim official NSE bars only for exact-symbol, seam-verified histories."""
import csv,json,hashlib
from pathlib import Path
from decimal import Decimal
from collections import defaultdict,Counter
ROOT=Path('build/reports/historical-2023');NSE=ROOT/'nse-official';OUT=ROOT/'verified';OUT.mkdir(exist_ok=True)
fields=['OPEN_PRICE','HIGH_PRICE','LOW_PRICE','CLOSE_PRICE','TTL_TRD_QNTY']
by=defaultdict(dict)
for p in sorted(NSE.glob('*.csv')):
 for row in csv.DictReader(p.open()):
  r={k.strip():v.strip() for k,v in row.items()}
  if r['SERIES'] not in ('EQ','BE','BZ'):continue
  by[r['SYMBOL']].setdefault(p.stem,[]).append(r)
stored=defaultdict(list)
for r in csv.DictReader((ROOT/'stored-seams.csv').open()):stored[r['symbol']].append(r)
# Current universe list includes stocks with no stored seam; export from collector required.
universe=json.loads((ROOT/'universe.json').read_text())
accepted=[];report=[];events=[];gaps=[]
for symbol in universe:
 status='EXCLUDED';reason='';data=[]
 official=by.get(symbol,{})
 anchor=[r for r in stored[symbol] if r['date']>='2024-01-01']
 if not anchor:reason='NO_STORED_JAN2024_ANCHOR'
 for a in anchor:
  opts=official.get(a['date'],[])
  vals=[Decimal(a[k]) for k in ('open','high','low','close','volume')]
  if len(opts)!=1 or [Decimal(opts[0][k]) for k in fields]!=vals:reason='STORED_JAN2024_DOES_NOT_MATCH_OFFICIAL';break
 if not reason:
  days=sorted(d for d in official if d<'2024-01-01')
  if not days:reason='NO_2023_EXACT_SYMBOL'
  elif any(len(official[d])!=1 for d in days):reason='AMBIGUOUS_SERIES'
  elif days[-1]!='2023-12-29':reason='INCOMPLETE_YEAR_END_CONTINUITY'
  elif Decimal(official[days[-1]][0]['CLOSE_PRICE'])!=Decimal(official[anchor[0]['date']][0]['PREV_CLOSE']):reason='YEAR_BOUNDARY_PREVIOUS_CLOSE_MISMATCH'
  else:
   for d in days:
    r=official[d][0];data.append([d+'T00:00:00+05:30']+[r[k] for k in fields])
   old={r['date']:r for r in stored[symbol] if r['date']<'2024-01-01'}
   for a in data:
    if a[0][:10] in old:
     o=old[a[0][:10]]
     if [Decimal(o[k]) for k in ('open','high','low','close','volume')]!=[Decimal(str(x)) for x in a[1:]]:reason='EXISTING_PREFIX_CONFLICT';break
 if not reason:
  status='APPROVED';p=OUT/(symbol+'-2023.json');p.write_text(json.dumps({'status':True,'message':'Official NSE full daily security reports, exact raw fields','data':data}))
  accepted.append(symbol+'\t'+hashlib.sha256(p.read_bytes()).hexdigest())
  for prev,a in zip(data,data[1:]):
   pc=Decimal(prev[4]);op=Decimal(a[1]);cl=Decimal(a[4]);d=a[0][:10]
   if abs(op-pc)>=pc*Decimal('.10') or abs(cl-pc)>=pc*Decimal('.20'):
    officialprev=Decimal(official[d][0]['PREV_CLOSE'])
    events.append([symbol,d,'UNVERIFIED',str(pc),str(officialprev),'https://archives.nseindia.com/products/content/sec_bhavdata_full_'+d[8:10]+d[5:7]+d[:4]+'.csv'])
 report.append({'symbol':symbol,'status':status,'reason':reason,'rows':len(data) if status=='APPROVED' else 0})
(ROOT/'official-approved-symbols.tsv').write_text('\n'.join(accepted)+'\n')
(ROOT/'official-verification.json').write_text(json.dumps(report,indent=2))
with (ROOT/'official-events.csv').open('w') as f:
 w=csv.writer(f);w.writerow(['symbol','date','classification','stored_previous_close','official_previous_close','source']);w.writerows(events)
summary={'symbols':len(report),'approved':len(accepted),'rows':sum(r['rows'] for r in report),'excluded_reasons':dict(Counter(r['reason'] for r in report if r['status']!='APPROVED')),'discontinuities':len(events)}
(ROOT/'official-summary.json').write_text(json.dumps(summary,indent=2));print(json.dumps(summary,indent=2))
