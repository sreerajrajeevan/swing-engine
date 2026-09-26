package com.sree.swingengine.paper;

import java.time.LocalDate;

public record PaperDailySummary(LocalDate sessionProcessed,int stocksConsidered,int analysisSucceeded,int analysisFailed,
        int newSignals,int newBreakouts,int newPullbacks,int actionablePlans,int filledToday,int targetsHit,int stopsHit,
        int expiredEntries,int timeouts,int openPaperTrades,int riskUnavailable,int staleExcluded) {
    public String format(){return """
            PAPER TRADING DAILY SUMMARY
            Session processed: %s
            Stocks considered: %d
            Analysis success/failure: %d/%d
            New signals: %d (BREAKOUT=%d, PULLBACK=%d)
            New actionable TradePlans: %d
            Paper orders filled today: %d
            Targets/stops/timeouts: %d/%d/%d
            Expired entries: %d
            Open paper trades: %d
            Risk unavailable/stale: %d/%d
            """.formatted(sessionProcessed,stocksConsidered,analysisSucceeded,analysisFailed,newSignals,newBreakouts,newPullbacks,
                actionablePlans,filledToday,targetsHit,stopsHit,timeouts,expiredEntries,openPaperTrades,riskUnavailable,staleExcluded).strip();}
}
