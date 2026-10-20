"""Guarded V3 data access with official-engine-generated causal analytical factors."""
import json
from DevelopmentUniverse import digest
from decimal import Decimal,localcontext
from fractions import Fraction
from DevelopmentShield import protected_window
from NsedataSeedImport import connect

def adjusted_prices(raw,factors,as_of):
 """Apply exact official rational factors to pre-ex observations only; no hints."""
 active=[f for f in factors if str(f['ex_date'])<=str(as_of) and str(f['first_observed_session'])<=str(as_of)]
 if len({str(f['action_id']) for f in active})!=len(active):raise ValueError('Duplicate official action')
 result=[]
 for source in raw:
  if str(source['trade_date'])>str(as_of):continue
  row=dict(source);ratio=Fraction(1)
  for f in active:
   if str(f['security_id'])==str(row['security_id']) and str(row['trade_date'])<str(f['ex_date']):ratio*=Fraction(int(f['numerator']),int(f['denominator']))
  for col in ('open','high','low','close','prev_close'):
   if row.get(col) is not None:
    with localcontext() as ctx:
     ctx.prec=34;value=Fraction(Decimal(row[col]))*ratio;row[col]=Decimal(value.numerator)/Decimal(value.denominator)
  result.append(row)
 return result

class DevelopmentSeverityReader:
 def __init__(self,properties):
  self.connection=connect(properties)
  with self.connection.cursor() as q:q.execute('SET ROLE nse_free_dev_v3_reader');q.execute('SET default_transaction_read_only=on')
  self.connection.commit()
  with self.connection.cursor() as q:
   q.execute('SELECT dataset_version,dataset_tag,fingerprint,manifest_json FROM nse_free_development_v3_manifest');record=q.fetchone()
   if not record or record[0]!='NSE-FREE-DEV-2015-2026-V3' or record[1]!='DEVELOPMENT_ONLY' or digest(json.loads(record[3]))!=record[2]:
    self.connection.close();raise ValueError('Frozen V3 manifest failed')
  self.fingerprint=record[2]
 def read(self,start,end,kind='universe'):
  if str(start)>str(end):raise ValueError('Invalid range')
  if protected_window(start,end):raise PermissionError('Protected dates are inaccessible to DEVELOPMENT_ONLY')
  view={'universe':'nse_free_development_v3_universe','prices':'nse_free_development_v3_prices'}.get(kind)
  if not view:raise ValueError('Only guarded universe/prices are supported')
  with self.connection.cursor() as q:
   q.execute('SELECT * FROM '+view+' WHERE trade_date BETWEEN %s AND %s ORDER BY trade_date,security_id',(start,end))
   return [dict(zip([d.name for d in q.description],r)) for r in q.fetchall()]
 def analytical_history(self,security_id,as_of):
  eligible=[r for r in self.read(as_of,as_of) if str(r['security_id'])==str(security_id)]
  if not eligible or not eligible[0]['development_research_eligible']:raise PermissionError('No clean accessible development history')
  start=eligible[0]['history_start']
  if protected_window(start,as_of):raise PermissionError('Protected lookback')
  raw=[r for r in self.read(start,as_of,'prices') if str(r['security_id'])==str(security_id)]
  with self.connection.cursor() as q:
   q.execute('SELECT * FROM nse_free_development_v3_factors WHERE security_id=%s AND ex_date<=%s AND first_observed_session<=%s',(str(security_id),as_of,as_of))
   factors=[dict(zip([d.name for d in q.description],r)) for r in q.fetchall()]
  return adjusted_prices(raw,factors,as_of)
 def close(self):self.connection.close()
