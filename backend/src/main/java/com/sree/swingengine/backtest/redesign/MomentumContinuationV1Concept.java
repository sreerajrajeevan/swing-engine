package com.sree.swingengine.backtest.redesign;

import com.sree.swingengine.analysis.planning.TradePlan;
import com.sree.swingengine.analysis.strategy.StrategyAnalysisResult;
import com.sree.swingengine.backtest.BacktestConfig;
import com.sree.swingengine.backtest.BacktestEngine;
import com.sree.swingengine.backtest.BacktestTrade;
import com.sree.swingengine.entity.DailyIndicator;
import com.sree.swingengine.entity.DailyPrice;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Experimental daily-only impulse/pause/continuation family; never used by production analysis. */
public final class MomentumContinuationV1Concept {
    private MomentumContinuationV1Concept() {}

    public enum Concept { FAST_FLAG_5X3, STEADY_SHELF_10X5 }
    public static final String RULES = "CLOSE_GT_EMA20_GT_EMA50_GT_EMA200_EMA20_RISING10_"
            + "IMPULSE_5X2ATR_PAUSE3X1_5ATR_OR_IMPULSE10X3ATR_PAUSE5X2ATR_"
            + "PAUSE_ABOVE_EMA20_VOLUME_CONTRACTION_CONFIRM_ABOVE_PAUSE_AND_IMPULSE_HIGH_"
            + "BULL_TOP35_VOLUME_EXPANSION_MAX_EXTENSION2_5ATR_NEXT_OPEN_"
            + "STOP025_1TO3ATR_TARGET2R3R_COST5_5_10_HOLD20_COOLDOWN5";
    public static final int TREND_LOOKBACK = 10, COOLDOWN_SESSIONS = 5;
    public static final BigDecimal CLOSE_LOCATION_MIN = new BigDecimal("0.65");
    public static final BigDecimal MAX_EXTENSION_ATR = new BigDecimal("2.50");
    public static final BigDecimal STOP_BUFFER_ATR = new BigDecimal("0.25");
    public static final BigDecimal MIN_STOP_ATR = new BigDecimal("1.00");
    public static final BigDecimal MAX_STOP_ATR = new BigDecimal("3.00");
    public static final BigDecimal TARGET_ONE_R = new BigDecimal("2.00");
    public static final BigDecimal TARGET_TWO_R = new BigDecimal("3.00");

    public record Signal(String symbol, LocalDate signalDate, Concept concept, BigDecimal atr,
                         BigDecimal impulseStrengthAtr, BigDecimal pauseWidthAtr,
                         BigDecimal pauseLow, BigDecimal confirmationLow,
                         double impulseMeanVolume, double pauseMeanVolume) {}

    public record Run(List<Signal> signals, int entryRejected, int foldEndExpired,
                      List<BacktestTrade> trades) {
        public Run { signals = List.copyOf(signals); trades = List.copyOf(trades); }
    }

    public static Optional<Signal> candidate(BacktestEngine.History history, LocalDate signalDate,
                                             Concept concept) {
        Objects.requireNonNull(history); Objects.requireNonNull(signalDate); Objects.requireNonNull(concept);
        int impulseSessions = concept == Concept.FAST_FLAG_5X3 ? 5 : 10;
        int pauseSessions = concept == Concept.FAST_FLAG_5X3 ? 3 : 5;
        BigDecimal minimumImpulse = new BigDecimal(concept == Concept.FAST_FLAG_5X3 ? "2.00" : "3.00");
        BigDecimal maximumPause = new BigDecimal(concept == Concept.FAST_FLAG_5X3 ? "1.50" : "2.00");
        var prices = history.prices().stream().filter(p -> p.getTradingDate() != null
                        && !p.getTradingDate().isAfter(signalDate))
                .sorted(Comparator.comparing(DailyPrice::getTradingDate)).toList();
        var indicators = history.indicators().stream().filter(i -> i.getTradingDate() != null
                        && !i.getTradingDate().isAfter(signalDate))
                .sorted(Comparator.comparing(DailyIndicator::getTradingDate)).toList();
        int required = impulseSessions + pauseSessions + 2;
        if (prices.size() < Math.max(required, TREND_LOOKBACK + 1) || indicators.size() < TREND_LOOKBACK + 1
                || !prices.getLast().getTradingDate().equals(signalDate)
                || !indicators.getLast().getTradingDate().equals(signalDate)) return Optional.empty();
        var byIndicator = new HashMap<LocalDate, DailyIndicator>();
        for (var indicator : indicators) if (byIndicator.put(indicator.getTradingDate(), indicator) != null)
            return Optional.empty();
        DailyPrice confirmation = prices.getLast(); DailyIndicator current = byIndicator.get(signalDate);
        DailyIndicator priorTrend = byIndicator.get(prices.get(prices.size() - 1 - TREND_LOOKBACK).getTradingDate());
        if (!valid(confirmation) || !complete(current) || !complete(priorTrend)
                || !(confirmation.getClose().compareTo(current.getEma20()) > 0
                && current.getEma20().compareTo(current.getEma50()) > 0
                && current.getEma50().compareTo(current.getEma200()) > 0
                && current.getEma20().compareTo(priorTrend.getEma20()) > 0)) return Optional.empty();
        BigDecimal range = confirmation.getHigh().subtract(confirmation.getLow());
        if (range.signum() <= 0) return Optional.empty();
        BigDecimal closeLocation = confirmation.getClose().subtract(confirmation.getLow())
                .divide(range, MathContext.DECIMAL128);
        BigDecimal extension = confirmation.getClose().subtract(current.getEma20())
                .divide(current.getAtr14(), MathContext.DECIMAL128);
        if (confirmation.getClose().compareTo(confirmation.getOpen()) <= 0
                || closeLocation.compareTo(CLOSE_LOCATION_MIN) < 0
                || extension.signum() < 0 || extension.compareTo(MAX_EXTENSION_ATR) > 0) return Optional.empty();

        int pauseEnd = prices.size() - 1;
        int pauseStart = pauseEnd - pauseSessions;
        int impulseEnd = pauseStart - 1;
        int impulseStart = impulseEnd - impulseSessions;
        if (impulseStart < 0) return Optional.empty();
        var impulse = prices.subList(impulseStart + 1, impulseEnd + 1);
        var pause = prices.subList(pauseStart, pauseEnd);
        if (impulse.stream().anyMatch(p -> !valid(p)) || pause.stream().anyMatch(p -> !valid(p)))
            return Optional.empty();
        BigDecimal impulseStrength = prices.get(impulseEnd).getClose().subtract(prices.get(impulseStart).getClose())
                .divide(current.getAtr14(), MathContext.DECIMAL128);
        if (impulseStrength.compareTo(minimumImpulse) < 0) return Optional.empty();
        BigDecimal pauseHigh = pause.stream().map(DailyPrice::getHigh).max(BigDecimal::compareTo).orElseThrow();
        BigDecimal pauseLow = pause.stream().map(DailyPrice::getLow).min(BigDecimal::compareTo).orElseThrow();
        BigDecimal pauseWidth = pauseHigh.subtract(pauseLow).divide(current.getAtr14(), MathContext.DECIMAL128);
        if (pauseWidth.compareTo(maximumPause) > 0) return Optional.empty();
        for (var bar : pause) {
            var aligned = byIndicator.get(bar.getTradingDate());
            if (!complete(aligned) || bar.getClose().compareTo(aligned.getEma20()) < 0) return Optional.empty();
        }
        double impulseVolume = impulse.stream().mapToLong(DailyPrice::getVolume).average().orElse(Double.NaN);
        double pauseVolume = pause.stream().mapToLong(DailyPrice::getVolume).average().orElse(Double.NaN);
        BigDecimal activation = pauseHigh.max(prices.get(impulseEnd).getHigh());
        if (!Double.isFinite(impulseVolume) || impulseVolume <= 0 || !(pauseVolume < impulseVolume)
                || confirmation.getClose().compareTo(activation) <= 0
                || confirmation.getVolume() <= pauseVolume) return Optional.empty();
        return Optional.of(new Signal(history.stock().getSymbol(), signalDate, concept, current.getAtr14(),
                impulseStrength, pauseWidth, pauseLow, confirmation.getLow(), impulseVolume, pauseVolume));
    }

    public static Run run(BacktestEngine.History history, List<LocalDate> sessions, BacktestConfig config,
                          Set<String> eligible, Concept concept) {
        var ordered = sessions.stream().distinct().sorted().toList();
        if (!ordered.equals(sessions)) throw new IllegalArgumentException("Unique ordered sessions required");
        var byPrice = new HashMap<LocalDate, DailyPrice>(); var duplicates = new HashSet<LocalDate>();
        for (var price : history.prices()) if (price.getTradingDate() != null
                && byPrice.put(price.getTradingDate(), price) != null) duplicates.add(price.getTradingDate());
        var signals = new ArrayList<Signal>(); var trades = new ArrayList<BacktestTrade>();
        int rejected = 0, expired = 0, lastSignal = -COOLDOWN_SESSIONS;
        for (int index = 0; index < ordered.size(); index++) {
            LocalDate date = ordered.get(index);
            if (!eligible.contains(history.stock().getSymbol() + "@" + date)
                    || index - lastSignal < COOLDOWN_SESSIONS) continue;
            var possible = candidate(history, date, concept);
            if (possible.isEmpty()) continue;
            Signal signal = possible.get(); signals.add(signal); lastSignal = index;
            if (index + 1 >= ordered.size()) { expired++; continue; }
            DailyPrice entryBar = byPrice.get(ordered.get(index + 1));
            if (duplicates.contains(ordered.get(index + 1)) || !valid(entryBar) || entryBar.getVolume() <= 0) {
                rejected++; continue;
            }
            TradePlan plan = plan(signal, entryBar);
            if (plan.getStatus() != TradePlan.Status.ACTIONABLE) { rejected++; continue; }
            trades.add(simulate(plan, history.prices(), ordered, config));
        }
        return new Run(signals, rejected, expired, trades);
    }

    static TradePlan plan(Signal signal, DailyPrice entryBar) {
        BigDecimal entry = entryBar.getOpen(); BigDecimal anchor = signal.pauseLow().min(signal.confirmationLow());
        BigDecimal structural = anchor.subtract(signal.atr().multiply(STOP_BUFFER_ATR));
        BigDecimal stop = structural.min(entry.subtract(signal.atr().multiply(MIN_STOP_ATR)));
        BigDecimal risk = entry.subtract(stop);
        var details = new LinkedHashMap<String, BigDecimal>();
        details.put("ATR14 at confirmation", signal.atr()); details.put("Impulse strength ATR", signal.impulseStrengthAtr());
        details.put("Pause width ATR", signal.pauseWidthAtr()); details.put("Pause low", signal.pauseLow());
        details.put("Raw next-session open", entry); details.put("Structural invalidation anchor", anchor);
        var builder = TradePlan.builder().symbol(signal.symbol()).evaluationDate(signal.signalDate())
                .tradingDate(signal.signalDate()).setup(StrategyAnalysisResult.Setup.BREAKOUT).setupScore(80)
                .entryMethod(TradePlan.EntryMethod.RECOVERY_HIGH_STOP).entryPrice(entry).stopLoss(stop)
                .riskPerShare(risk).calculationBreakdown(Collections.unmodifiableMap(details));
        if (!positive(stop) || risk.signum() <= 0 || risk.compareTo(signal.atr().multiply(MAX_STOP_ATR)) > 0)
            return builder.status(TradePlan.Status.NOT_ACTIONABLE)
                    .invalidationReason("MOMENTUM_CONTINUATION_V1 stop outside 0..3 ATR")
                    .reasons(List.of("Rejected at next-session open by frozen stop rule")).build();
        BigDecimal target1 = entry.add(risk.multiply(TARGET_ONE_R));
        BigDecimal target2 = entry.add(risk.multiply(TARGET_TWO_R));
        return builder.target1(target1).target2(target2).reward1(target1.subtract(entry))
                .reward2(target2.subtract(entry)).rewardRisk1(TARGET_ONE_R).rewardRisk2(TARGET_TWO_R)
                .status(TradePlan.Status.ACTIONABLE).reasons(List.of(
                        "Completed price impulse followed by tight volume-contracted pause",
                        "Bullish daily continuation confirmed before entry",
                        "Market entry at actual next-session open; no intraday ordering assumption",
                        "Structural stop, fixed 2R target and explicit research costs")).build();
    }

    static BacktestTrade simulate(TradePlan plan, List<DailyPrice> prices, List<LocalDate> sessions,
                                  BacktestConfig config) {
        var byDate = new HashMap<LocalDate, DailyPrice>(); var duplicates = new HashSet<LocalDate>();
        for (var price : prices) if (price.getTradingDate() != null
                && byDate.put(price.getTradingDate(), price) != null) duplicates.add(price.getTradingDate());
        int signalIndex = sessions.indexOf(plan.getEvaluationDate());
        if (signalIndex < 0 || signalIndex + 1 >= sessions.size())
            return pending(plan, BacktestTrade.ExitReason.DATA_END, "No next-open entry session", null, null, null, 0);
        LocalDate entryDate = sessions.get(signalIndex + 1); DailyPrice entryBar = byDate.get(entryDate);
        if (duplicates.contains(entryDate) || !valid(entryBar) || entryBar.getVolume() <= 0)
            return pending(plan, BacktestTrade.ExitReason.UNAVAILABLE, "Invalid next-open entry bar", null, null, null, 0);
        BigDecimal rawEntry = entryBar.getOpen();
        if (rawEntry.compareTo(plan.getEntryPrice()) != 0)
            return pending(plan, BacktestTrade.ExitReason.INVALID, "Frozen entry mismatch", null, null, null, 0);
        BigDecimal entry = rawEntry.multiply(BigDecimal.ONE.add(config.costs().entrySlippageBps().movePointLeft(4)));
        BigDecimal risk = plan.getRiskPerShare(); int holding = 0;
        for (int index = signalIndex + 1; index < sessions.size() && !sessions.get(index).isAfter(config.end()); index++) {
            LocalDate date = sessions.get(index); DailyPrice bar = byDate.get(date); holding++;
            if (duplicates.contains(date) || !valid(bar))
                return pending(plan, BacktestTrade.ExitReason.UNAVAILABLE, "Missing/invalid outcome session " + date,
                        entryDate, rawEntry, entry, holding);
            if (bar.getVolume() == 0) {
                if (holding == config.maxHoldingSessions()) return pending(plan, BacktestTrade.ExitReason.UNAVAILABLE,
                        "No volume at mandatory timeout", entryDate, rawEntry, entry, holding);
                continue;
            }
            BigDecimal exit = null; BacktestTrade.ExitReason reason = null;
            if (index > signalIndex + 1) {
                if (bar.getOpen().compareTo(plan.getStopLoss()) <= 0) { exit = bar.getOpen(); reason = BacktestTrade.ExitReason.STOP; }
                else if (bar.getOpen().compareTo(plan.getTarget1()) >= 0) { exit = plan.getTarget1(); reason = BacktestTrade.ExitReason.TARGET; }
            }
            if (exit == null && bar.getLow().compareTo(plan.getStopLoss()) <= 0) { exit = plan.getStopLoss(); reason = BacktestTrade.ExitReason.STOP; }
            if (exit == null && bar.getHigh().compareTo(plan.getTarget1()) >= 0) { exit = plan.getTarget1(); reason = BacktestTrade.ExitReason.TARGET; }
            if (exit == null && holding == config.maxHoldingSessions()) { exit = bar.getClose(); reason = BacktestTrade.ExitReason.TIMEOUT; }
            if (exit != null) {
                BigDecimal fill = exit.multiply(BigDecimal.ONE.subtract(config.costs().exitSlippageBps().movePointLeft(4)));
                BigDecimal fees = entry.add(fill).multiply(config.costs().feeBpsPerSide().movePointLeft(4));
                BigDecimal gross = exit.subtract(rawEntry); BigDecimal net = fill.subtract(entry).subtract(fees);
                return new BacktestTrade(plan, entryDate, rawEntry, entry, date, exit, fill, reason, holding,
                        gross, fees, net, risk, net.divide(risk, MathContext.DECIMAL128),
                        "MOMENTUM_CONTINUATION_V1 next-open entry; T1 full exit; adverse-first daily OHLC");
            }
        }
        return pending(plan, BacktestTrade.ExitReason.DATA_END, "Observation cutoff before exit",
                entryDate, rawEntry, entry, holding);
    }

    private static BacktestTrade pending(TradePlan plan, BacktestTrade.ExitReason reason, String message,
                                         LocalDate entryDate, BigDecimal raw, BigDecimal fill, int holding) {
        return new BacktestTrade(plan, entryDate, raw, fill, null, null, null, reason, holding,
                null, null, null, plan.getRiskPerShare(), null, message);
    }

    static boolean complete(DailyIndicator indicator) {
        return indicator != null && positive(indicator.getEma20()) && positive(indicator.getEma50())
                && positive(indicator.getEma200()) && positive(indicator.getAtr14());
    }
    static boolean valid(DailyPrice price) {
        return price != null && positive(price.getOpen()) && positive(price.getHigh())
                && positive(price.getLow()) && positive(price.getClose())
                && price.getHigh().compareTo(price.getLow()) > 0
                && price.getHigh().compareTo(price.getOpen()) >= 0 && price.getHigh().compareTo(price.getClose()) >= 0
                && price.getLow().compareTo(price.getOpen()) <= 0 && price.getLow().compareTo(price.getClose()) <= 0
                && price.getVolume() != null && price.getVolume() >= 0;
    }
    static boolean positive(BigDecimal value) { return value != null && value.signum() > 0; }
}
