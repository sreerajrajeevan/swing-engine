package com.sree.swingengine.backtest.redesign;

import com.sree.swingengine.analysis.planning.TradePlan;
import com.sree.swingengine.backtest.*;
import com.sree.swingengine.backtest.diagnostics.DiagnosticTrade;
import com.sree.swingengine.entity.*;
import java.math.BigDecimal;
import java.math.MathContext;
import java.util.*;

/** Features contain only information known when the frozen plan was made. */
public final class StructuralFeatures {
    private StructuralFeatures() {}
    public record Signal(Map<String,Double> values) {
        public Signal { values=Collections.unmodifiableMap(new LinkedHashMap<>(values)); }
        public double get(String name) { return Objects.requireNonNull(values.get(name),name); }
    }
    public record Excursion(double lowerMfeR,double upperMfeR,double lowerMaeR,
                            boolean notConfirmedHalfR,boolean definitelyNeverHalfR) {}

    public static Signal extract(TradePlan plan,BacktestEngine.History history) {
        var date=Objects.requireNonNull(plan.getEvaluationDate());
        var p=history.prices().stream().filter(x->!x.getTradingDate().isAfter(date))
                .sorted(Comparator.comparing(DailyPrice::getTradingDate)).toList();
        var indicators=history.indicators().stream().filter(x->!x.getTradingDate().isAfter(date))
                .sorted(Comparator.comparing(DailyIndicator::getTradingDate)).toList();
        if(p.size()<21||indicators.size()<2||!p.getLast().getTradingDate().equals(date)
                ||!indicators.getLast().getTradingDate().equals(date)) throw new IllegalArgumentException("Causal aligned signal history required");
        var now=p.getLast();var i=indicators.getLast();var prevI=indicators.get(indicators.size()-2);
        var prior=p.subList(Math.max(0,p.size()-61),p.size()-1);
        var base=prior.subList(prior.size()-20,prior.size());
        double atr=d(i.getAtr14()),close=d(now.getClose()),open=d(now.getOpen()),high=d(now.getHigh()),low=d(now.getLow());
        if(atr<=0||high<=low)throw new IllegalArgumentException("Positive ATR and candle range required");
        double resistance=base.stream().mapToDouble(x->d(x.getHigh())).max().orElseThrow();
        double floor=base.stream().mapToDouble(x->d(x.getLow())).min().orElseThrow();
        double entry=d(plan.getEntryPrice()),risk=d(plan.getRiskPerShare()),stop=d(plan.getStopLoss());
        int duration=0,touches=0,episodes=0;boolean lastTouch=false;double runHigh=0,runLow=Double.POSITIVE_INFINITY;
        for(int k=base.size()-1;k>=0;k--){var bar=base.get(k);runHigh=Math.max(runHigh,d(bar.getHigh()));runLow=Math.min(runLow,d(bar.getLow()));
            if(runHigh-runLow>3*atr)break;duration++;}
        for(var bar:base){boolean touch=Math.abs(d(bar.getHigh())-resistance)<=.25*atr;
            if(touch){touches++;if(!lastTouch)episodes++;}lastTouch=touch;}
        double overhead=prior.stream().mapToDouble(x->d(x.getHigh())).filter(h->h>entry).min().orElse(Double.POSITIVE_INFINITY);
        double meanVolume=base.stream().mapToLong(DailyPrice::getVolume).average().orElseThrow();
        var ranges=base.stream().mapToDouble(x->d(x.getHigh())-d(x.getLow())).sorted().toArray();
        double medianRange=(ranges[9]+ranges[10])/2;
        var f=new LinkedHashMap<String,Double>();
        f.put("base_duration",(double)duration);f.put("base_width_atr",(resistance-floor)/atr);
        f.put("resistance_touches",(double)touches);f.put("touch_episodes",(double)episodes);
        f.put("overhead_r",(overhead-entry)/risk);f.put("breakout_atr",(close-resistance)/atr);
        f.put("candle_range_atr",(high-low)/atr);f.put("body_fraction",Math.abs(close-open)/(high-low));
        f.put("upper_wick_fraction",now.getHigh().subtract(now.getOpen().max(now.getClose()))
                .divide(now.getHigh().subtract(now.getLow()),MathContext.DECIMAL128).doubleValue());
        f.put("lower_wick_fraction",(Math.min(open,close)-low)/(high-low));f.put("close_location",(close-low)/(high-low));
        f.put("gap_atr",(open-d(prior.getLast().getClose()))/atr);
        f.put("ema20_distance_atr",(close-d(i.getEma20()))/atr);f.put("ema50_distance_atr",(close-d(i.getEma50()))/atr);
        f.put("ema_alignment",d(i.getEma20())>d(i.getEma50())&&d(i.getEma50())>d(i.getEma200())?1d:0d);
        f.put("adx",d(i.getAdx()));f.put("plus_di",d(i.getPlusDi()));f.put("minus_di",d(i.getMinusDi()));
        f.put("di_spread",d(i.getPlusDi())-d(i.getMinusDi()));f.put("supertrend_buy","BUY".equals(String.valueOf(i.getSupertrendDirection()))?1d:0d);
        f.put("rsi",d(i.getRsi14()));f.put("macd",d(i.getMacd()));f.put("macd_signal",d(i.getMacdSignal()));
        f.put("macd_histogram",d(i.getMacdHistogram()));f.put("macd_acceleration",d(i.getMacdHistogram())-d(prevI.getMacdHistogram()));
        f.put("stoch_k",d(i.getStochasticK()));f.put("stoch_d",d(i.getStochasticD()));f.put("mfi",d(i.getMfi()));
        f.put("rvol",d(i.getRelativeVolume()));f.put("volume_vs_base",now.getVolume()/meanVolume);
        f.put("obv_rising",i.getObv().compareTo(prevI.getObv())>0?1d:0d);
        f.put("obv_delta_base_volume",(d(i.getObv())-d(prevI.getObv()))/meanVolume);
        f.put("entry_extension_atr",(entry-resistance)/atr);f.put("stop_atr",risk/atr);
        f.put("risk_to_noise",risk/medianRange);f.put("resistance_stop_clearance_atr",(resistance-stop)/atr);
        f.put("signal_low_stop_clearance_atr",(low-stop)/atr);
        return new Signal(f);
    }
    public static Excursion excursion(BacktestTrade trade,DiagnosticTrade diagnosed,BacktestEngine.History history) {
        if(!trade.completed())throw new IllegalArgumentException("Completed trade required");
        double entry=d(trade.rawEntryPrice()),risk=d(trade.initialRiskPerShare());
        double optimisticHigh=history.prices().stream().filter(p->!p.getTradingDate().isBefore(trade.entryDate())&&!p.getTradingDate().isAfter(trade.exitDate()))
                .mapToDouble(p->d(p.getHigh())).max().orElse(entry);
        double upper=Math.max(0,(optimisticHigh-entry)/risk);
        double lower=diagnosed.outcome().mfeR();
        return new Excursion(lower,upper,diagnosed.outcome().maeR(),lower<.5,upper<.5);
    }
    private static double d(BigDecimal n) { return Objects.requireNonNull(n,"Required signal value").doubleValue(); }
}
