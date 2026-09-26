package com.sree.swingengine.backtest.diagnostics;

import java.time.LocalDate;

/** Signal-time and post-entry fields are separate records to make leakage explicit. */
public record DiagnosticTrade(IdentityOutcome identity, SignalFeatures signal, OutcomeFeatures outcome) {
    public enum Outcome { WIN, LOSS, BREAKEVEN }
    public record IdentityOutcome(String symbol, String setup, LocalDate evaluationDate,
            LocalDate entryDate, LocalDate exitDate, String exitReason, double realizedR,
            Outcome classification, int holdingSessions) {}

    public record SignalFeatures(
            int setupScore, Double overallScore, int trendScore, int momentumScore, int volumeScore, int riskScore,
            boolean emaBullishAlignment, Double closeFromEma20Pct, Double closeFromEma50Pct,
            Double adx, Double plusDi, Double minusDi, String supertrendState, String trendStrength,
            Double rsi14, Double macd, Double macdSignal, Double macdHistogram, Double macdAcceleration,
            Double stochasticK, Double stochasticD, Double mfi,
            Double relativeVolume, Double volumeToSma20, Boolean obvRising, Boolean priceVolumeConfirmation,
            Double atr14, Double atrPercent, String riskStrength, Double rangeExpansion, Double maximumGap,
            Double priorResistance, Double breakoutDistancePct, Double breakoutDistanceAtr,
            Double candleRangeAtr, Double bodyToRange, Double closeLocation, Double entryDistancePct,
            Double entryDistanceAtr, Integer priorResistanceTouches, Double ema20ExtensionAtr,
            Double pullbackDepthPct, Double pullbackDepthAtr, Integer pullbackBars,
            Double recoveryCandleAtr, Double recoveryCloseLocation, Double distanceFromRecentHighPct,
            Double distanceFromRecentHighAtr, Double pullbackVolumeToSma20, Double recoveryToPullbackVolume,
            Double plannedEntry, Double stopDistancePct, Double stopDistanceAtr,
            Double target1DistancePct, Double plannedRewardRisk1, Double plannedRewardRisk2,
            boolean targetCappedByObservedHigh) {}

    /** Conservative knowable excursion: entry/exit bars use fills, complete interior bars use OHLC. */
    public record OutcomeFeatures(double mfeR, double maeR, boolean achievedHalfR, boolean achievedOneR,
            boolean achievedOneAndHalfR, int sessionsToMfe, int sessionsToMae) {}
}
