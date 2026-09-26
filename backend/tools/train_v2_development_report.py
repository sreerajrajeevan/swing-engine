#!/usr/bin/env python3
"""Fixed DEVELOPMENT-only screens and exactly two predeclared concepts. No SQL or date options."""
import csv,statistics,json
from pathlib import Path
repo=Path(__file__).resolve().parents[1]
rows=list(csv.DictReader(open(repo/'build/reports/train-v2/development/baseline-signals.csv')))
closed=[r for r in rows if r['completed']=='true' and r['setup']=='BREAKOUT']
def stats(rs):
 n=len(rs);v=[float(r['realized_r']) for r in rs];pos=sum(x for x in v if x>0);neg=-sum(x for x in v if x<0)
 return {'n':n,'win_pct':100*sum(x>0 for x in v)/n if n else None,'expectancy':sum(v)/n if n else None,'pf':pos/neg if neg else None,'not_confirmed_pct':100*sum(r['not_confirmed_half']=='true' for r in rs)/n if n else None,'definite_never_pct':100*sum(r['definitely_never_half']=='true' for r in rs)/n if n else None,'symbols':len(set(r['symbol'] for r in rs))}
screens=[('short_base','base_duration','<',5),('wide_base','base_width_atr','>',6),('isolated_resistance','resistance_touches','<',2),('near_overhead','overhead_r','<',2),('extended_breakout','breakout_atr','>=',1),('wide_candle','candle_range_atr','>=',2),('small_body','body_fraction','<',.5),('upper_wick','upper_wick_fraction','>',.25),('gap_up','gap_atr','>',.5),('ema20_extended','ema20_distance_atr','>',2),('ema50_extended','ema50_distance_atr','>',4),('unaligned','ema_alignment','<',1),('low_adx','adx','<',25),('weak_di','di_spread','<',10),('no_supertrend_buy','supertrend_buy','<',1),('high_rsi','rsi','>=',70),('macd_deceleration','macd_acceleration','<=',0),('high_stoch','stoch_k','>=',80),('high_mfi','mfi','>=',80),('low_rvol','rvol','<',1.5),('low_base_volume','volume_vs_base','<',1.5),('obv_not_rising','obv_rising','<',1),('entry_chasing','entry_extension_atr','>',.25),('stop_inside_noise','risk_to_noise','<',1),('little_resistance_clearance','resistance_stop_clearance_atr','<',.5)]
ops={'<':lambda x,y:x<y,'>':lambda x,y:x>y,'>=':lambda x,y:x>=y,'<=':lambda x,y:x<=y}
out=[]
for name,key,op,cut in screens:
 yes=[r for r in closed if ops[op](float(r[key]),cut)];no=[r for r in closed if not ops[op](float(r[key]),cut)]
 a=stats(yes);b=stats(no);out.append({'pattern':name,'definition':f'{key} {op} {cut}','condition':a,'complement':b})
 print(name, 'YES',','.join(f'{k}={v:.3f}' if isinstance(v,float) else f'{k}={v}' for k,v in a.items()),'NO',','.join(f'{k}={v:.3f}' if isinstance(v,float) else f'{k}={v}' for k,v in b.items()))
(repo/'build/reports/train-v2/development/patterns.json').write_text(json.dumps(out,indent=2))
groups={'wins':[r for r in closed if float(r['realized_r'])>0],'loss_not_confirmed':[r for r in closed if float(r['realized_r'])<0 and r['not_confirmed_half']=='true'],'loss_reached':[r for r in closed if float(r['realized_r'])<0 and r['not_confirmed_half']=='false'],'loss_definite_never':[r for r in closed if float(r['realized_r'])<0 and r['definitely_never_half']=='true']}
print('GROUPS', {k:stats(v) for k,v in groups.items()})
features=list(closed[0])[13:]
with open(repo/'build/reports/train-v2/development/feature-medians.csv','w') as f:
 w=csv.writer(f);w.writerow(['feature']+list(groups))
 for key in features:w.writerow([key]+[statistics.median(float(r[key]) for r in rs) if rs else None for rs in groups.values()])

# Exactly the two concepts declared in docs/experiments/train-v2/concepts.md.
concepts={'A':lambda r:float(r['base_duration'])>=5 and float(r['resistance_touches'])>=2 and float(r['upper_wick_fraction'])<=.25,'B':lambda r:float(r['ema_alignment'])==1 and float(r['adx'])>=25 and float(r['upper_wick_fraction'])<=.25}
report={}
for name,gate in concepts.items():
 signals=[r for r in rows if r['setup']=='BREAKOUT' and gate(r)];rs=[r for r in signals if r['completed']=='true']
 totals={}
 for r in rs:totals[r['symbol']]=totals.get(r['symbol'],0)+float(r['realized_r'])
 top=sorted(totals,key=lambda k:(-totals[k],k))[:2]
 result={'signals':len(signals),'fills':sum(r['filled']=='true' for r in signals),'completed_reduction_pct':100*(1-len(rs)/len(closed)),**stats(rs),'top_two':top,'without_top_two':stats([r for r in rs if r['symbol'] not in top]),'rejected':stats([r for r in closed if not gate(r)])}
 report[name]=result;print(name,json.dumps(result,indent=2))
(repo/'build/reports/train-v2/development/concepts.json').write_text(json.dumps(report,indent=2))
