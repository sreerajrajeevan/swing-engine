"""Only supported V2 strategy-development data access: restricted DB role/views."""
from DevelopmentShield import protected_window,VERSION
from NsedataSeedImport import connect

class DevelopmentDataReader:
 def __init__(self,properties):
  self.connection=connect(properties)
  with self.connection.cursor() as cur:
   cur.execute('SET ROLE nse_free_dev_reader')
   cur.execute('SET default_transaction_read_only=on')
  self.connection.commit()
 def read(self,start,end,kind='universe'):
  if str(start)>str(end):raise ValueError('Invalid date range')
  if protected_window(start,end):raise PermissionError('Protected historical range is inaccessible to DEVELOPMENT_ONLY')
  view={'universe':'nse_free_development_universe','prices':'nse_free_development_prices'}.get(kind)
  if not view:raise ValueError('Only guarded universe/prices views are supported')
  with self.connection.cursor() as cur:
   cur.execute('SELECT * FROM '+view+' WHERE trade_date BETWEEN %s AND %s ORDER BY trade_date,security_id',(start,end))
   return [dict(zip([d.name for d in cur.description],r)) for r in cur.fetchall()]
 def close(self):self.connection.close()
