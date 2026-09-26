#!/usr/bin/env python3
"""Summarize the fixed DEVELOPMENT audit CSV. No database or date options."""
import csv, json, math, statistics
from pathlib import Path

ROOT=Path(__file__).resolve().parents[1]
SOURCE=ROOT/'build/reports/breakout-mechanics-development/audits.csv'
OUT=ROOT/'build/reports/breakout-mechanics-development/summary.json'
rows=list(csv.DictReader(SOURCE.open()))
completed=[r for r in rows if r['completed']=='true']
losses=[r for r in completed if float(r['realized_r'])<0]

def metrics(sample):
    closed=[r for r in sample if r['completed']=='true']
    rs=[float(r['realized_r']) for r in closed]
    wins=[x for x in rs if x>0]; losing=[x for x in rs if x<0]
    return {
        'trades':len(closed),'wins':len(wins),'losses':len(losing),
        'win_rate':100*len(wins)/len(closed) if closed else None,
        'expectancy':statistics.mean(rs) if rs else None,
        'profit_factor':sum(wins)/-sum(losing) if losing else None,
        'loss_share':100*len(losing)/len(losses) if losses else None,
        'median_mfe':statistics.median(float(r['mfe_r']) for r in closed) if closed else None,
        'median_mae':statistics.median(float(r['mae_r']) for r in closed) if closed else None,
        'median_fill_delay':statistics.median(int(r['fill_delay']) for r in closed) if closed else None,
        'median_base_duration':statistics.median(int(r['base_duration']) for r in closed) if closed else None,
        'median_base_width_atr':statistics.median(float(r['base_width_atr']) for r in closed) if closed else None,
        'median_entry_open_atr':statistics.median(float(r['entry_open_atr']) for r in closed if r['entry_open_atr']) if closed else None,
    }

flags={
    'STRUCTURE_FAILED_AT_FILL':lambda r:r['entry_below_resistance']=='true',
    'GAP_AND_FADE':lambda r:r['gap_and_fade']=='true',
    'FAILED_RETEST_WITHIN_3':lambda r:r['closed_below_first3']=='true',
    'NO_3_SESSION_CLOSE_FOLLOW_THROUGH':lambda r:r['no_close_half_first3']=='true',
    'FAST_STOP_WITHIN_3':lambda r:r['stopped_within3']=='true',
    'FAVORABLE_THEN_REVERSAL':lambda r:r['failure_type']=='FAVORABLE_THEN_REVERSAL',
    'WEAK_BASE_PROXY':lambda r:int(r['base_duration'])<5 or int(r['touch_episodes'])<2,
    'OVERHEAD_WITHIN_2R':lambda r:float(r['older_overhead_r'])<2,
    'STOP_INSIDE_PRIOR_BAR_NOISE':lambda r:float(r['stop_to_noise'])<1,
    'LATE_FILL_DAY_2_OR_3':lambda r:int(r['fill_delay'])>=2,
}

summary={
    'population':{'signals':len(rows),'filled':sum(r['filled']=='true' for r in rows),'completed':len(completed),
                  'expired':sum(r['exit_reason']=='ENTRY_EXPIRED' for r in rows),'losses':len(losses)},
    'primary_failure_types':{},'overlapping_patterns':{},'ambiguities':{},'setup_groups':{},'examples':{}
}
for name in sorted(set(r['failure_type'] for r in losses)):
    summary['primary_failure_types'][name]=metrics([r for r in losses if r['failure_type']==name])
for name,test in flags.items():summary['overlapping_patterns'][name]=metrics([r for r in completed if test(r)])
for name in ['signal_cross_retest_same_bar','intraday_limit_fill','entry_stop_same_bar','entry_target_same_bar',
             'entry_half_stop_same_bar','retest_continuation_same_bar','entry_mfe_order_unknown','stop_target_order_unknown']:
    population=rows if name=='signal_cross_retest_same_bar' else [r for r in rows if r['filled']=='true']
    count=sum(r[name]=='true' for r in population)
    summary['ambiguities'][name]={'count':count,'denominator':len(population),'percent':100*count/len(population) if population else None}
groups={
    'short_base':[r for r in completed if int(r['base_duration'])<5],
    'developed_base':[r for r in completed if int(r['base_duration'])>=5],
    'single_touch_episode':[r for r in completed if int(r['touch_episodes'])<2],
    'multiple_touch_episodes':[r for r in completed if int(r['touch_episodes'])>=2],
    'compressed_last5':[r for r in completed if float(r['compression_ratio'])<1],
    'not_compressed':[r for r in completed if float(r['compression_ratio'])>=1],
    'contracting_base_volume':[r for r in completed if float(r['base_volume_contraction'])<1],
    'noncontracting_base_volume':[r for r in completed if float(r['base_volume_contraction'])>=1],
}
for name,sample in groups.items():summary['setup_groups'][name]=metrics(sample)
for label,sample in {
    'winner':[r for r in completed if float(r['realized_r'])>0],
    'immediate_loss':[r for r in losses if r['stopped_within3']=='true'],
    'no_follow_through':[r for r in losses if r['no_close_half_first3']=='true'],
    'favorable_then_stopped':[r for r in losses if r['failure_type']=='FAVORABLE_THEN_REVERSAL'],
    'expired':[r for r in rows if r['exit_reason']=='ENTRY_EXPIRED'],
}.items():
    if sample:
        ranked=sorted(sample,key=lambda r:(abs((float(r['realized_r']) if r['realized_r'] else 0)-statistics.median(float(x['realized_r']) if x['realized_r'] else 0 for x in sample)),r['symbol'],r['signal_date']))
        r=ranked[0];summary['examples'][label]={k:r[k] for k in ['symbol','signal_date','entry_date','exit_date','exit_reason','realized_r','failure_type','signal_window','post_window','exit_bar']}
OUT.write_text(json.dumps(summary,indent=2,allow_nan=True)+'\n')
print(json.dumps(summary,indent=2,allow_nan=True))
