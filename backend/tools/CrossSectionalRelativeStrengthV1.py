#!/usr/bin/env python3
"""Isolated, fixed-rule V3 DEVELOPMENT shared-portfolio research. No DB writes."""
import argparse, csv, hashlib, json, math, os, pathlib, statistics, subprocess
from collections import defaultdict, deque
from dataclasses import dataclass
from datetime import date, datetime, timedelta, timezone
from decimal import Decimal, ROUND_FLOOR
from DevelopmentUniverse import canonical, digest
from DevelopmentShield import protected_window
from DevelopmentSeverityReader import DevelopmentSeverityReader, adjusted_prices
from MechanicalEntitlementV1 import ACCOUNTING_VERSION, MechanicalAction, apply_open_entitlements, at_or_below

ROOT = pathlib.Path(__file__).resolve().parent.parent
FP = 'b225b7a77798e3204929131d794c3efa6e7ca791a7a92b55648912ef9c98c37f'
STRATEGY = 'CROSS_SECTIONAL_RELATIVE_STRENGTH_V1'
PARAMETERS = dict(history=253, returns=[126,252], stop_sessions=10, hold_sessions=20,
                  risk='0.005', stock_cap='0.125', position_cap=10, entry_fraction='0.10',
                  hold_fraction='0.25', initial_equity='1000000', start='2016-01-01', end='2022-12-30',
                  blocks='calendar_year', concentration='positive expectancy after best 5 trades and top 2 stocks removed')
COSTS = dict(entry_slippage_bps=5, exit_slippage_bps=5, fee_bps_per_side=10, stress_extra_bps_per_side=10)
D = Decimal


def validate_range(start,end):
    if start > end or protected_window(start,end):
        raise PermissionError('Protected dates/lookbacks are forbidden in DEVELOPMENT_ONLY')


def calendar():
    root=ROOT/'tools/research-calendar'
    manifest=json.loads((root/'manifest.json').read_text())
    content=(root/'nse-research-sessions-2015-2022-v1.csv').read_bytes()
    if hashlib.sha256(content).hexdigest()!=manifest['calendar_sha256']:
        raise ValueError('Research calendar fingerprint changed')
    for source in manifest['sources']:
        if hashlib.sha256((ROOT/source['path']).read_bytes()).hexdigest()!=source['sha256']:
            raise ValueError('Calendar source evidence changed')
    sessions=[date.fromisoformat(r['trading_date']) for r in csv.DictReader(content.decode().splitlines())]
    if sessions != sorted(set(sessions)):raise ValueError('Duplicate/unordered calendar')
    return sessions,manifest


def weekly_sessions(sessions):
    last={}
    for day in sessions:last[day.isocalendar()[:2]]=day
    return set(last.values())


def momentum(closes,window):
    """Simple arithmetic close returns; population realized volatility, no annualization."""
    if len(closes)<window+1:raise ValueError('Insufficient history')
    values=[float(x) for x in closes[-window-1:]]
    if any(not math.isfinite(x) or x<=0 for x in values):raise ValueError('Invalid close')
    returns=[b/a-1 for a,b in zip(values,values[1:])]
    vol=statistics.pstdev(returns)
    if vol<=0:return None
    total=values[-1]/values[0]-1
    return total/vol


def ranks(values):
    """Midrank empirical percentile. Equal metrics get equal percentiles."""
    grouped=defaultdict(list)
    for key,value in values.items():grouped[value].append(key)
    result={};before=0;n=len(values)
    for value,keys in sorted(grouped.items()):
        percentile=(before+(len(keys)-1)/2)/(n-1) if n>1 else .5
        result.update((k,percentile) for k in keys);before+=len(keys)
    return result


def rank_universe(features):
    p6=ranks({k:v[0] for k,v in features.items()});p12=ranks({k:v[1] for k,v in features.items()})
    return sorted(((k,(p6[k]+p12[k])/2) for k in features),key=lambda x:(-x[1],x[0]))


def buckets(ranking):
    # Round up fractional positions; stable securityId resolves the boundary tie.
    n=len(ranking)
    return ranking[:math.ceil(n*.10)],{k for k,_ in ranking[:math.ceil(n*.25)]}


@dataclass(frozen=True)
class Bar:
    security: str
    day: date
    symbol: str
    open: Decimal
    high: Decimal
    low: Decimal
    close: Decimal


@dataclass
class Position:
    security: str
    symbol: str
    signal: date
    entry_day: date
    entry: Decimal
    stop: Decimal
    quantity: int
    entry_fee: Decimal
    risk: Decimal
    held: int=0
    mark: Decimal=D(0)
    applied_action_ids: set=None
    entry_cost_basis: object=None
    entry_exact: object=None
    stop_exact: object=None
    mark_exact: object=None

    def __post_init__(self):
        if self.applied_action_ids is None:self.applied_action_ids=set()
        if self.entry_cost_basis is None:self.entry_cost_basis=self.entry*self.quantity


def quantity(equity,cash,entry,stop,exposure,fee_rate):
    if stop<=0 or entry<=stop or equity<=0:return 0
    limits=[equity*D('.005')/(entry-stop),equity*D('.125')/entry,
            cash/(entry*(1+fee_rate)),max(D(0),equity-exposure)/(entry*(1+fee_rate))]
    return max(0,int(min(limits).to_integral_value(rounding=ROUND_FLOOR)))


class Portfolio:
    def __init__(self,stress=0):
        self.cash=D(PARAMETERS['initial_equity']);self.initial=self.cash
        self.positions={};self.entries=[];self.exits={};self.trades=[];self.curve=[]
        self.signals=0;self.fills=0;self.filled_securities=set();self.entry_months=set();self.turnover=D(0);self.abort=None;self.skips=defaultdict(int)
        self.slip_in=D(COSTS['entry_slippage_bps'])/10000
        self.slip_out=D(COSTS['exit_slippage_bps'])/10000
        self.fee=D(COSTS['fee_bps_per_side']+stress)/10000
        self.realized=D(0);self.reserved=D(0)
        self.entitlement_ledger=[]

    def equity(self):return self.cash+sum((p.mark*p.quantity for p in self.positions.values()),D(0))

    def exit(self,key,bar,raw,reason):
        p=self.positions.pop(key);execution=raw*(1-self.slip_out)
        fee=execution*p.quantity*self.fee;net=execution*p.quantity-fee
        pnl=net-p.entry_cost_basis-p.entry_fee
        self.cash+=net;self.realized+=pnl;self.turnover+=execution*p.quantity
        self.trades.append(dict(security_id=key,symbol=p.symbol,signal_date=str(p.signal),entry_date=str(p.entry_day),
                                exit_date=str(bar.day),entry=p.entry,initial_stop=p.stop,exit=execution,quantity=p.quantity,
                                pnl=pnl,r=pnl/p.risk,holding_sessions=p.held+(reason=='STOP'),reason=reason))
        self.exits.pop(key,None)

    def step(self,day,bars,quality,ranking=None,stops=None,actions=()):
        """Open exits -> ranked open entries -> intraday stops -> close decisions.

        Entry decisions use prior close only; never entry-day liquidity/close eligibility.
        Missing/contaminated holdings halt the portfolio, never fabricated settlement.
        """
        for key in sorted(self.positions):
            if key not in bars or not quality.get(key,False):
                self.abort={'date':str(day),'security_id':key,'reason':'MISSING_BAR' if key not in bars else 'UNRESOLVED_DATA_QUALITY'}
                return False
        # Entitlements belong to overnight positions and precede open exits/stops.
        try:
            apply_open_entitlements(self.positions,day,actions,self.entitlement_ledger)
        except Exception as exc:
            self.abort={'date':str(day),'reason':getattr(exc,'code','CORPORATE_ACTION_ACCOUNTING_ERROR'),
                        'action_id':getattr(exc,'action_id',None)}
            return False
        # Mark held assets to today's OPEN before sizing; no same-day close leakage.
        for key,p in self.positions.items():p.mark=bars[key].open
        for key,reason in sorted(list(self.exits.items())):
            if key in self.positions:self.exit(key,bars[key],bars[key].open,reason)
        for key,signal,stop in self.entries:
            if key in self.positions:continue
            if len(self.positions)>=10:self.skips['POSITION_CAP']+=1;continue
            if key not in bars:self.skips['MISSING_ENTRY_OPEN']+=1;continue
            bar=bars[key]
            # Cancel if raw next-open is at/below the frozen stop, before costs.
            if bar.open<=stop:self.skips['OPEN_AT_OR_BELOW_STOP']+=1;continue
            entry=bar.open*(1+self.slip_in);equity=self.equity()
            exposure=sum((p.mark*p.quantity for p in self.positions.values()),D(0))
            q=quantity(equity,self.cash,entry,stop,exposure,self.fee)
            if not q:self.skips['CAPITAL_OR_INVALID_STOP']+=1;continue
            fee=entry*q*self.fee;self.cash-=entry*q+fee;self.turnover+=entry*q
            self.positions[key]=Position(key,bar.symbol,signal,day,entry,stop,q,fee,(entry-stop)*q,mark=bar.open)
            self.fills+=1;self.filled_securities.add(key);self.entry_months.add(str(day)[:7])
        self.entries=[];self.reserved=D(0)
        for key in sorted(list(self.positions)):
            p=self.positions[key];bar=bars[key]
            # A new holding's unresolved ex-day cannot be settled using its raw discontinuity.
            if not quality.get(key,False):
                self.abort={'date':str(day),'security_id':key,'reason':'UNRESOLVED_DATA_QUALITY'};return False
            if at_or_below(bar.open,p):self.exit(key,bar,bar.open,'STOP')
            elif at_or_below(bar.low,p):self.exit(key,bar,p.stop,'STOP')
            else:
                p.held+=1;p.mark=bar.close
                if p.held>=20:self.exits[key]='TIME'
        if ranking is not None:
            entries,hold=buckets(ranking)
            for key in sorted(self.positions):
                if key not in hold:self.exits.setdefault(key,'RANK')
            self.signals+=sum(k not in self.positions for k,_ in entries)
            self.entries=[(k,day,stops[k]) for k,_ in entries if k not in self.positions and k in stops]
            # No committed orders/notional yet: next open and quantity are unknown.
        equity=self.equity();exposure=sum((p.mark*p.quantity for p in self.positions.values()),D(0))
        assert self.cash>=0 and len(self.positions)<=10
        self.curve.append(dict(date=str(day),equity=equity,cash=self.cash,exposure=exposure,
                               positions=len(self.positions),realized_pnl=self.realized,
                               unrealized_pnl=equity-self.initial-self.realized,reserved_capital=self.reserved))
        return True


def trade_metrics(trades):
    r=[float(t['r']) for t in trades];wins=[x for x in r if x>0];loss=[x for x in r if x<0]
    return dict(completed=len(r),securities=len({t['security_id'] for t in trades}),active_months=len({t['entry_date'][:7] for t in trades}),
                wins=len(wins),losses=len(loss),win_rate=100*len(wins)/len(r) if r else None,
                expectancy_R=statistics.mean(r) if r else None,average_R=statistics.mean(r) if r else None,
                median_R=statistics.median(r) if r else None,average_win_R=statistics.mean(wins) if wins else None,
                average_loss_R=statistics.mean(loss) if loss else None,profit_factor=sum(wins)/-sum(loss) if loss else None)


def metrics(portfolio,weeks,universe):
    trades=portfolio.trades;out=trade_metrics(trades);curve=portfolio.curve
    reasons=defaultdict(int)
    for t in trades:reasons[t['reason']]+=1
    yearly={}
    # Predeclared whole calendar years, including blocks without completed trades.
    for year in range(2016,2023):yearly[str(year)]=trade_metrics([t for t in trades if t['entry_date'].startswith(str(year))])
    by_security=defaultdict(float)
    for t in trades:by_security[t['security_id']]+=float(t['pnl'])
    top=sorted(by_security.items(),key=lambda x:(-x[1],x[0]));best=sorted(trades,key=lambda t:(-t['r'],t['security_id'],t['entry_date']))
    best_pnl=sorted(trades,key=lambda t:(-t['pnl'],t['security_id'],t['entry_date']))
    peak=float(portfolio.initial);drawdown=0
    for c in curve:
        value=float(c['equity']);peak=max(peak,value);drawdown=max(drawdown,1-value/peak)
    years=(date.fromisoformat(curve[-1]['date'])-date.fromisoformat(curve[0]['date'])).days/365.25 if len(curve)>1 else 0
    valid=portfolio.abort is None
    final=float(curve[-1]['equity']) if curve else float(portfolio.initial)
    out.update(ranking_weeks=weeks,eligible_universe_median=statistics.median(universe) if universe else 0,
               entry_signals=portfolio.signals,filled_trades=portfolio.fills,filled_distinct_securities=len(portfolio.filled_securities),filled_active_months=len(portfolio.entry_months),open_positions=len(portfolio.positions),
               exit_counts=dict(reasons),exit_rates={k:100*v/len(trades) for k,v in reasons.items()} if trades else {},
               average_holding=statistics.mean(t['holding_sessions'] for t in trades) if trades else None,
               final_equity=final,CAGR=(final/float(portfolio.initial))**(1/years)-1 if years and valid else None,
               max_drawdown=drawdown if valid else None,portfolio_reporting_valid=valid,data_quality_stop=portfolio.abort,
               cumulative_turnover=float(portfolio.turnover)/statistics.mean(float(c['equity']) for c in curve) if curve else 0,
               average_positions=statistics.mean(c['positions'] for c in curve) if curve else 0,
               max_positions=max((c['positions'] for c in curve),default=0),
               average_gross_exposure=statistics.mean(float(c['exposure']/c['equity']) for c in curve) if curve else 0,
               max_gross_exposure=max((float(c['exposure']/c['equity']) for c in curve),default=0),
               average_cash_utilization=statistics.mean(float(1-c['cash']/c['equity']) for c in curve) if curve else 0,
               best_5_R_contribution=sum(float(t['r']) for t in best[:5]),
               best_5_net_pnl=sum(float(t['pnl']) for t in best_pnl[:5]),
               total_net_pnl=sum(float(t['pnl']) for t in trades),total_R=sum(float(t['r']) for t in trades),
               best_5_R_share=sum(float(t['r']) for t in best[:5])/sum(float(t['r']) for t in trades) if sum(float(t['r']) for t in trades) else None,
               top_1_net_pnl_share=top[0][1]/sum(by_security.values()) if top and sum(by_security.values()) else None,
               top_5_net_pnl_share=sum(v for _,v in top[:5])/sum(by_security.values()) if sum(by_security.values()) else None,
               worst_5_trades=best[-5:],top_security=top[:1],top_5_securities=top[:5],
               without_best_5=trade_metrics(best[5:]),without_top_2_stocks=trade_metrics([t for t in trades if t['security_id'] not in {k for k,_ in top[:2]}]),
               yearly=yearly,sequential_blocks=yearly,skipped_entries=dict(portfolio.skips),last_processed=curve[-1]['date'] if curve else None)
    return out


def decision(primary,stress):
    gates=dict(completed_200=primary['completed']>=200,securities_100=primary['securities']>=100,
               active_months_18=primary['active_months']>=18,
               expectancy_010=(primary['expectancy_R'] or -1)>=.10,
               PF_120=(primary['profit_factor'] or 0)>=1.20,
               sequential_75=sum((x['expectancy_R'] or -1)>0 for x in primary['sequential_blocks'].values())/7>=.75,
               stress_positive=(stress['expectancy_R'] or -1)>0,
               best5_removed_positive=(primary['without_best_5']['expectancy_R'] or -1)>0,
               top2_removed_positive=(primary['without_top_2_stocks']['expectancy_R'] or -1)>0,
               portfolio_data_complete=primary['portfolio_reporting_valid'] and stress['portfolio_reporting_valid'])
    if not all(gates[k] for k in ('completed_200','securities_100','active_months_18','portfolio_data_complete')):status='INSUFFICIENT EVIDENCE'
    else:status='PASSED' if all(gates.values()) else 'FAILED'
    return dict(classification=status,gates=gates)


class GuardedFeed:
    """Only guarded V3 views; month chunks are bounded before every query."""
    def __init__(self,reader,sessions):
        if reader.fingerprint!=FP:raise ValueError('Wrong frozen V3 fingerprint')
        self.reader=reader;self.sessions=sessions
        with reader.connection.cursor() as q:
            q.execute("SELECT * FROM nse_free_development_v3_factors WHERE ex_date<='2022-12-30' AND first_observed_session<='2022-12-30' ORDER BY action_id")
            self.factors=[dict(zip([d.name for d in q.description],r)) for r in q.fetchall()]
        # The guarded factor view contains only confirmed, resolved, exact,
        # mechanically adjustable canonical actions.
        self.actions_by_day=defaultdict(list)
        for f in self.factors:
            day=f['ex_date']
            self.actions_by_day[day].append(MechanicalAction(
                action_id=str(f['action_id']),security_id=str(f['security_id']),ex_date=day,
                first_observed_session=f['first_observed_session'],action_type='COMBINED_MECHANICAL',
                canonical_status='CONFIRMED',adjustment_eligibility='MECHANICAL_ADJUSTABLE',
                price_factor_numerator=int(f['numerator']),price_factor_denominator=int(f['denominator'])))
        self.input_hash=hashlib.sha256();self.row_counts=defaultdict(int)

    def days(self,start,end):
        validate_range(str(start),str(end));current=date(start.year,start.month,1)
        while current<=end:
            following=(current.replace(day=28)+timedelta(days=4)).replace(day=1)
            a=max(start,current);b=min(end,following-timedelta(days=1));validate_range(str(a),str(b))
            prices=self.reader.read(a,b,'prices');universe=self.reader.read(a,b)
            by_day=defaultdict(dict);flags=defaultdict(dict)
            for r in prices:
                ds=r['trade_date'];key=str(r['security_id'])
                if ds not in self.sessions:raise ValueError('Price row outside verified NSE calendar')
                if key in by_day[ds]:raise ValueError('Duplicate security/session')
                bar=Bar(key,ds,r['symbol'],*(D(r[c]) for c in ('open','high','low','close')))
                by_day[ds][key]=bar;self.input_hash.update(canonical(r).encode()+b'\n');self.row_counts['prices']+=1
            for r in universe:
                flags[r['trade_date']][str(r['security_id'])]=r
                self.input_hash.update(canonical(r).encode()+b'\n');self.row_counts['universe']+=1
            for day in self.sessions:
                if a<=day<=b:yield day,by_day.get(day,{}),flags.get(day,{})
            current=following


def simulate(feed,sessions):
    history=defaultdict(lambda:deque(maxlen=253));weekly=weekly_sessions(sessions)
    indices={day:i for i,day in enumerate(sessions)};portfolios=[Portfolio(),Portfolio(10)]
    weeks=0;sizes=[];missing_windows=0
    for day,bars,flags in feed.days(date(2015,1,1),date.fromisoformat(PARAMETERS['end'])):
        for key,bar in bars.items():history[key].append(bar)
        if day<date.fromisoformat(PARAMETERS['start']):continue
        ranking=None;stops={}
        if day in weekly:
            features={}
            expected=sessions[max(0,indices[day]-252):indices[day]+1]
            for key,flag in flags.items():
                if not flag['development_research_eligible']:continue
                validate_range(str(flag['history_start']),str(day))
                h=list(history[key])
                if len(h)!=253 or [b.day for b in h]!=expected:
                    missing_windows+=1;continue
                raw=[dict(security_id=key,trade_date=b.day,open=b.open,high=b.high,low=b.low,close=b.close) for b in h]
                adjusted=adjusted_prices(raw,feed.factors,day)
                closes=[r['close'] for r in adjusted]
                m6=momentum(closes,126);m12=momentum(closes,252)
                if m6 is None or m12 is None:continue
                features[key]=(m6,m12);stops[key]=min(r['low'] for r in adjusted[-10:])
            ranking=rank_universe(features);weeks+=1;sizes.append(len(ranking))
        # Liquidity/history exclusions do not manufacture exits. Unresolved action/identity
        # evidence does invalidate an open-position valuation and halts further simulation.
        quality={k:not any(r.get(f,False) for f in ('action_quarantined','source_conflict','instrument_excluded','protected_window')) for k,r in flags.items()}
        actions=feed.actions_by_day.get(day,())
        ok=[p.step(day,bars,quality,ranking,stops,actions) for p in portfolios]
        if not all(ok):break
    results=[metrics(p,weeks,sizes) for p in portfolios]
    return dict(accounting_version=ACCOUNTING_VERSION,primary=results[0],stress_10bp_per_side=results[1],decision=decision(*results),
                missing_canonical_history_windows=missing_windows,input_rows=dict(feed.row_counts),
                input_sha256=feed.input_hash.hexdigest(),trades={'primary':portfolios[0].trades,'stress':portfolios[1].trades},
                entitlement_ledgers={'primary':portfolios[0].entitlement_ledger,'stress':portfolios[1].entitlement_ledger},
                equity_curves={'primary':portfolios[0].curve,'stress':portfolios[1].curve})


def claim(path,manifest):
    # A local immutable run claim; no existing research claim/table is modified.
    with open(path,'x') as f:f.write(json.dumps(manifest,indent=2,sort_keys=True,default=str)+'\n')


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--db-properties',default=str(ROOT/'src/main/resources/application.properties'))
    parser.add_argument('--output',default=str(ROOT/'docs/research-runs/cross-sectional-relative-strength-v1'));args=parser.parse_args()
    if pathlib.Path(args.output).resolve()!=(ROOT/'docs/research-runs/cross-sectional-relative-strength-v1').resolve():
        raise ValueError('Fixed one-time output/claim directory required')
    sessions,cm=calendar();validate_range('2015-01-01',PARAMETERS['end'])
    protocol=json.loads((ROOT/'docs/cross-sectional-relative-strength-v1-protocol.json').read_text())
    if protocol['parameters']!=PARAMETERS or protocol['costs']!=COSTS or protocol['dataset_fingerprint']!=FP:raise ValueError('Frozen protocol mismatch')
    if protocol['implementation_sha256']!=hashlib.sha256(pathlib.Path(__file__).read_bytes()).hexdigest():raise ValueError('Frozen implementation changed')
    if protocol['calendar_sha256']!=cm['calendar_sha256']:raise ValueError('Frozen calendar mismatch')
    reader=DevelopmentSeverityReader(args.db_properties)
    out=pathlib.Path(args.output);out.mkdir(parents=True,exist_ok=True)
    manifest=dict(strategy=STRATEGY,dataset='NSE-FREE-DEV-2015-2026-V3',dataset_fingerprint=FP,
                  accounting_version=ACCOUNTING_VERSION,
                  protocol_sha256=digest(protocol),parameters=PARAMETERS,costs=COSTS,calendar_sha256=cm['calendar_sha256'],
                  implementation_sha256=hashlib.sha256(pathlib.Path(__file__).read_bytes()).hexdigest(),
                  git_commit=subprocess.check_output(['git','rev-parse','HEAD'],cwd=ROOT,text=True).strip(),
                  run_timestamp=datetime.now(timezone.utc).isoformat(),working_tree_dirty=True)
    try:
        feed=GuardedFeed(reader,sessions);claim(out/'claim.json',manifest)
        result=simulate(feed,sessions);fp=digest(result)
        manifest.update(result_fingerprint=fp,trade_count=result['primary']['completed'],input_sha256=result['input_sha256'])
        (out/'result.json').write_text(json.dumps(result,indent=2,sort_keys=True,default=str)+'\n')
        (out/'manifest.json').write_text(json.dumps(manifest,indent=2,sort_keys=True,default=str)+'\n')
        print(json.dumps({k:v for k,v in result.items() if k not in ('trades','equity_curves')},indent=2,sort_keys=True,default=str))
    finally:reader.close()


if __name__=='__main__':main()
