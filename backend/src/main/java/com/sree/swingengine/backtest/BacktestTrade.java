package com.sree.swingengine.backtest;

import com.sree.swingengine.analysis.planning.TradePlan;
import java.math.BigDecimal;
import java.time.LocalDate;

/** Frozen plan contains identity, setup, signal date, T1/T2 and decision reasons. Null P&L means censored. */
public record BacktestTrade(TradePlan plan, LocalDate entryDate, BigDecimal rawEntryPrice,
        BigDecimal entryFillPrice, LocalDate exitDate, BigDecimal rawExitPrice, BigDecimal exitFillPrice,
        ExitReason exitReason, int holdingSessions, BigDecimal grossPnlPerShare,
        BigDecimal feesPerShare, BigDecimal netPnlPerShare, BigDecimal initialRiskPerShare,
        BigDecimal realizedR, String reason) {
    public enum ExitReason { STOP, TARGET, TIMEOUT, ENTRY_EXPIRED, DATA_END, INVALID, UNAVAILABLE }
    public boolean filled() { return entryDate != null; }
    public boolean completed() { return exitReason == ExitReason.STOP || exitReason == ExitReason.TARGET
            || exitReason == ExitReason.TIMEOUT; }
}
