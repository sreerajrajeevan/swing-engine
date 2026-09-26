package com.sree.swingengine.analysis.strategy;

import com.sree.swingengine.analysis.common.AnalysisContext;
import com.sree.swingengine.analysis.trend.TrendAnalysisResult;
import com.sree.swingengine.analysis.momentum.MomentumAnalysisResult;
import com.sree.swingengine.analysis.risk.RiskAnalysisResult;
import com.sree.swingengine.analysis.risk.RiskStrength;
import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.entity.DailyIndicator;
import com.sree.swingengine.market.calendar.NseTradingCalendar;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import static com.sree.swingengine.analysis.strategy.StrategyRules.*;
import static com.sree.swingengine.analysis.strategy.StrategyAnalysisResult.*;

@Component
public class StrategyAnalyzer {
    private final NseTradingCalendar calendar;

    public StrategyAnalyzer() { this(NseTradingCalendar.loadDefault()); }

    @Autowired
    public StrategyAnalyzer(NseTradingCalendar calendar) { this.calendar = Objects.requireNonNull(calendar); }

    /** Confirmations must be computed from this same as-of context, as AnalysisService does. */
    public StrategyAnalysisResult analyze(AnalysisContext context, LocalDate evaluationDate,
            LocalDate latestSession, TrendAnalysisResult trend, MomentumAnalysisResult momentum,
            RiskAnalysisResult risk) {
        LocalDate tradingDate = context == null || context.getCurrentPrice() == null ? null
                : context.getCurrentPrice().getTradingDate();
        if (risk == null || risk.getScore() == null || risk.getStrength() == RiskStrength.UNAVAILABLE)
            return empty(Status.NOT_ELIGIBLE, evaluationDate, tradingDate, "Risk UNAVAILABLE");
        if (context != null && context.getStock() != null && !Boolean.TRUE.equals(context.getStock().getActive()))
            return empty(Status.NOT_ELIGIBLE, evaluationDate, tradingDate, "Inactive or unknown stock eligibility");
        if (context != null && context.getCurrentPrice() != null
                && (context.getCurrentPrice().getVolume() == null || context.getCurrentPrice().getVolume() <= 0))
            return empty(Status.NOT_ELIGIBLE, evaluationDate, tradingDate, "No traded volume on evaluation session");
        if (evaluationDate == null || latestSession == null || latestSession.isAfter(evaluationDate)
                || !latestSession.equals(tradingDate) || !isLatestExpectedSession(latestSession, evaluationDate))
            return empty(Status.NOT_ELIGIBLE, evaluationDate, tradingDate, "Missing or stale price session");
        if (context.getPriceHistory() == null || context.getIndicatorHistory() == null)
            return empty(Status.NOT_ELIGIBLE, evaluationDate, tradingDate, "Required history missing");
        var prices = context.getPriceHistory().stream()
                .filter(x -> x != null && x.getTradingDate() != null && !x.getTradingDate().isAfter(tradingDate))
                .sorted(Comparator.comparing(DailyPrice::getTradingDate)).toList();
        var indicators = context.getIndicatorHistory().stream()
                .filter(x -> x != null && x.getTradingDate() != null && !x.getTradingDate().isAfter(tradingDate))
                .sorted(Comparator.comparing(DailyIndicator::getTradingDate)).toList();
        if (prices.size() < RESISTANCE_SESSIONS + 1)
            return empty(Status.NOT_ELIGIBLE, evaluationDate, tradingDate, "Need 20 prior price sessions");
        prices = prices.subList(prices.size() - RESISTANCE_SESSIONS - 1, prices.size());
        Map<LocalDate, DailyIndicator> byDate = new HashMap<>();
        for (var i : indicators) {
            if (byDate.put(i.getTradingDate(), i) != null)
                return empty(Status.NOT_ELIGIBLE, evaluationDate, tradingDate, "Duplicate indicator dates");
        }
        if (prices.stream().map(DailyPrice::getTradingDate).distinct().count() != prices.size()
                || prices.stream().anyMatch(x -> !validPrice(x)))
            return empty(Status.NOT_ELIGIBLE, evaluationDate, tradingDate, "Invalid or duplicate price history");
        // Require aligned EMA history for both candidate families; never silently downgrade missing data to NONE.
        for (var price : prices.subList(prices.size() - PULLBACK_SESSIONS - 1, prices.size())) {
            var i = byDate.get(price.getTradingDate());
            if (i == null || !positive(i.getEma20()) || !positive(i.getEma50()))
                return empty(Status.NOT_ELIGIBLE, evaluationDate, tradingDate, "Missing aligned EMA history");
        }
        var current = prices.getLast();
        var previous = prices.get(prices.size() - 2);
        var indicator = byDate.get(tradingDate);
        if (!positive(indicator.getAtr14()) || !positive(indicator.getRelativeVolume()))
            return empty(Status.NOT_ELIGIBLE, evaluationDate, tradingDate, "ATR or relative volume unavailable");
        if (trend == null || momentum == null || trend.getScore() < 0 || trend.getScore() > 100
                || momentum.getScore() < 0 || momentum.getScore() > 100)
            return empty(Status.NOT_ELIGIBLE, evaluationDate, tradingDate, "Analysis confirmations unavailable");
        if (trend.getScore() < TREND_MIN || momentum.getScore() < MOMENTUM_MIN)
            return empty(Status.NONE, evaluationDate, tradingDate, "Trend >= 70 and Momentum >= 50 required");
        double close = d(current.getClose()), atr = d(indicator.getAtr14());
        double location = (close - d(current.getLow())) / (d(current.getHigh()) - d(current.getLow()));
        double rv = d(indicator.getRelativeVolume());
        boolean recovery = close > d(current.getOpen()) && close > d(previous.getClose())
                && location >= CLOSE_LOCATION_MIN;
        double resistance = prices.subList(0, RESISTANCE_SESSIONS).stream()
                .mapToDouble(x -> d(x.getHigh())).max().orElseThrow();
        double extension = current.getClose().subtract(BigDecimal.valueOf(resistance))
                .divide(indicator.getAtr14(), java.math.MathContext.DECIMAL64).doubleValue();
        StrategyAnalysisResult breakout = null, pullback = null;
        if (extension >= BREAK_MIN_ATR && extension <= BREAK_MAX_ATR && recovery && rv >= BREAK_VOLUME_MIN) {
            breakout = detected(Setup.BREAKOUT, evaluationDate, tradingDate, location, rv, BREAK_VOLUME_STRONG,
                    "Close exceeds prior 20-session high " + resistance + " by " + extension + " ATR");
        }
        var recent = prices.subList(prices.size() - PULLBACK_SESSIONS - 1, prices.size() - 1);
        var firstIndicator = byDate.get(recent.getFirst().getTradingDate());
        boolean uptrend = d(indicator.getEma20()) > d(firstIndicator.getEma20())
                && d(indicator.getEma50()) > d(firstIndicator.getEma50())
                && d(indicator.getEma20()) > d(indicator.getEma50());
        for (var bar : recent) {
            var i = byDate.get(bar.getTradingDate());
            uptrend &= d(i.getEma20()) > d(i.getEma50()) && d(bar.getClose()) >= d(i.getEma50()) - SUPPORT_TOLERANCE_ATR * atr;
        }
        // A prior peak must precede the support touch; today's recovery cannot create its own pullback.
        double priorPeak = 0;
        boolean touched = false;
        for (var bar : recent) {
            var i = byDate.get(bar.getTradingDate());
            double depth = (priorPeak - d(bar.getLow())) / atr;
            boolean nearSupport = Math.abs(d(bar.getLow()) - d(i.getEma20())) <= SUPPORT_TOLERANCE_ATR * atr
                    || Math.abs(d(bar.getLow()) - d(i.getEma50())) <= SUPPORT_TOLERANCE_ATR * atr;
            touched |= nearSupport && depth >= PULLBACK_MIN_ATR && depth <= PULLBACK_MAX_ATR;
            priorPeak = Math.max(priorPeak, d(bar.getHigh()));
        }
        double emaExtension = (close - d(indicator.getEma20())) / atr;
        if (uptrend && touched && recovery && close > d(previous.getHigh())
                && emaExtension >= 0 && emaExtension <= RECOVERY_MAX_ATR && rv >= PULLBACK_VOLUME_MIN) {
            pullback = detected(Setup.PULLBACK, evaluationDate, tradingDate, location, rv, PULLBACK_VOLUME_STRONG,
                    "Rising EMA20/50, prior 1–3 ATR retracement to support, recovery above prior high and EMA20");
        }
        return select(breakout, pullback, evaluationDate, tradingDate);
    }

    private boolean isLatestExpectedSession(LocalDate latestSession, LocalDate evaluationDate) {
        try { return calendar.isLatestExpectedSession(latestSession, evaluationDate); }
        catch (IllegalArgumentException outsideCoverage) { return false; }
    }

    /** Higher setup quality wins; exact ties favor BREAKOUT. */
    StrategyAnalysisResult select(StrategyAnalysisResult breakout, StrategyAnalysisResult pullback,
                                  LocalDate evaluationDate, LocalDate tradingDate) {
        if (breakout == null && pullback == null)
            return empty(Status.NONE, evaluationDate, tradingDate, "Neither structure plus confirmation rule qualified");
        if (breakout == null) return pullback;
        if (pullback == null) return breakout;
        var winner = breakout.getScore() >= pullback.getScore() ? breakout : pullback;
        var reasons = new ArrayList<>(winner.getReasons());
        reasons.add("Both qualified: higher score wins; equal scores favor BREAKOUT");
        return StrategyAnalysisResult.builder().status(winner.getStatus()).setup(winner.getSetup())
                .score(winner.getScore()).strength(winner.getStrength()).evaluationDate(evaluationDate)
                .tradingDate(tradingDate).reasons(List.copyOf(reasons)).scoreBreakdown(winner.getScoreBreakdown()).build();
    }
    private StrategyAnalysisResult detected(Setup setup, LocalDate date, LocalDate tradingDate,
                                            double location, double rv, double strongVolume, String reason) {
        Map<String, Integer> points = new LinkedHashMap<>();
        points.put("Qualified price structure", STRUCTURE_POINTS);
        points.put("Recovery candle", CANDLE_POINTS + (location >= CLOSE_LOCATION_STRONG ? CANDLE_BONUS : 0));
        points.put("Participation", VOLUME_POINTS + (rv >= strongVolume ? VOLUME_BONUS : 0));
        int score = points.values().stream().mapToInt(Integer::intValue).sum();
        return StrategyAnalysisResult.builder().status(Status.DETECTED).setup(setup).score(score)
                .strength(score >= VERY_STRONG_MIN ? Strength.VERY_STRONG : Strength.STRONG)
                .evaluationDate(date).tradingDate(tradingDate).scoreBreakdown(Collections.unmodifiableMap(points))
                .reasons(List.of(reason, "Trend and Momentum gates passed; no component scores added",
                        "Close location=" + location + "; relative volume=" + rv)).build();
    }
    private StrategyAnalysisResult empty(Status status, LocalDate date, LocalDate tradingDate, String reason) {
        return StrategyAnalysisResult.builder().status(status).setup(Setup.NONE).evaluationDate(date)
                .tradingDate(tradingDate).reasons(List.of(reason)).scoreBreakdown(Map.of()).build();
    }
    private static double d(BigDecimal value) { return value.doubleValue(); }
    private static boolean positive(BigDecimal value) { return value != null && value.signum() > 0 && Double.isFinite(d(value)); }
    private static boolean validPrice(DailyPrice p) {
        return positive(p.getOpen()) && positive(p.getHigh()) && positive(p.getLow()) && positive(p.getClose())
                && p.getHigh().compareTo(p.getLow()) > 0 && p.getHigh().compareTo(p.getOpen()) >= 0
                && p.getHigh().compareTo(p.getClose()) >= 0 && p.getLow().compareTo(p.getOpen()) <= 0
                && p.getLow().compareTo(p.getClose()) <= 0 && p.getVolume() != null && p.getVolume() >= 0;
    }
}
