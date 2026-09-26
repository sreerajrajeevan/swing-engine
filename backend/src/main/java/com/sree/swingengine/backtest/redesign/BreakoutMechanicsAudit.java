package com.sree.swingengine.backtest.redesign;

import com.sree.swingengine.analysis.planning.TradePlan;
import com.sree.swingengine.backtest.BacktestEngine;
import com.sree.swingengine.backtest.BacktestTrade;
import com.sree.swingengine.backtest.diagnostics.DiagnosticTrade;
import com.sree.swingengine.entity.DailyIndicator;
import com.sree.swingengine.entity.DailyPrice;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static com.sree.swingengine.analysis.strategy.StrategyAnalysisResult.Setup.BREAKOUT;

/** DEVELOPMENT-only descriptive mechanics. Signal fields never read post-signal bars. */
public final class BreakoutMechanicsAudit {
    private BreakoutMechanicsAudit() {}

    public enum FailureType {
        NOT_A_COMPLETED_LOSS,
        STRUCTURE_FAILED_AT_FILL,
        GAP_AND_FADE,
        FAILED_RETEST,
        FAVORABLE_THEN_REVERSAL,
        DEFINITE_NO_FOLLOW_THROUGH,
        AMBIGUOUS_NO_FOLLOW_THROUGH,
        OTHER_LOSS
    }

    public record BarEvent(int sessionOffset, LocalDate date, double open, double high,
                           double low, double close, long volume) {}

    /** Every field is fixed at signal T from T or earlier bars. */
    public record SignalStructure(
            double atr, double resistance, int resistanceAgeSessions,
            int resistanceTouches, int resistanceTouchEpisodes, int failedAttemptBars,
            double resistanceProminenceAtr, int baseDuration,
            double baseWidthAtr, double compressionRatio,
            double baseVolumeContractionRatio, double breakoutVolumeExpansion,
            double breakoutDistanceAtr, double signalGapAtr,
            double signalRangeAtr, double signalBodyFraction,
            double signalUpperWickFraction, double signalCloseLocation,
            double olderOverheadDistanceAtr, double olderOverheadDistanceR,
            double plannedEntry, double entryExtensionAtr, double plannedStop,
            double stopDistanceAtr, double stopToMedianRangeRatio) {}

    /** Post-signal description. It is never accepted as a strategy input. */
    public record OutcomeSequence(
            boolean filled, int fillDelaySessions, Double rawEntry,
            Double entryOpenFromResistanceAtr, Double entryCloseFromResistanceAtr,
            boolean entryAtOpen, boolean entryBelowOrAtResistance,
            boolean retestedResistanceFirstThree, boolean heldResistanceOnRetestClose,
            boolean closedBelowResistanceFirstThree, boolean gapAndFade,
            boolean noCloseHalfRFirstThree, boolean stoppedWithinThree,
            Double mfeR, Double maeR, FailureType failureType,
            List<BarEvent> signalWindow, List<BarEvent> firstThreeAfterSignal,
            BarEvent exitBar) {
        public OutcomeSequence {
            signalWindow=List.copyOf(signalWindow);
            firstThreeAfterSignal=List.copyOf(firstThreeAfterSignal);
        }
    }

    public record Ambiguity(
            boolean signalCrossAndRetestSameBar,
            boolean intradayLimitFill,
            boolean entryAndStopSameBar,
            boolean entryAndTargetSameBar,
            boolean entryHalfRAndStopSameBar,
            boolean retestAndContinuationSameBar,
            boolean entryBarMfeOrderingUnknown,
            boolean stopTargetOrderUnknown) {}

    public record Audit(BacktestTrade trade, SignalStructure signal,
                        OutcomeSequence outcome, Ambiguity ambiguity) {}

    public static Audit extract(BacktestTrade trade, BacktestEngine.History history,
                                List<LocalDate> sessions, DiagnosticTrade diagnosed) {
        Objects.requireNonNull(trade); Objects.requireNonNull(history); Objects.requireNonNull(sessions);
        var plan=trade.plan();
        if(plan.getSetup()!=BREAKOUT) throw new IllegalArgumentException("BREAKOUT required");
        LocalDate signalDate=Objects.requireNonNull(plan.getEvaluationDate());
        var prices=history.prices().stream().filter(p->p.getTradingDate()!=null)
                .sorted(Comparator.comparing(DailyPrice::getTradingDate)).toList();
        var prefix=prices.stream().filter(p->!p.getTradingDate().isAfter(signalDate)).toList();
        var indicators=history.indicators().stream().filter(i->i.getTradingDate()!=null&&!i.getTradingDate().isAfter(signalDate))
                .sorted(Comparator.comparing(DailyIndicator::getTradingDate)).toList();
        if(prefix.size()<61||indicators.isEmpty()||!prefix.getLast().getTradingDate().equals(signalDate)
                ||!indicators.getLast().getTradingDate().equals(signalDate))
            throw new IllegalArgumentException("Causal 60-session signal history required");
        var signal=prefix.getLast();var indicator=indicators.getLast();double atr=d(indicator.getAtr14());
        if(atr<=0)throw new IllegalArgumentException("Positive signal ATR required");
        var prior60=prefix.subList(prefix.size()-61,prefix.size()-1);
        var prior20=prior60.subList(prior60.size()-20,prior60.size());
        double resistance=prior20.stream().mapToDouble(p->d(p.getHigh())).max().orElseThrow();
        int latestResistanceIndex=-1,touches=0,episodes=0,failedAttempts=0;boolean previousTouch=false;
        for(int k=0;k<prior20.size();k++){
            var p=prior20.get(k);boolean touch=Math.abs(d(p.getHigh())-resistance)<=.25*atr;
            if(touch){touches++;latestResistanceIndex=k;if(!previousTouch)episodes++;
                if(d(p.getClose())<resistance)failedAttempts++;}
            previousTouch=touch;
        }
        var highDistribution=prior20.stream().mapToDouble(p->d(p.getHigh())).sorted().toArray();
        double medianHigh=(highDistribution[9]+highDistribution[10])/2;
        double floor=prior20.stream().mapToDouble(p->d(p.getLow())).min().orElseThrow();
        int baseDuration=0;double runHigh=Double.NEGATIVE_INFINITY,runLow=Double.POSITIVE_INFINITY;
        for(int k=prior20.size()-1;k>=0;k--){var p=prior20.get(k);runHigh=Math.max(runHigh,d(p.getHigh()));runLow=Math.min(runLow,d(p.getLow()));
            if(runHigh-runLow>3*atr)break;baseDuration++;}
        var last5=prior20.subList(15,20);var first15=prior20.subList(0,15);
        double last5Range=last5.stream().mapToDouble(p->d(p.getHigh())-d(p.getLow())).average().orElseThrow();
        double first15Range=first15.stream().mapToDouble(p->d(p.getHigh())-d(p.getLow())).average().orElseThrow();
        double last5Volume=last5.stream().mapToLong(DailyPrice::getVolume).average().orElseThrow();
        double first15Volume=first15.stream().mapToLong(DailyPrice::getVolume).average().orElseThrow();
        double baseMeanVolume=prior20.stream().mapToLong(DailyPrice::getVolume).average().orElseThrow();
        var ranges=prior20.stream().mapToDouble(p->d(p.getHigh())-d(p.getLow())).sorted().toArray();
        double medianRange=(ranges[9]+ranges[10])/2;
        double entry=d(plan.getEntryPrice()),risk=d(plan.getRiskPerShare()),stop=d(plan.getStopLoss());
        double olderOverhead=prior60.subList(0,40).stream().mapToDouble(p->d(p.getHigh()))
                .filter(h->h>entry).min().orElse(Double.POSITIVE_INFINITY);
        var structure=new SignalStructure(atr,resistance,19-latestResistanceIndex,touches,episodes,failedAttempts,
                (resistance-medianHigh)/atr,baseDuration,(resistance-floor)/atr,
                first15Range==0?Double.NaN:last5Range/first15Range,
                first15Volume==0?Double.NaN:last5Volume/first15Volume,
                baseMeanVolume==0?Double.NaN:signal.getVolume()/baseMeanVolume,
                (d(signal.getClose())-resistance)/atr,
                (d(signal.getOpen())-d(prior20.getLast().getClose()))/atr,
                (d(signal.getHigh())-d(signal.getLow()))/atr,
                Math.abs(d(signal.getClose())-d(signal.getOpen()))/(d(signal.getHigh())-d(signal.getLow())),
                (d(signal.getHigh())-Math.max(d(signal.getOpen()),d(signal.getClose())))/(d(signal.getHigh())-d(signal.getLow())),
                (d(signal.getClose())-d(signal.getLow()))/(d(signal.getHigh())-d(signal.getLow())),
                (olderOverhead-resistance)/atr,(olderOverhead-entry)/risk,
                entry,(entry-resistance)/atr,stop,risk/atr,risk/medianRange);

        var byDate=new HashMap<LocalDate,DailyPrice>();for(var p:prices)byDate.put(p.getTradingDate(),p);
        int signalIndex=sessions.indexOf(signalDate);
        if(signalIndex<0)throw new IllegalArgumentException("Signal outside DEVELOPMENT sessions");
        var signalWindow=new ArrayList<BarEvent>();
        for(int k=Math.max(0,prefix.size()-6);k<prefix.size();k++)signalWindow.add(event(k-(prefix.size()-1),prefix.get(k)));
        var post=new ArrayList<BarEvent>();
        for(int k=1;k<=3&&signalIndex+k<sessions.size();k++){
            var p=byDate.get(sessions.get(signalIndex+k));if(p!=null)post.add(event(k,p));
        }
        DailyPrice entryBar=trade.entryDate()==null?null:byDate.get(trade.entryDate());
        DailyPrice exitPrice=trade.exitDate()==null?null:byDate.get(trade.exitDate());
        int fillDelay=trade.entryDate()==null?0:sessions.indexOf(trade.entryDate())-signalIndex;
        boolean entryAtOpen=entryBar!=null&&trade.rawEntryPrice()!=null&&trade.rawEntryPrice().compareTo(entryBar.getOpen())==0;
        boolean belowResistance=trade.rawEntryPrice()!=null&&d(trade.rawEntryPrice())<=resistance;
        var firstThreeHolding=sessions.stream().filter(x->trade.entryDate()!=null&&!x.isBefore(trade.entryDate()))
                .limit(3).map(byDate::get).filter(Objects::nonNull).toList();
        boolean retested=firstThreeHolding.stream().anyMatch(p->d(p.getLow())<=resistance);
        boolean held=firstThreeHolding.stream().anyMatch(p->d(p.getLow())<=resistance&&d(p.getClose())>=resistance);
        boolean closedBelow=firstThreeHolding.stream().anyMatch(p->d(p.getClose())<resistance);
        boolean gapFade=entryBar!=null&&d(entryBar.getOpen())>resistance&&d(entryBar.getClose())<resistance;
        boolean noCloseHalf=trade.rawEntryPrice()!=null&&firstThreeHolding.stream()
                .noneMatch(p->d(p.getClose())>=d(trade.rawEntryPrice())+.5*risk);
        boolean fastStop=trade.exitReason()==BacktestTrade.ExitReason.STOP&&trade.holdingSessions()<=3;
        Double mfe=diagnosed==null?null:diagnosed.outcome().mfeR();
        Double mae=diagnosed==null?null:diagnosed.outcome().maeR();
        var failure=classify(trade,belowResistance,gapFade,closedBelow,mfe,diagnosed,history);
        var outcome=new OutcomeSequence(trade.filled(),fillDelay,
                trade.rawEntryPrice()==null?null:d(trade.rawEntryPrice()),
                entryBar==null?null:(d(entryBar.getOpen())-resistance)/atr,
                entryBar==null?null:(d(entryBar.getClose())-resistance)/atr,
                entryAtOpen,belowResistance,retested,held,closedBelow,gapFade,noCloseHalf,fastStop,mfe,mae,failure,
                signalWindow,post,exitPrice==null?null:event(sessions.indexOf(trade.exitDate())-signalIndex,exitPrice));

        boolean signalCrossRetest=d(signal.getLow())<=resistance&&d(signal.getHigh())>=resistance;
        boolean intradayFill=entryBar!=null&&d(entryBar.getOpen())>entry;
        boolean entryStop=entryBar!=null&&d(entryBar.getLow())<=stop;
        boolean entryTarget=entryBar!=null&&d(entryBar.getHigh())>=d(plan.getTarget1());
        boolean halfStop=entryBar!=null&&d(entryBar.getHigh())>=entry+.5*risk&&d(entryBar.getLow())<=stop;
        boolean retestContinuation=entryBar!=null&&d(entryBar.getLow())<=resistance&&d(entryBar.getHigh())>=entry+.5*risk;
        boolean mfeUnknown=intradayFill&&entryBar!=null&&d(entryBar.getHigh())>=entry+.5*risk;
        boolean stopTargetUnknown=entryStop&&entryTarget;
        return new Audit(trade,structure,outcome,new Ambiguity(signalCrossRetest,intradayFill,entryStop,entryTarget,
                halfStop,retestContinuation,mfeUnknown,stopTargetUnknown));
    }

    private static FailureType classify(BacktestTrade trade,boolean belowResistance,boolean gapFade,
                                        boolean closedBelow,Double mfe,DiagnosticTrade diagnosed,
                                        BacktestEngine.History history) {
        if(!trade.completed()||trade.realizedR().signum()>=0)return FailureType.NOT_A_COMPLETED_LOSS;
        if(belowResistance)return FailureType.STRUCTURE_FAILED_AT_FILL;
        if(gapFade)return FailureType.GAP_AND_FADE;
        if(closedBelow)return FailureType.FAILED_RETEST;
        if(mfe!=null&&mfe>=.5)return FailureType.FAVORABLE_THEN_REVERSAL;
        if(diagnosed!=null){
            var e=StructuralFeatures.excursion(trade,diagnosed,history);
            if(e.definitelyNeverHalfR())return FailureType.DEFINITE_NO_FOLLOW_THROUGH;
            if(e.notConfirmedHalfR())return FailureType.AMBIGUOUS_NO_FOLLOW_THROUGH;
        }
        return FailureType.OTHER_LOSS;
    }

    private static BarEvent event(int offset,DailyPrice p){return new BarEvent(offset,p.getTradingDate(),d(p.getOpen()),d(p.getHigh()),d(p.getLow()),d(p.getClose()),p.getVolume());}
    private static double d(BigDecimal n){return Objects.requireNonNull(n).doubleValue();}
}
