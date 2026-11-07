package com.sree.swingengine.paper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

public record PaperDailySummary(LocalDate sessionProcessed,int stocksConsidered,int analysisSucceeded,int analysisFailed,
        int newSignals,int newBreakouts,int newPullbacks,int actionablePlans,int filledToday,int targetsHit,int stopsHit,
        int expiredEntries,int timeouts,int openPaperTrades,int riskUnavailable,int staleExcluded,
        int openPositions, BigDecimal availableCash, BigDecimal equity, BigDecimal realizedPnl,
        BigDecimal unrealizedPnl, BigDecimal grossExposure, Map<String,Integer> rejectedByReason,
        LocalDate journalWatermark) {
    public PaperDailySummary {
        rejectedByReason = rejectedByReason == null ? Map.of() : Map.copyOf(rejectedByReason);
    }

    /** Compatibility constructor for existing report callers and tests. */
    public PaperDailySummary(LocalDate sessionProcessed,int stocksConsidered,int analysisSucceeded,int analysisFailed,
            int newSignals,int newBreakouts,int newPullbacks,int actionablePlans,int filledToday,int targetsHit,int stopsHit,
            int expiredEntries,int timeouts,int openPaperTrades,int riskUnavailable,int staleExcluded) {
        this(sessionProcessed,stocksConsidered,analysisSucceeded,analysisFailed,newSignals,newBreakouts,newPullbacks,
                actionablePlans,filledToday,targetsHit,stopsHit,expiredEntries,timeouts,openPaperTrades,riskUnavailable,
                staleExcluded,0,null,null,null,null,null,Map.of(),sessionProcessed);
    }

    public String format(){
        var rejected = rejectedByReason.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .map(e -> e.getKey() + "=" + e.getValue()).reduce((a,b) -> a + ", " + b).orElse("none");
        return """
            PAPER TRADING DAILY SUMMARY
            Evaluation session: %s
            Stocks scanned: %d
            Analysis success/failure: %d/%d
            New actionable signals: %d (BREAKOUT=%d, PULLBACK=%d)
            New actionable TradePlans: %d
            Paper entries filled: %d
            Target/stop/timeout exits: %d/%d/%d
            Expired entries: %d
            Active signals/trades: %d
            Open portfolio positions: %d
            Risk unavailable/stale exclusions: %d/%d
            Rejected by reason: %s
            Available cash / equity: %s / %s
            Realized / unrealized P&L: %s / %s
            Gross exposure: %s
            Journal watermark: %s
            """.formatted(sessionProcessed,stocksConsidered,analysisSucceeded,analysisFailed,newSignals,newBreakouts,newPullbacks,
                actionablePlans,filledToday,targetsHit,stopsHit,timeouts,expiredEntries,openPaperTrades,openPositions,
                riskUnavailable,staleExcluded,rejected,fmt(availableCash),fmt(equity),fmt(realizedPnl),fmt(unrealizedPnl),
                fmt(grossExposure),journalWatermark).strip();
    }

    private static String fmt(BigDecimal value) { return value == null ? "unavailable" : value.toPlainString(); }
}
