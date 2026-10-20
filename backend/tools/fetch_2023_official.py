import csv,urllib.request,time,concurrent.futures,pathlib,json
root=pathlib.Path('build/reports/historical-2023/nse-official');root.mkdir(exist_ok=True)
sessions=[r['trading_date'] for r in csv.DictReader(open('src/main/resources/market-data/nse-equity-sessions-2023-2026.csv')) if r['trading_date']<='2024-01-02']
def fetch(d):
 out=root/(d+'.csv')
 if out.exists():return d,'cached',len(out.read_bytes())
 stamp=d[8:10]+d[5:7]+d[:4];url=f'https://archives.nseindia.com/products/content/sec_bhavdata_full_{stamp}.csv'
 for n in range(3):
  try:
   data=urllib.request.urlopen(urllib.request.Request(url,headers={'User-Agent':'Mozilla/5.0'}),timeout=30).read()
   if not data.startswith(b'SYMBOL,'):raise ValueError('not an NSE full bhavcopy')
   out.write_bytes(data);return d,'ok',len(data)
  except Exception as e:
   if n==2:return d,str(e),0
   time.sleep(2)
with concurrent.futures.ThreadPoolExecutor(max_workers=3) as ex:
 results=list(ex.map(fetch,sessions))
print(json.dumps({'requested':len(results),'success':sum(r[2]>0 for r in results),'failures':[r for r in results if r[2]==0]}))
(root/'download-manifest.json').write_text(json.dumps(results))
