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
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Experimental daily-only trend-pullback family. It is not used by production analysis. */
public final class TrendPullbackV1Concept {
    private TrendPullbackV1Concept() {}

    public enum Concept { EMA20_CONTROLLED_RECOVERY, EMA50_VOLUME_CONTRACTION_RECLAIM }

    public static final String RULES = "EMA20_GT_EMA50_GT_EMA200_RISING10_6BAR_PEAK_2TO5_SESSION_1TO3ATR_PULLBACK_"
            + "CLOSES_ABOVE_EMA50_RECOVERY_BULL_ABOVE_PRIOR_HIGH_EMA20_TOP35_NEXT_OPEN_"
            + "STOP025_1TO3ATR_TARGET2R3R_COST5_5_10_HOLD20_COOLDOWN5";
    public static final int TREND_LOOKBACK = 10, STRUCTURE_LOOKBACK = 6, MIN_PULLBACK_SESSIONS = 2;
    public static final int MAX_PULLBACK_SESSIONS = 5, VOLUME_BASE_SESSIONS = 10, COOLDOWN_SESSIONS = 5;
    public static final BigDecimal MIN_DEPTH_ATR = new BigDecimal("1.00");
    public static final BigDecimal MAX_DEPTH_ATR = new BigDecimal("3.00");
    public static final BigDecimal SUPPORT_TOLERANCE_ATR = new BigDecimal("0.50");
    public static final BigDecimal CLOSE_LOCATION_MIN = new BigDecimal("0.65");
    public static final BigDecimal STOP_BUFFER_ATR = new BigDecimal("0.25");
    public static final BigDecimal MIN_STOP_ATR = new BigDecimal("1.00");
    public static final BigDecimal MAX_STOP_ATR = new BigDecimal("3.00");
    public static final BigDecimal TARGET_ONE_R = new BigDecimal("2.00");
    public static final BigDecimal TARGET_TWO_R = new BigDecimal("3.00");

    public record Signal(String symbol, LocalDate signalDate, Concept concept, BigDecimal atr,
                         BigDecimal pullbackLow, BigDecimal peakHigh, int pullbackSessions,
                         BigDecimal pullbackDepthAtr, BigDecimal recoveryLow) {}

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
        if (prices.size() < TREND_LOOKBACK + STRUCTURE_LOOKBACK + VOLUME_BASE_SESSIONS + 1
                || indicators.size() < TREND_LOOKBACK + 1
                || !prices.getLast().getTradingDate().equals(signalDate)
                || !indicators.getLast().getTradingDate().equals(signalDate)) return Optional.empty();
        var byIndicator = new HashMap<LocalDate, DailyIndicator>();
        for (var indicator : indicators) if (byIndicator.put(indicator.getTradingDate(), indicator) != null)
            return Optional.empty();
        DailyPrice recovery = prices.getLast();
        DailyIndicator current = byIndicator.get(signalDate);
        DailyIndicator priorTrend = byIndicator.get(prices.get(prices.size() - 1 - TREND_LOOKBACK).getTradingDate());
        if (!valid(recovery) || !complete(current) || !complete(priorTrend)
                || !(current.getEma20().compareTo(current.getEma50()) > 0
                && current.getEma50().compareTo(current.getEma200()) > 0
                && current.getEma20().compareTo(priorTrend.getEma20()) > 0
                && current.getEma50().compareTo(priorTrend.getEma50()) > 0)) return Optional.empty();
        DailyPrice previous = prices.get(prices.size() - 2);
        BigDecimal range = recovery.getHigh().subtract(recovery.getLow());
        if (range.signum() <= 0) return Optional.empty();
        BigDecimal closeLocation = recovery.getClose().subtract(recovery.getLow())
                .divide(range, MathContext.DECIMAL128);
        if (recovery.getClose().compareTo(recovery.getOpen()) <= 0
                || recovery.getClose().compareTo(previous.getHigh()) <= 0
                || recovery.getClose().compareTo(current.getEma20()) <= 0
                || closeLocation.compareTo(CLOSE_LOCATION_MIN) < 0) return Optional.empty();

        var prior = prices.subList(prices.size() - 1 - STRUCTURE_LOOKBACK, prices.size() - 1);
        int peakIndex = 0;
        for (int index = 1; index < prior.size(); index++)
            if (prior.get(index).getHigh().compareTo(prior.get(peakIndex).getHigh()) > 0) peakIndex = index;
        int lowIndex = peakIndex + 1;
        if (lowIndex >= prior.size()) return Optional.empty();
        for (int index = peakIndex + 2; index < prior.size(); index++)
            if (prior.get(index).getLow().compareTo(prior.get(lowIndex).getLow()) < 0) lowIndex = index;
        int pullbackSessions = lowIndex - peakIndex;
        if (pullbackSessions < MIN_PULLBACK_SESSIONS || pullbackSessions > MAX_PULLBACK_SESSIONS)
            return Optional.empty();
        BigDecimal atr = current.getAtr14();
        BigDecimal depth = prior.get(peakIndex).getHigh().subtract(prior.get(lowIndex).getLow());
        BigDecimal depthAtr = depth.divide(atr, MathContext.DECIMAL128);
        if (depthAtr.compareTo(MIN_DEPTH_ATR) < 0 || depthAtr.compareTo(MAX_DEPTH_ATR) > 0)
            return Optional.empty();
        var pullback = prior.subList(peakIndex + 1, prior.size());
        for (var bar : pullback) {
            DailyIndicator aligned = byIndicator.get(bar.getTradingDate());
            if (!complete(aligned) || bar.getClose().compareTo(aligned.getEma50()) < 0) return Optional.empty();
        }
        DailyPrice lowBar = prior.get(lowIndex);
        DailyIndicator lowIndicator = byIndicator.get(lowBar.getTradingDate());
        boolean accepted;
        if (concept == Concept.EMA20_CONTROLLED_RECOVERY) {
            boolean touched = pullback.stream().anyMatch(bar -> {
                DailyIndicator aligned = byIndicator.get(bar.getTradingDate());
                return bar.getLow().subtract(aligned.getEma20()).abs()
                        .compareTo(atr.multiply(SUPPORT_TOLERANCE_ATR)) <= 0;
            });
            accepted = touched && lowBar.getLow().compareTo(lowIndicator.getEma50()) >= 0;
        } else {
            boolean touched = lowBar.getLow().subtract(lowIndicator.getEma50()).abs()
                    .compareTo(atr.multiply(SUPPORT_TOLERANCE_ATR)) <= 0;
            int peakAbsolute = prices.size() - 1 - STRUCTURE_LOOKBACK + peakIndex;
            int volumeStart = peakAbsolute - VOLUME_BASE_SESSIONS;
            if (volumeStart < 0) return Optional.empty();
            double baseVolume = prices.subList(volumeStart, peakAbsolute).stream()
                    .mapToLong(DailyPrice::getVolume).average().orElse(Double.NaN);
            double pullbackVolume = pullback.stream().mapToLong(DailyPrice::getVolume).average().orElse(Double.NaN);
            accepted = touched && Double.isFinite(baseVolume) && baseVolume > 0 && pullbackVolume < baseVolume;
        }
        if (!accepted) return Optional.empty();
        return Optional.of(new Signal(history.stock().getSymbol(), signalDate, concept, atr,
                lowBar.getLow(), prior.get(peakIndex).getHigh(), pullbackSessions, depthAtr, recovery.getLow()));
    }

    public static Run run(BacktestEngine.History history, List<LocalDate> sessions, BacktestConfig config,
                          Set<String> eligible, Concept concept) {
        var ordered = sessions.stream().distinct().sorted().toList();
        if (!ordered.equals(sessions)) throw new IllegalArgumentException("Unique ordered sessions required");
        var byPrice = new HashMap<LocalDate, DailyPrice>();
        var duplicates = new HashSet<LocalDate>();
        for (var price : history.prices()) if (price.getTradingDate() != null
                && byPrice.put(price.getTradingDate(), price) != null) duplicates.add(price.getTradingDate());
        var signals = new ArrayList<Signal>();
        var trades = new ArrayList<BacktestTrade>();
        int entryRejected = 0, expired = 0, lastSignalIndex = -COOLDOWN_SESSIONS;
        for (int index = 0; index < ordered.size(); index++) {
            LocalDate date = ordered.get(index);
            if (!eligible.contains(history.stock().getSymbol() + "@" + date)
                    || index - lastSignalIndex < COOLDOWN_SESSIONS) continue;
            var possible = candidate(history, date, concept);
            if (possible.isEmpty()) continue;
            Signal signal = possible.get();
            signals.add(signal); lastSignalIndex = index;
            if (index + 1 >= ordered.size()) { expired++; continue; }
            DailyPrice entryBar = byPrice.get(ordered.get(index + 1));
            if (duplicates.contains(ordered.get(index + 1)) || !valid(entryBar) || entryBar.getVolume() <= 0) {
                entryRejected++; continue;
            }
            TradePlan plan = plan(signal, entryBar);
            if (plan.getStatus() != TradePlan.Status.ACTIONABLE) { entryRejected++; continue; }
            trades.add(simulateAtNextOpen(plan, history.prices(), ordered, config));
        }
        return new Run(signals, entryRejected, expired, trades);
    }

    static TradePlan plan(Signal signal, DailyPrice entryBar) {
        BigDecimal entry = entryBar.getOpen();
        BigDecimal anchor = signal.pullbackLow().min(signal.recoveryLow());
        BigDecimal structural = anchor.subtract(signal.atr().multiply(STOP_BUFFER_ATR));
        BigDecimal stop = structural.min(entry.subtract(signal.atr().multiply(MIN_STOP_ATR)));
        BigDecimal risk = entry.subtract(stop);
        var details = new LinkedHashMap<String, BigDecimal>();
        details.put("ATR14 at recovery", signal.atr());
        details.put("Pullback peak", signal.peakHigh());
        details.put("Pullback low", signal.pullbackLow());
        details.put("Pullback depth ATR", signal.pullbackDepthAtr());
        details.put("Raw next-session open", entry);
        details.put("Structural invalidation anchor", anchor);
        var builder = TradePlan.builder().symbol(signal.symbol()).evaluationDate(signal.signalDate())
                .tradingDate(signal.signalDate()).setup(StrategyAnalysisResult.Setup.PULLBACK).setupScore(80)
                .entryMethod(TradePlan.EntryMethod.RECOVERY_HIGH_STOP).entryPrice(entry).stopLoss(stop)
                .riskPerShare(risk).calculationBreakdown(Collections.unmodifiableMap(details));
        if (!positive(stop) || risk.signum() <= 0 || risk.compareTo(signal.atr().multiply(MAX_STOP_ATR)) > 0)
            return builder.status(TradePlan.Status.NOT_ACTIONABLE)
                    .invalidationReason("TREND_PULLBACK_V1 stop outside 0..3 ATR")
                    .reasons(List.of("Rejected at next-session open by frozen stop rule")).build();
        BigDecimal target1 = entry.add(risk.multiply(TARGET_ONE_R));
        BigDecimal target2 = entry.add(risk.multiply(TARGET_TWO_R));
        return builder.target1(target1).target2(target2).reward1(target1.subtract(entry))
                .reward2(target2.subtract(entry)).rewardRisk1(TARGET_ONE_R).rewardRisk2(TARGET_TWO_R)
                .status(TradePlan.Status.ACTIONABLE).reasons(List.of(
                        "Established aligned rising EMA trend with completed structural pullback",
                        "Bullish daily recovery confirmed before entry",
                        "Market entry at actual next-session open; no intraday ordering assumption",
                        "Structural stop, fixed 2R target and explicit research costs")).build();
    }

    static BacktestTrade simulateAtNextOpen(TradePlan plan, List<DailyPrice> prices,
                                             List<LocalDate> sessions, BacktestConfig config) {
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
                if (holding == config.maxHoldingSessions())
                    return pending(plan, BacktestTrade.ExitReason.UNAVAILABLE, "No volume at mandatory timeout",
                            entryDate, rawEntry, entry, holding);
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
                        "TREND_PULLBACK_V1 next-open entry; T1 full exit; adverse-first daily OHLC");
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
                && price.getHigh().compareTo(price.getOpen()) >= 0
                && price.getHigh().compareTo(price.getClose()) >= 0
                && price.getLow().compareTo(price.getOpen()) <= 0
                && price.getLow().compareTo(price.getClose()) <= 0
                && price.getVolume() != null && price.getVolume() >= 0;
    }

    static boolean positive(BigDecimal value) { return value != null && value.signum() > 0; }
}
