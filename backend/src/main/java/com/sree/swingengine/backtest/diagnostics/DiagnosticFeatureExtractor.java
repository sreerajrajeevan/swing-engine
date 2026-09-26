package com.sree.swingengine.backtest.diagnostics;

import com.sree.swingengine.backtest.BacktestEngine;
import com.sree.swingengine.backtest.BacktestResult;
import com.sree.swingengine.backtest.BacktestTrade;
import com.sree.swingengine.entity.DailyIndicator;
import com.sree.swingengine.entity.DailyPrice;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static com.sree.swingengine.analysis.strategy.StrategyAnalysisResult.Setup.BREAKOUT;

public final class DiagnosticFeatureExtractor {
    public DiagnosticTrade extract(BacktestTrade trade, BacktestResult.Evaluation evaluation,
                                   BacktestEngine.History history, List<LocalDate> outcomeSessions) {
        if (trade==null || !trade.completed() || evaluation==null || evaluation.analysis()==null
                || !trade.plan().getEvaluationDate().equals(evaluation.date()))
            throw new IllegalArgumentException("Completed trade and matching signal analysis required");
        var date=evaluation.date();
        var prices=history.prices().stream().filter(p->p.getTradingDate()!=null&&!p.getTradingDate().isAfter(date))
                .sorted(Comparator.comparing(DailyPrice::getTradingDate)).toList();
        var indicators=history.indicators().stream().filter(i->i.getTradingDate()!=null&&!i.getTradingDate().isAfter(date))
                .sorted(Comparator.comparing(DailyIndicator::getTradingDate)).toList();
        if(prices.size()<21 || indicators.isEmpty())throw new IllegalArgumentException("Causal signal history required");
        var current=prices.getLast();var previous=prices.get(prices.size()-2);
        var indicator=indicators.stream().filter(i->date.equals(i.getTradingDate())).findFirst().orElseThrow();
        var priorIndicator=indicators.stream().filter(i->i.getTradingDate().isBefore(date)).reduce((a,b)->b).orElse(null);
        var plan=trade.plan();var analysis=evaluation.analysis();double close=d(current.getClose()),atr=d(indicator.getAtr14());
        var prior20=prices.subList(prices.size()-21,prices.size()-1);
        double resistance=prior20.stream().map(DailyPrice::getHigh).max(BigDecimal::compareTo).orElseThrow().doubleValue();
        double range=d(current.getHigh())-d(current.getLow());
        double closeLocation=(close-d(current.getLow()))/range;
        boolean breakout=plan.getSetup()==BREAKOUT;
        var recent=prior20.subList(prior20.size()-5,prior20.size());
        double recentHigh=recent.stream().mapToDouble(p->d(p.getHigh())).max().orElseThrow();
        double peak=0,depth=0;int peakIndex=0,depthIndex=0;
        for(int i=0;i<recent.size();i++){
            if(d(recent.get(i).getHigh())>peak){peak=d(recent.get(i).getHigh());peakIndex=i;}
            double candidate=peak-d(recent.get(i).getLow());
            if(candidate>depth){depth=candidate;depthIndex=i;}
        }
        double meanPullbackVolume=recent.stream().mapToLong(DailyPrice::getVolume).average().orElse(0);
        int touches=(int)prior20.stream().filter(p->Math.abs(d(p.getHigh())-resistance)<=.25*atr).count();
        var signal=new DiagnosticTrade.SignalFeatures(
                plan.getSetupScore(),analysis.getOverall().getFinalScore(),analysis.getTrend().getScore(),
                analysis.getMomentum().getScore(),analysis.getVolume().getScore(),analysis.getRisk().getScore(),
                d(indicator.getEma20())>d(indicator.getEma50())&&d(indicator.getEma50())>d(indicator.getEma200()),
                pct(close-d(indicator.getEma20()),d(indicator.getEma20())),
                pct(close-d(indicator.getEma50()),d(indicator.getEma50())),
                nullable(indicator.getAdx()),nullable(indicator.getPlusDi()),nullable(indicator.getMinusDi()),
                indicator.getSupertrendDirection()==null?null:indicator.getSupertrendDirection().name(),
                analysis.getTrend().getStrength()==null?null:analysis.getTrend().getStrength().name(),
                nullable(indicator.getRsi14()),nullable(indicator.getMacd()),nullable(indicator.getMacdSignal()),
                nullable(indicator.getMacdHistogram()),difference(indicator.getMacdHistogram(),priorIndicator==null?null:priorIndicator.getMacdHistogram()),
                nullable(indicator.getStochasticK()),nullable(indicator.getStochasticD()),nullable(indicator.getMfi()),
                nullable(indicator.getRelativeVolume()),ratio(current.getVolume(),nullable(indicator.getVolumeSma20())),
                priorIndicator==null||indicator.getObv()==null||priorIndicator.getObv()==null?null:indicator.getObv().compareTo(priorIndicator.getObv())>0,
                close>d(current.getOpen())&&nullable(indicator.getRelativeVolume())!=null&&d(indicator.getRelativeVolume())>=1,
                atr,analysis.getRisk().getAtrPercent(),analysis.getRisk().getStrength().name(),
                analysis.getRisk().getRangeExpansionRatio(),analysis.getRisk().getMaximumGapPercent(),resistance,
                breakout?pct(close-resistance,resistance):null,breakout?(close-resistance)/atr:null,
                breakout?range/atr:null,breakout?Math.abs(close-d(current.getOpen()))/range:null,
                breakout?closeLocation:null,breakout?pct(d(plan.getEntryPrice())-resistance,resistance):null,
                breakout?(d(plan.getEntryPrice())-resistance)/atr:null,breakout?touches:null,
                (close-d(indicator.getEma20()))/atr,
                breakout?null:pct(depth,peak),breakout?null:depth/atr,breakout?null:Math.max(1,depthIndex-peakIndex+1),
                breakout?null:range/atr,breakout?null:closeLocation,
                breakout?null:pct(close-recentHigh,recentHigh),breakout?null:(close-recentHigh)/atr,
                breakout?null:ratio(meanPullbackVolume,nullable(indicator.getVolumeSma20())),
                breakout?null:ratio(current.getVolume(),meanPullbackVolume),
                d(plan.getEntryPrice()),pct(d(plan.getRiskPerShare()),d(plan.getEntryPrice())),
                d(plan.getRiskPerShare())/atr,pct(d(plan.getTarget1())-d(plan.getEntryPrice()),d(plan.getEntryPrice())),
                nullable(plan.getRewardRisk1()),nullable(plan.getRewardRisk2()),
                plan.getCalculationBreakdown().containsKey("Nearest observed overhead high"));
        var r=trade.realizedR().doubleValue();
        var identity=new DiagnosticTrade.IdentityOutcome(plan.getSymbol(),plan.getSetup().name(),date,
                trade.entryDate(),trade.exitDate(),trade.exitReason().name(),r,
                r>0?DiagnosticTrade.Outcome.WIN:r<0?DiagnosticTrade.Outcome.LOSS:DiagnosticTrade.Outcome.BREAKEVEN,
                trade.holdingSessions());
        return new DiagnosticTrade(identity,signal,outcome(trade,history.prices(),outcomeSessions));
    }

    private DiagnosticTrade.OutcomeFeatures outcome(BacktestTrade trade,List<DailyPrice> prices,List<LocalDate> sessions){
        double entry=d(trade.rawEntryPrice()),risk=d(trade.initialRiskPerShare()),best=entry,worst=entry;
        int bestSession=1,worstSession=1,index=0;
        var byDate=new HashMap<LocalDate,DailyPrice>();for(var p:prices)byDate.put(p.getTradingDate(),p);
        for(var date:sessions.stream().filter(d->!d.isBefore(trade.entryDate())&&!d.isAfter(trade.exitDate())).sorted().toList()){
            index++;double high=entry,low=entry;
            if(date.isAfter(trade.entryDate())&&date.isBefore(trade.exitDate())){var p=byDate.get(date);high=d(p.getHigh());low=d(p.getLow());}
            if(date.equals(trade.exitDate())){high=Math.max(high,d(trade.rawExitPrice()));low=Math.min(low,d(trade.rawExitPrice()));}
            if(high>best){best=high;bestSession=index;}if(low<worst){worst=low;worstSession=index;}
        }
        double mfe=(best-entry)/risk,mae=(entry-worst)/risk;
        return new DiagnosticTrade.OutcomeFeatures(mfe,mae,mfe>=.5,mfe>=1,mfe>=1.5,bestSession,worstSession);
    }

    private static double d(BigDecimal value){if(value==null)throw new IllegalArgumentException("Required decimal missing");return value.doubleValue();}
    private static Double nullable(BigDecimal value){return value==null?null:value.doubleValue();}
    private static Double difference(BigDecimal a,BigDecimal b){return a==null||b==null?null:a.subtract(b).doubleValue();}
    private static Double pct(double numerator,double denominator){return denominator==0?null:100*numerator/denominator;}
    private static Double ratio(double numerator,Double denominator){return denominator==null||denominator==0?null:numerator/denominator;}
}
