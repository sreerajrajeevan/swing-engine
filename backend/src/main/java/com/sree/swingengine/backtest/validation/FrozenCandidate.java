package com.sree.swingengine.backtest.validation;

import com.sree.swingengine.analysis.planning.TradePlan;
import com.sree.swingengine.analysis.strategy.StrategyAnalysisResult.Setup;
import com.sree.swingengine.backtest.BacktestEngine;
import com.sree.swingengine.entity.DailyPrice;
import java.math.BigDecimal;
import java.util.Comparator;

/** Frozen TRAIN hypotheses. Signal-time gates only; never reads fills or outcomes. */
public enum FrozenCandidate {
    BASELINE_V1,
    C1_BREAKOUT_STOP_MIN_1_25_ATR,
    C2_BREAKOUT_ATR_PERCENT_MIN_2,
    C3_BREAKOUT_EXTENSION_MAX_1_25_ATR,
    C4_PULLBACK_STOP_MIN_2_75_ATR;

    public record Features(BigDecimal plannedRisk, BigDecimal atr, BigDecimal close,
                           BigDecimal prior20High) {}

    public boolean accepts(Setup setup, Features f) {
        if (this == BASELINE_V1 || !appliesTo(setup)) return true;
        if (f == null || f.atr() == null || f.atr().signum() <= 0)
            throw new IllegalArgumentException("Positive signal ATR required");
        return switch (this) {
            case C1_BREAKOUT_STOP_MIN_1_25_ATR -> f.plannedRisk().compareTo(f.atr().multiply(new BigDecimal("1.25"))) >= 0;
            case C2_BREAKOUT_ATR_PERCENT_MIN_2 -> f.atr().multiply(new BigDecimal("100")).compareTo(f.close().multiply(new BigDecimal("2"))) >= 0;
            // TRAIN breakoutDistanceAtr: (signal CLOSE - prior 20-session HIGH) / ATR.
            // This is deliberately not planned-entry extension or EMA20 extension.
            case C3_BREAKOUT_EXTENSION_MAX_1_25_ATR -> f.close().subtract(f.prior20High()).compareTo(f.atr().multiply(new BigDecimal("1.25"))) < 0;
            case C4_PULLBACK_STOP_MIN_2_75_ATR -> f.plannedRisk().compareTo(f.atr().multiply(new BigDecimal("2.75"))) >= 0;
            default -> true;
        };
    }

    public boolean appliesTo(Setup setup) {
        return this == C4_PULLBACK_STOP_MIN_2_75_ATR ? setup == Setup.PULLBACK
                : this != BASELINE_V1 && setup == Setup.BREAKOUT;
    }

    public static Features features(TradePlan plan, BacktestEngine.History history) {
        var date = plan.getEvaluationDate();
        var prefix = history.prices().stream().filter(p -> !p.getTradingDate().isAfter(date))
                .sorted(Comparator.comparing(DailyPrice::getTradingDate)).toList();
        if (prefix.size() < 21 || !prefix.getLast().getTradingDate().equals(date))
            throw new IllegalArgumentException("Signal price and 20 prior sessions required");
        var indicator = history.indicators().stream().filter(i -> date.equals(i.getTradingDate())).findFirst().orElseThrow();
        var high = prefix.subList(prefix.size()-21, prefix.size()-1).stream()
                .map(DailyPrice::getHigh).max(BigDecimal::compareTo).orElseThrow();
        return new Features(plan.getRiskPerShare(), indicator.getAtr14(), prefix.getLast().getClose(), high);
    }
}
