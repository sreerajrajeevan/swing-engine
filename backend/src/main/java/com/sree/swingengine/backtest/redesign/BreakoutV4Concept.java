package com.sree.swingengine.backtest.redesign;

import com.sree.swingengine.analysis.planning.TradePlan;
import com.sree.swingengine.backtest.*;
import com.sree.swingengine.entity.*;
import java.math.*;
import java.time.LocalDate;
import java.util.*;
import static com.sree.swingengine.analysis.strategy.StrategyAnalysisResult.Setup.BREAKOUT;

/** Development-only experimental daily structure/confirmation concepts; neither is promoted. */
public final class BreakoutV4Concept {
    private BreakoutV4Concept() {}

    public enum Confirmation { HOLD, CONTINUATION }
    public static final String RULES = "BASE_20D_TRAILING_5D_MIN_3ATR_MAX_2_SEPARATED_BASE_TOUCHES_025ATR_T1_CONFIRM_T2_OPEN_STOP025_1TO3ATR_TARGET2R3R_OVERHEAD60_MIN15R_COST5_5_10_HOLD20";
    public static final int LOOKBACK = 20, MIN_BASE_SESSIONS = 5, OVERHEAD_LOOKBACK = 60;
    public static final BigDecimal TOUCH_ATR = new BigDecimal("0.25");
    public static final BigDecimal MAX_BASE_WIDTH_ATR = new BigDecimal("3.00");
    public static final BigDecimal STOP_BUFFER_ATR = new BigDecimal("0.25");
    public static final BigDecimal MIN_STOP_ATR = new BigDecimal("1.00");
    public static final BigDecimal MAX_STOP_ATR = new BigDecimal("3.00");
    public static final BigDecimal TARGET_ONE_R = new BigDecimal("2.00");
    public static final BigDecimal TARGET_TWO_R = new BigDecimal("3.00");
    public static final BigDecimal MIN_REWARD_RISK = new BigDecimal("1.50");

    public record Structure(LocalDate signalDate, BigDecimal atr, BigDecimal resistance,
                            int baseDuration, int touchEpisodes, BigDecimal signalLow, BigDecimal signalHigh) {}

    public record Candidate(String symbol, Integer setupScore, Structure structure) {}

    public record Run(List<Candidate> signals, int confirmations, int confirmationRejected,
                      int entryRejected, int foldEndExpired, List<BacktestTrade> trades) {
        public Run { signals=List.copyOf(signals); trades=List.copyOf(trades); }
    }

    public static Optional<Candidate> candidate(TradePlan baselinePlan, BacktestEngine.History history) {
        Objects.requireNonNull(baselinePlan);Objects.requireNonNull(history);
        if (baselinePlan.getStatus()!=TradePlan.Status.ACTIONABLE || baselinePlan.getSetup()!=BREAKOUT)
            return Optional.empty();
        LocalDate signalDate=Objects.requireNonNull(baselinePlan.getEvaluationDate());
        var prices=history.prices().stream().filter(p->p.getTradingDate()!=null&&!p.getTradingDate().isAfter(signalDate))
                .sorted(Comparator.comparing(DailyPrice::getTradingDate)).toList();
        var indicators=history.indicators().stream().filter(i->i.getTradingDate()!=null&&!i.getTradingDate().isAfter(signalDate))
                .sorted(Comparator.comparing(DailyIndicator::getTradingDate)).toList();
        if(prices.size()<LOOKBACK+1||indicators.isEmpty()
                ||!prices.getLast().getTradingDate().equals(signalDate)
                ||!indicators.getLast().getTradingDate().equals(signalDate)) return Optional.empty();
        BigDecimal atr=indicators.getLast().getAtr14();
        if(!positive(atr)) return Optional.empty();
        var prior=prices.subList(prices.size()-LOOKBACK-1,prices.size()-1);
        if(prior.stream().anyMatch(p->!valid(p))) return Optional.empty();
        BigDecimal resistance=prior.stream().map(DailyPrice::getHigh).max(BigDecimal::compareTo).orElseThrow();
        int baseDuration=0;BigDecimal high=null,low=null;
        for(int k=prior.size()-1;k>=0;k--){
            var p=prior.get(k);high=high==null?p.getHigh():high.max(p.getHigh());low=low==null?p.getLow():low.min(p.getLow());
            if(high.subtract(low).compareTo(atr.multiply(MAX_BASE_WIDTH_ATR))>0)break;
            baseDuration++;
        }
        int episodes=0;boolean previousTouch=false;
        for(var p:prior.subList(prior.size()-baseDuration,prior.size())){
            boolean touch=p.getHigh().subtract(resistance).abs().compareTo(atr.multiply(TOUCH_ATR))<=0;
            if(touch&&!previousTouch)episodes++;
            previousTouch=touch;
        }
        if(baseDuration<MIN_BASE_SESSIONS||episodes<2)return Optional.empty();
        return Optional.of(new Candidate(baselinePlan.getSymbol(),baselinePlan.getSetupScore(),new Structure(signalDate,atr,resistance,baseDuration,episodes,
                prices.getLast().getLow(), prices.getLast().getHigh())));
    }

    public static Run run(BacktestEngine.History history, List<LocalDate> sessions, BacktestConfig config,
                          List<BacktestTrade> baselineBreakouts, Confirmation mode) {
        var ordered=sessions.stream().distinct().sorted().toList();
        if(!ordered.equals(sessions))throw new IllegalArgumentException("Unique ordered sessions required");
        var byDate=new HashMap<LocalDate,DailyPrice>();var duplicates=new HashSet<LocalDate>();
        for(var p:history.prices())if(p.getTradingDate()!=null&&byDate.put(p.getTradingDate(),p)!=null)duplicates.add(p.getTradingDate());
        var signals=new ArrayList<Candidate>();var trades=new ArrayList<BacktestTrade>();
        int confirmations=0,confirmationRejected=0,entryRejected=0,expired=0;
        for(var baseline:baselineBreakouts.stream().sorted(Comparator.comparing(t->t.plan().getEvaluationDate())).toList()){
            var accepted=candidate(baseline.plan(),history);if(accepted.isEmpty())continue;
            var c=accepted.get();signals.add(c);int signalIndex=ordered.indexOf(c.structure().signalDate());
            if(signalIndex<0)throw new IllegalArgumentException("Signal outside authorized fold");
            if(signalIndex+1>=ordered.size()){expired++;continue;}
            var confirmation=byDate.get(ordered.get(signalIndex+1));
            if(duplicates.contains(ordered.get(signalIndex+1))||!valid(confirmation)||confirmation.getVolume()<=0
                    ||confirmation.getClose().compareTo(mode == Confirmation.HOLD ? c.structure().resistance() : c.structure().signalHigh())<=0){confirmationRejected++;continue;}
            confirmations++;
            if(signalIndex+2>=ordered.size()){expired++;continue;}
            var entryBar=byDate.get(ordered.get(signalIndex+2));
            if(duplicates.contains(ordered.get(signalIndex+2))||entryBar==null||!positive(entryBar.getOpen())
                    ||entryBar.getOpen().compareTo(c.structure().resistance())<=0){entryRejected++;continue;}
            var plan=plan(c,confirmation,entryBar,history);
            if(plan.getStatus()!=TradePlan.Status.ACTIONABLE){entryRejected++;continue;}
            trades.add(simulateAtOpen(plan,history.prices(),ordered,config));
        }
        return new Run(signals,confirmations,confirmationRejected,entryRejected,expired,trades);
    }

    static TradePlan plan(Candidate candidate, DailyPrice confirmation, DailyPrice entryBar,
                          BacktestEngine.History history) {
        var s=candidate.structure();var entry=entryBar.getOpen();var atr=s.atr();
        var anchor=s.resistance().min(s.signalLow()).min(confirmation.getLow());
        var structuralStop=anchor.subtract(atr.multiply(STOP_BUFFER_ATR));
        var stop=structuralStop.min(entry.subtract(atr.multiply(MIN_STOP_ATR)));
        var risk=entry.subtract(stop);var reasons=new ArrayList<String>();var details=new LinkedHashMap<String,BigDecimal>();
        details.put("Frozen structural resistance",s.resistance());details.put("ATR14 at signal",atr);
        details.put("Structural invalidation anchor",anchor);details.put("Raw next-session open",entry);
        details.put("Base duration",BigDecimal.valueOf(s.baseDuration()));details.put("Resistance touch episodes",BigDecimal.valueOf(s.touchEpisodes()));
        var out=TradePlan.builder().symbol(candidate.symbol()).evaluationDate(s.signalDate())
                .tradingDate(s.signalDate()).setup(BREAKOUT).setupScore(candidate.setupScore())
                .entryMethod(TradePlan.EntryMethod.RECOVERY_HIGH_STOP).entryPrice(entry).stopLoss(stop).riskPerShare(risk)
                .calculationBreakdown(Collections.unmodifiableMap(details));
        if(!positive(stop)||risk.signum()<=0||risk.compareTo(atr.multiply(MAX_STOP_ATR))>0)
            return out.status(TradePlan.Status.NOT_ACTIONABLE).invalidationReason("V4 stop outside 0..3 ATR")
                    .reasons(List.of("Rejected at T+2 open by frozen V4 stop rule")).build();
        var prior=history.prices().stream().filter(p->p.getTradingDate()!=null&&p.getTradingDate().isBefore(s.signalDate()))
                .sorted(Comparator.comparing(DailyPrice::getTradingDate)).toList();
        prior=prior.subList(Math.max(0,prior.size()-OVERHEAD_LOOKBACK),prior.size());
        var overhead=prior.stream().map(DailyPrice::getHigh).filter(h->h.compareTo(entry)>0).min(BigDecimal::compareTo).orElse(null);
        var target1=entry.add(risk.multiply(TARGET_ONE_R));var target2=entry.add(risk.multiply(TARGET_TWO_R));
        if(overhead!=null){target1=target1.min(overhead);target2=target2.min(overhead);details.put("Nearest prior overhead high",overhead);}
        var reward1=target1.subtract(entry);
        if(reward1.compareTo(risk.multiply(MIN_REWARD_RISK))<0)
            return out.target1(target1).reward1(reward1).rewardRisk1(reward1.divide(risk,MathContext.DECIMAL128))
                    .status(TradePlan.Status.NOT_ACTIONABLE).invalidationReason("V4 target 1 reward/risk below 1.50")
                    .reasons(List.of("Rejected at T+2 open by frozen V4 reward/risk rule")).build();
        reasons.add("T+1 completed daily close held above frozen structural resistance");
        reasons.add("Market entry at actual T+2 open; no pullback-limit assumption");
        reasons.add("Baseline stop/target philosophy and costs retained");
        out.target1(target1).reward1(reward1).rewardRisk1(reward1.divide(risk,MathContext.DECIMAL128));
        if(target2.compareTo(target1)>0){var reward2=target2.subtract(entry);out.target2(target2).reward2(reward2)
                .rewardRisk2(reward2.divide(risk,MathContext.DECIMAL128));}
        return out.status(TradePlan.Status.ACTIONABLE).reasons(List.copyOf(reasons)).build();
    }

    static BacktestTrade simulateAtOpen(TradePlan plan,List<DailyPrice> prices,List<LocalDate> sessions,BacktestConfig config){
        var byDate=new HashMap<LocalDate,DailyPrice>();var duplicates=new HashSet<LocalDate>();
        for(var p:prices)if(p.getTradingDate()!=null&&byDate.put(p.getTradingDate(),p)!=null)duplicates.add(p.getTradingDate());
        int signalIndex=sessions.indexOf(plan.getEvaluationDate());
        if(signalIndex<0||signalIndex+2>=sessions.size())return pending(plan,BacktestTrade.ExitReason.DATA_END,"No T+2 entry session",null,null,null,0);
        LocalDate entryDate=sessions.get(signalIndex+2);var entryBar=byDate.get(entryDate);
        if(duplicates.contains(entryDate)||!valid(entryBar)||entryBar.getVolume()<=0)return pending(plan,BacktestTrade.ExitReason.UNAVAILABLE,"Invalid T+2 entry bar",null,null,null,0);
        BigDecimal rawEntry=entryBar.getOpen();
        if(rawEntry.compareTo(plan.getEntryPrice())!=0)return pending(plan,BacktestTrade.ExitReason.INVALID,"Frozen entry mismatch",null,null,null,0);
        BigDecimal entry=rawEntry.multiply(BigDecimal.ONE.add(config.costs().entrySlippageBps().movePointLeft(4)));
        BigDecimal risk=plan.getRiskPerShare();int holding=0;
        for(int k=signalIndex+2;k<sessions.size()&&!sessions.get(k).isAfter(config.end());k++){
            var date=sessions.get(k);var p=byDate.get(date);holding++;
            if(duplicates.contains(date)||!valid(p))return pending(plan,BacktestTrade.ExitReason.UNAVAILABLE,"Missing/invalid outcome session "+date,entryDate,rawEntry,entry,holding);
            if(p.getVolume()==0){if(holding==config.maxHoldingSessions())return pending(plan,BacktestTrade.ExitReason.UNAVAILABLE,"No volume at mandatory timeout",entryDate,rawEntry,entry,holding);continue;}
            BigDecimal exit=null;BacktestTrade.ExitReason reason=null;
            if(k>signalIndex+2){
                if(p.getOpen().compareTo(plan.getStopLoss())<=0){exit=p.getOpen();reason=BacktestTrade.ExitReason.STOP;}
                else if(p.getOpen().compareTo(plan.getTarget1())>=0){exit=plan.getTarget1();reason=BacktestTrade.ExitReason.TARGET;}
            }
            if(exit==null&&p.getLow().compareTo(plan.getStopLoss())<=0){exit=plan.getStopLoss();reason=BacktestTrade.ExitReason.STOP;}
            if(exit==null&&p.getHigh().compareTo(plan.getTarget1())>=0){exit=plan.getTarget1();reason=BacktestTrade.ExitReason.TARGET;}
            if(exit==null&&holding==config.maxHoldingSessions()){exit=p.getClose();reason=BacktestTrade.ExitReason.TIMEOUT;}
            if(exit!=null){
                var fill=exit.multiply(BigDecimal.ONE.subtract(config.costs().exitSlippageBps().movePointLeft(4)));
                var fees=entry.add(fill).multiply(config.costs().feeBpsPerSide().movePointLeft(4));
                var gross=exit.subtract(rawEntry);var net=fill.subtract(entry).subtract(fees);
                return new BacktestTrade(plan,entryDate,rawEntry,entry,date,exit,fill,reason,holding,gross,fees,net,risk,
                        net.divide(risk,MathContext.DECIMAL128),"V4 T+2 open; T1 full exit; adverse-first daily OHLC");
            }
        }
        return pending(plan,BacktestTrade.ExitReason.DATA_END,"Observation cutoff before exit",entryDate,rawEntry,entry,holding);
    }

    private static BacktestTrade pending(TradePlan plan,BacktestTrade.ExitReason reason,String message,LocalDate entryDate,
                                         BigDecimal raw,BigDecimal fill,int holding){
        return new BacktestTrade(plan,entryDate,raw,fill,null,null,null,reason,holding,null,null,null,
                plan.getRiskPerShare(),null,message);
    }
    static boolean valid(DailyPrice p){return p!=null&&positive(p.getOpen())&&positive(p.getHigh())&&positive(p.getLow())&&positive(p.getClose())
            &&p.getHigh().compareTo(p.getLow())>0&&p.getHigh().compareTo(p.getOpen())>=0&&p.getHigh().compareTo(p.getClose())>=0
            &&p.getLow().compareTo(p.getOpen())<=0&&p.getLow().compareTo(p.getClose())<=0&&p.getVolume()!=null&&p.getVolume()>=0;}
    static boolean positive(BigDecimal n){return n!=null&&n.signum()>0;}
}
