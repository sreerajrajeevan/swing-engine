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

/** Experimental daily-only downside exhaustion/recovery family; never used by production analysis. */
public final class MeanReversionV1Concept {
    private MeanReversionV1Concept() {}

    public enum Concept { BOLLINGER_REENTRY_EXHAUSTION, ATR_CAPITULATION_RECOVERY }
    public static final String RULES = "EMA50_GT_EMA200_RISING10_THREE_LOWER_CLOSES_"
            + "BB_LOWER_REENTRY_VOLUME_EXHAUSTION_OR_EMA20_MINUS2ATR_RVOL1_5_CAPITULATION_"
            + "RECOVERY_BULL_ABOVE_PRIOR_HIGH_TOP40_MAX_EMA20_EXTENSION0_5ATR_NEXT_OPEN_"
            + "STOP025_1TO3ATR_TARGET_EMA20_CAP2R_MIN1R_COST5_5_10_HOLD10_COOLDOWN5";
    public static final int TREND_LOOKBACK = 10, COOLDOWN_SESSIONS = 5, MAX_HOLDING = 10;
    public static final BigDecimal CLOSE_LOCATION_MIN = new BigDecimal("0.60");
    public static final BigDecimal MAX_EMA20_EXTENSION_ATR = new BigDecimal("0.50");
    public static final BigDecimal CAPITULATION_DISTANCE_ATR = new BigDecimal("2.00");
    public static final BigDecimal CAPITULATION_VOLUME_RATIO = new BigDecimal("1.50");
    public static final BigDecimal STOP_BUFFER_ATR = new BigDecimal("0.25");
    public static final BigDecimal MIN_STOP_ATR = new BigDecimal("1.00");
    public static final BigDecimal MAX_STOP_ATR = new BigDecimal("3.00");
    public static final BigDecimal TARGET_CAP_R = new BigDecimal("2.00");
    public static final BigDecimal MIN_REWARD_R = new BigDecimal("1.00");

    public record Signal(String symbol, LocalDate signalDate, Concept concept, BigDecimal atr,
                         BigDecimal ema20, BigDecimal exhaustionLow, BigDecimal recoveryLow,
                         BigDecimal exhaustionDistanceAtr, BigDecimal exhaustionVolumeRatio) {}
    public record Run(List<Signal> signals, int entryRejected, int foldEndExpired,
                      List<BacktestTrade> trades) {
        public Run { signals = List.copyOf(signals); trades = List.copyOf(trades); }
    }

    public static Optional<Signal> candidate(BacktestEngine.History history, LocalDate signalDate,
                                             Concept concept) {
        Objects.requireNonNull(history); Objects.requireNonNull(signalDate); Objects.requireNonNull(concept);
        var prices = history.prices().stream().filter(p -> p.getTradingDate() != null
                        && !p.getTradingDate().isAfter(signalDate))
                .sorted(Comparator.comparing(DailyPrice::getTradingDate)).toList();
        var indicators = history.indicators().stream().filter(i -> i.getTradingDate() != null
                        && !i.getTradingDate().isAfter(signalDate))
                .sorted(Comparator.comparing(DailyIndicator::getTradingDate)).toList();
        if (prices.size() < TREND_LOOKBACK + 4 || indicators.size() < TREND_LOOKBACK + 1
                || !prices.getLast().getTradingDate().equals(signalDate)
                || !indicators.getLast().getTradingDate().equals(signalDate)) return Optional.empty();
        var byIndicator = new HashMap<LocalDate, DailyIndicator>();
        for (var indicator : indicators) if (byIndicator.put(indicator.getTradingDate(), indicator) != null)
            return Optional.empty();
        DailyPrice recovery = prices.getLast(); DailyPrice exhaustion = prices.get(prices.size() - 2);
        DailyPrice priorOne = prices.get(prices.size() - 3); DailyPrice priorTwo = prices.get(prices.size() - 4);
        DailyIndicator current = byIndicator.get(signalDate);
        DailyIndicator exhausted = byIndicator.get(exhaustion.getTradingDate());
        DailyIndicator priorTrend = byIndicator.get(prices.get(prices.size() - 1 - TREND_LOOKBACK).getTradingDate());
        if (!valid(recovery) || !valid(exhaustion) || !complete(current) || !complete(exhausted)
                || !complete(priorTrend) || !(current.getEma50().compareTo(current.getEma200()) > 0
                && current.getEma50().compareTo(priorTrend.getEma50()) > 0)) return Optional.empty();
        if (!(priorTwo.getClose().compareTo(priorOne.getClose()) > 0
                && priorOne.getClose().compareTo(exhaustion.getClose()) > 0)) return Optional.empty();
        BigDecimal range = recovery.getHigh().subtract(recovery.getLow());
        if (range.signum() <= 0) return Optional.empty();
        BigDecimal closeLocation = recovery.getClose().subtract(recovery.getLow())
                .divide(range, MathContext.DECIMAL128);
        BigDecimal extension = recovery.getClose().subtract(current.getEma20())
                .divide(current.getAtr14(), MathContext.DECIMAL128);
        if (recovery.getClose().compareTo(recovery.getOpen()) <= 0
                || recovery.getClose().compareTo(exhaustion.getHigh()) <= 0
                || closeLocation.compareTo(CLOSE_LOCATION_MIN) < 0
                || extension.compareTo(MAX_EMA20_EXTENSION_ATR) > 0
                || recovery.getVolume() >= exhaustion.getVolume()) return Optional.empty();
        BigDecimal distance = exhausted.getEma20().subtract(exhaustion.getClose())
                .divide(current.getAtr14(), MathContext.DECIMAL128);
        BigDecimal volumeRatio = exhausted.getVolumeSma20() == null || exhausted.getVolumeSma20().signum() <= 0
                ? null : BigDecimal.valueOf(exhaustion.getVolume()).divide(exhausted.getVolumeSma20(), MathContext.DECIMAL128);
        boolean accepted;
        if (concept == Concept.BOLLINGER_REENTRY_EXHAUSTION) {
            accepted = positive(exhausted.getBbLower()) && positive(current.getBbLower())
                    && exhaustion.getClose().compareTo(exhausted.getBbLower()) < 0
                    && recovery.getClose().compareTo(current.getBbLower()) > 0;
        } else {
            accepted = distance.compareTo(CAPITULATION_DISTANCE_ATR) >= 0 && volumeRatio != null
                    && volumeRatio.compareTo(CAPITULATION_VOLUME_RATIO) >= 0;
        }
        if (!accepted) return Optional.empty();
        return Optional.of(new Signal(history.stock().getSymbol(), signalDate, concept, current.getAtr14(),
                current.getEma20(), exhaustion.getLow(), recovery.getLow(), distance, volumeRatio));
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
        BigDecimal entry = entryBar.getOpen(); BigDecimal anchor = signal.exhaustionLow().min(signal.recoveryLow());
        BigDecimal structural = anchor.subtract(signal.atr().multiply(STOP_BUFFER_ATR));
        BigDecimal stop = structural.min(entry.subtract(signal.atr().multiply(MIN_STOP_ATR)));
        BigDecimal risk = entry.subtract(stop);
        var details = new LinkedHashMap<String, BigDecimal>();
        details.put("ATR14 at recovery", signal.atr()); details.put("Signal EMA20", signal.ema20());
        details.put("Exhaustion distance ATR", signal.exhaustionDistanceAtr());
        if (signal.exhaustionVolumeRatio() != null) details.put("Exhaustion volume ratio", signal.exhaustionVolumeRatio());
        details.put("Structural invalidation anchor", anchor); details.put("Raw next-session open", entry);
        var builder = TradePlan.builder().symbol(signal.symbol()).evaluationDate(signal.signalDate())
                .tradingDate(signal.signalDate()).setup(StrategyAnalysisResult.Setup.PULLBACK).setupScore(80)
                .entryMethod(TradePlan.EntryMethod.RECOVERY_HIGH_STOP).entryPrice(entry).stopLoss(stop)
                .riskPerShare(risk).calculationBreakdown(Collections.unmodifiableMap(details));
        if (!positive(stop) || risk.signum() <= 0 || risk.compareTo(signal.atr().multiply(MAX_STOP_ATR)) > 0)
            return builder.status(TradePlan.Status.NOT_ACTIONABLE).invalidationReason("MEAN_REVERSION_V1 stop outside 0..3 ATR")
                    .reasons(List.of("Rejected at next-session open by frozen stop rule")).build();
        BigDecimal target = signal.ema20().min(entry.add(risk.multiply(TARGET_CAP_R)));
        BigDecimal reward = target.subtract(entry);
        if (reward.compareTo(risk.multiply(MIN_REWARD_R)) < 0)
            return builder.target1(target).reward1(reward)
                    .status(TradePlan.Status.NOT_ACTIONABLE).invalidationReason("Mean target reward below 1R")
                    .reasons(List.of("Rejected at next-session open by frozen mean-target rule")).build();
        return builder.target1(target).reward1(reward).rewardRisk1(reward.divide(risk, MathContext.DECIMAL128))
                .status(TradePlan.Status.ACTIONABLE).reasons(List.of(
                        "Completed downside exhaustion followed by daily recovery confirmation",
                        "Market entry at actual next-session open; no intraday ordering assumption",
                        "Structural stop and signal EMA20 mean target with explicit costs")).build();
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
                if (holding == MAX_HOLDING) return pending(plan, BacktestTrade.ExitReason.UNAVAILABLE,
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
            if (exit == null && holding == MAX_HOLDING) { exit = bar.getClose(); reason = BacktestTrade.ExitReason.TIMEOUT; }
            if (exit != null) {
                BigDecimal fill = exit.multiply(BigDecimal.ONE.subtract(config.costs().exitSlippageBps().movePointLeft(4)));
                BigDecimal fees = entry.add(fill).multiply(config.costs().feeBpsPerSide().movePointLeft(4));
                BigDecimal gross = exit.subtract(rawEntry); BigDecimal net = fill.subtract(entry).subtract(fees);
                return new BacktestTrade(plan, entryDate, rawEntry, entry, date, exit, fill, reason, holding,
                        gross, fees, net, risk, net.divide(risk, MathContext.DECIMAL128),
                        "MEAN_REVERSION_V1 next-open entry; mean target; adverse-first daily OHLC");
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
