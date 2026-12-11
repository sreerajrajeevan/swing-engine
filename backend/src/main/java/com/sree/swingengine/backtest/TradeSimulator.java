package com.sree.swingengine.backtest;

import com.sree.swingengine.analysis.planning.TradePlan;
import com.sree.swingengine.entity.DailyPrice;
import org.springframework.stereotype.Component;
import java.math.*;
import java.time.LocalDate;
import java.util.*;
import static com.sree.swingengine.backtest.BacktestTrade.ExitReason.*;

/** Daily OHLC simulator. Only this component receives post-signal prices. */
@Component
public class TradeSimulator {
    public BacktestTrade simulate(TradePlan plan, List<DailyPrice> prices, List<LocalDate> sessions,
                                  BacktestConfig config) {
        if (plan == null) throw new IllegalArgumentException("Plan required");
        if (plan.getStatus() != TradePlan.Status.ACTIONABLE || plan.getEvaluationDate() == null
                || plan.getEntryMethod() == null || !HistoricalContextBuilder.positive(plan.getEntryPrice())
                || !HistoricalContextBuilder.positive(plan.getStopLoss())
                || !HistoricalContextBuilder.positive(plan.getTarget1())
                || plan.getStopLoss().compareTo(plan.getEntryPrice()) >= 0
                || plan.getTarget1().compareTo(plan.getEntryPrice()) <= 0)
            return pending(plan, INVALID, "Invalid/unavailable long plan", null, null, null, 0);
        var risk = plan.getEntryPrice().subtract(plan.getStopLoss());
        var byDate = new HashMap<LocalDate, DailyPrice>();
        var duplicates = new HashSet<LocalDate>();
        for (var p : prices) {
            if (p != null && p.getTradingDate() != null && byDate.put(p.getTradingDate(), p) != null)
                duplicates.add(p.getTradingDate());
        }
        LocalDate entryDate = null;
        BigDecimal rawEntry = null, entry = null;
        int waiting = 0, holding = 0;
        for (var date : sessions.stream().filter(d -> d.isAfter(plan.getEvaluationDate())
                && !d.isAfter(config.end())).distinct().sorted().toList()) {
            var p = byDate.get(date);
            if (duplicates.contains(date) || !HistoricalContextBuilder.validBar(p))
                return pending(plan, UNAVAILABLE, "Missing/invalid outcome session " + date, entryDate, rawEntry, entry, holding);
            boolean justFilled = false, atOpen = false;
            if (entryDate == null) {
                waiting++;
                boolean limit = plan.getEntryMethod() == TradePlan.EntryMethod.RESISTANCE_RETEST_LIMIT;
                boolean touched = limit ? p.getLow().compareTo(plan.getEntryPrice()) <= 0
                        : p.getHigh().compareTo(plan.getEntryPrice()) >= 0;
                if (p.getVolume() > 0 && touched) {
                    atOpen = limit ? p.getOpen().compareTo(plan.getEntryPrice()) <= 0
                            : p.getOpen().compareTo(plan.getEntryPrice()) >= 0;
                    rawEntry = atOpen ? p.getOpen() : plan.getEntryPrice();
                    entry = rawEntry.multiply(BigDecimal.ONE.add(config.costs().entrySlippageBps().movePointLeft(4)));
                    // A buy limit cannot pay above its limit, even under the slippage approximation.
                    if (limit) entry = entry.min(plan.getEntryPrice());
                    entryDate = date;
                    justFilled = true;
                } else {
                    if (waiting == config.entryExpirySessions())
                        return pending(plan, ENTRY_EXPIRED, "Order expired after " + waiting + " market sessions", null, null, null, 0);
                    continue;
                }
            }
            holding++;
            if (p.getVolume() == 0) {
                if (holding == config.maxHoldingSessions())
                    return pending(plan, UNAVAILABLE, "No volume at mandatory timeout", entryDate, rawEntry, entry, holding);
                continue;
            }
            BigDecimal exit = null;
            BacktestTrade.ExitReason reason = null;
            // Opening gaps can resolve chronology only when the position existed at that open.
            if (!justFilled || atOpen) {
                if (p.getOpen().compareTo(plan.getStopLoss()) <= 0) { exit = p.getOpen(); reason = STOP; }
                else if (p.getOpen().compareTo(plan.getTarget1()) >= 0) { exit = plan.getTarget1(); reason = TARGET; }
            }
            if (exit == null && p.getLow().compareTo(plan.getStopLoss()) <= 0) {
                exit = plan.getStopLoss(); reason = STOP;
            }
            // For an intraday retest limit the high might precede entry. Only the close proves recovery.
            boolean targetKnowable = !justFilled || atOpen
                    || plan.getEntryMethod() == TradePlan.EntryMethod.RECOVERY_HIGH_STOP
                    || p.getClose().compareTo(plan.getTarget1()) >= 0;
            if (exit == null && targetKnowable && p.getHigh().compareTo(plan.getTarget1()) >= 0) {
                exit = plan.getTarget1(); reason = TARGET;
            }
            if (exit == null && holding == config.maxHoldingSessions()) { exit = p.getClose(); reason = TIMEOUT; }
            if (exit != null) {
                var fill = exit.multiply(BigDecimal.ONE.subtract(config.costs().exitSlippageBps().movePointLeft(4)));
                var fees = entry.add(fill).multiply(config.costs().feeBpsPerSide().movePointLeft(4));
                var gross = exit.subtract(rawEntry);
                var net = fill.subtract(entry).subtract(fees);
                return new BacktestTrade(plan, entryDate, rawEntry, entry, date, exit, fill, reason, holding,
                        gross, fees, net, risk, net.divide(risk, MathContext.DECIMAL128),
                        "T1 full exit; adverse-first OHLC; R uses frozen planned entry minus stop");
            }
        }
        return pending(plan, DATA_END, "Observation cutoff before expiry/exit; excluded from realized metrics",
                entryDate, rawEntry, entry, holding);
    }

    /**
     * Advances an already-filled paper position from its persisted entry.
     * Entry data is immutable: revised historical entry-day bars must never
     * recreate or alter the original simulated fill.
     */
    public BacktestTrade continueOpenPosition(TradePlan plan, List<DailyPrice> prices, List<LocalDate> sessions,
                                              BacktestConfig config, LocalDate entryDate,
                                              BigDecimal rawEntry, BigDecimal entryFill, int priorHoldingSessions) {
        if (plan == null || config == null || entryDate == null || !HistoricalContextBuilder.positive(rawEntry)
                || !HistoricalContextBuilder.positive(entryFill) || priorHoldingSessions < 1)
            throw new IllegalArgumentException("Persisted filled entry state is required");
        if (plan.getStatus() != TradePlan.Status.ACTIONABLE || !HistoricalContextBuilder.positive(plan.getEntryPrice())
                || plan.getStopLoss() == null || plan.getTarget1() == null || !HistoricalContextBuilder.positive(plan.getStopLoss())
                || !HistoricalContextBuilder.positive(plan.getTarget1())
                || plan.getStopLoss().compareTo(plan.getEntryPrice()) >= 0
                || plan.getTarget1().compareTo(plan.getEntryPrice()) <= 0)
            return pending(plan, INVALID, "Invalid frozen plan for open position", entryDate, rawEntry, entryFill, priorHoldingSessions);
        if (priorHoldingSessions >= config.maxHoldingSessions())
            return pending(plan, UNAVAILABLE, "Open position exceeded its frozen maximum holding period",
                    entryDate, rawEntry, entryFill, priorHoldingSessions);

        var risk = plan.getEntryPrice().subtract(plan.getStopLoss());
        var byDate = new HashMap<LocalDate, DailyPrice>();
        var duplicates = new HashSet<LocalDate>();
        for (var p : prices) {
            if (p != null && p.getTradingDate() != null && byDate.put(p.getTradingDate(), p) != null)
                duplicates.add(p.getTradingDate());
        }
        int holding = priorHoldingSessions;
        for (var date : sessions.stream().filter(d -> d.isAfter(entryDate) && !d.isAfter(config.end()))
                .distinct().sorted().toList()) {
            var p = byDate.get(date);
            if (duplicates.contains(date) || !HistoricalContextBuilder.validBar(p))
                return pending(plan, UNAVAILABLE, "Missing/invalid outcome session " + date,
                        entryDate, rawEntry, entryFill, holding);
            holding++;
            if (p.getVolume() == 0) {
                if (holding == config.maxHoldingSessions())
                    return pending(plan, UNAVAILABLE, "No volume at mandatory timeout",
                            entryDate, rawEntry, entryFill, holding);
                continue;
            }

            BigDecimal exit = null;
            BacktestTrade.ExitReason reason = null;
            if (p.getOpen().compareTo(plan.getStopLoss()) <= 0) { exit = p.getOpen(); reason = STOP; }
            else if (p.getOpen().compareTo(plan.getTarget1()) >= 0) { exit = plan.getTarget1(); reason = TARGET; }
            if (exit == null && p.getLow().compareTo(plan.getStopLoss()) <= 0) {
                exit = plan.getStopLoss(); reason = STOP;
            }
            if (exit == null && p.getHigh().compareTo(plan.getTarget1()) >= 0) {
                exit = plan.getTarget1(); reason = TARGET;
            }
            if (exit == null && holding == config.maxHoldingSessions()) {
                exit = p.getClose(); reason = TIMEOUT;
            }
            if (exit != null) {
                var fill = exit.multiply(BigDecimal.ONE.subtract(config.costs().exitSlippageBps().movePointLeft(4)));
                var fees = entryFill.add(fill).multiply(config.costs().feeBpsPerSide().movePointLeft(4));
                var gross = exit.subtract(rawEntry);
                var net = fill.subtract(entryFill).subtract(fees);
                return new BacktestTrade(plan, entryDate, rawEntry, entryFill, date, exit, fill, reason, holding,
                        gross, fees, net, risk, net.divide(risk, MathContext.DECIMAL128),
                        "Continued persisted entry; adverse-first OHLC; original planned risk retained");
            }
        }
        return pending(plan, DATA_END, "No new outcome session; persisted position remains open",
                entryDate, rawEntry, entryFill, holding);
    }

    private BacktestTrade pending(TradePlan p, BacktestTrade.ExitReason reason, String message,
                                  LocalDate date, BigDecimal raw, BigDecimal fill, int holding) {
        var risk = p.getEntryPrice() == null || p.getStopLoss() == null ? null : p.getEntryPrice().subtract(p.getStopLoss());
        return new BacktestTrade(p, date, raw, fill, null, null, null, reason, holding,
                null, null, null, risk, null, message);
    }
}
