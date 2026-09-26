package com.sree.swingengine.analysis.planning;

import com.sree.swingengine.analysis.common.AnalysisContext;
import com.sree.swingengine.analysis.risk.RiskAnalysisResult;
import com.sree.swingengine.analysis.risk.RiskStrength;
import com.sree.swingengine.analysis.strategy.StrategyAnalysisResult;
import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.market.calendar.NseTradingCalendar;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.util.*;
import static com.sree.swingengine.analysis.planning.TradePlanningRules.*;
import static com.sree.swingengine.analysis.planning.TradePlan.Status.*;
import static com.sree.swingengine.analysis.strategy.StrategyRules.*;

/** Produces conditional next-session candidates, never fills or another analysis score. */
@Component
public class TradePlanner {
    private final NseTradingCalendar calendar;

    public TradePlanner() { this(NseTradingCalendar.loadDefault()); }

    @Autowired
    public TradePlanner(NseTradingCalendar calendar) { this.calendar = Objects.requireNonNull(calendar); }

    /** Strategy and risk must originate from this same as-of context. */
    public TradePlan plan(AnalysisContext c, LocalDate evaluationDate, LocalDate latestSession,
                          StrategyAnalysisResult strategy, RiskAnalysisResult risk) {
        var date = c == null || c.getCurrentPrice() == null ? null : c.getCurrentPrice().getTradingDate();
        var out = TradePlan.builder().symbol(c == null || c.getStock() == null ? null : c.getStock().getSymbol())
                .evaluationDate(evaluationDate).tradingDate(date)
                .setup(strategy == null ? null : strategy.getSetup()).setupScore(strategy == null ? null : strategy.getScore())
                .calculationBreakdown(Map.of());
        if (risk == null || risk.getScore() == null || risk.getStrength() == RiskStrength.UNAVAILABLE)
            return reject(out, UNAVAILABLE, "Risk UNAVAILABLE");
        if (c == null || c.getStock() == null || c.getStock().getSymbol() == null)
            return reject(out, UNAVAILABLE, "Stock identity required");
        if (!Boolean.TRUE.equals(c.getStock().getActive()))
            return reject(out, NOT_ACTIONABLE, "Inactive or unknown stock eligibility");
        if (evaluationDate == null || latestSession == null || latestSession.isAfter(evaluationDate)
                || !latestSession.equals(date) || !isLatestExpectedSession(latestSession, evaluationDate))
            return reject(out, NOT_ACTIONABLE, "Missing or stale price session");
        if (strategy == null) return reject(out, UNAVAILABLE, "Strategy unavailable");
        if (strategy.getStatus() != StrategyAnalysisResult.Status.DETECTED
                || strategy.getSetup() == null || strategy.getSetup() == StrategyAnalysisResult.Setup.NONE)
            return reject(out, NOT_ACTIONABLE, "No eligible detected strategy: " + strategy.getStatus());
        if (!evaluationDate.equals(strategy.getEvaluationDate()) || !date.equals(strategy.getTradingDate())
                || strategy.getScore() == null)
            return reject(out, UNAVAILABLE, "Strategy reference does not match evaluation");
        if (c.getPriceHistory() == null || c.getIndicatorHistory() == null)
            return reject(out, UNAVAILABLE, "Required history missing");
        if (c.getPriceHistory().stream().anyMatch(p -> p == null || p.getTradingDate() == null)
                || c.getIndicatorHistory().stream().anyMatch(i -> i == null || i.getTradingDate() == null))
            return reject(out, UNAVAILABLE, "Null or undated history");
        var prices = c.getPriceHistory().stream().filter(p -> !p.getTradingDate().isAfter(date))
                .sorted(Comparator.comparing(DailyPrice::getTradingDate)).toList();
        if (prices.size() < RESISTANCE_SESSIONS + 1)
            return reject(out, UNAVAILABLE, "Need 20 prior price sessions");
        prices = prices.subList(Math.max(0, prices.size() - OVERHEAD_SESSIONS - 1), prices.size());
        if (prices.stream().map(DailyPrice::getTradingDate).distinct().count() != prices.size()
                || prices.stream().anyMatch(p -> !valid(p)))
            return reject(out, UNAVAILABLE, "Invalid or duplicate OHLCV history");
        var current = prices.getLast();
        if (!date.equals(current.getTradingDate()) || !sameBar(current, c.getCurrentPrice()))
            return reject(out, UNAVAILABLE, "Current price does not match history");
        if (current.getVolume() == 0) return reject(out, NOT_ACTIONABLE, "No traded volume on evaluation session");
        var aligned = c.getIndicatorHistory().stream().filter(i -> date.equals(i.getTradingDate())).toList();
        if (aligned.size() != 1 || !positive(aligned.getFirst().getAtr14()))
            return reject(out, UNAVAILABLE, "Unique aligned positive ATR required");
        var indicator = aligned.getFirst();
        var atr = indicator.getAtr14();
        var prior = prices.subList(0, prices.size() - 1);
        var last20 = prior.subList(prior.size() - RESISTANCE_SESSIONS, prior.size());
        BigDecimal resistance = last20.stream().map(DailyPrice::getHigh).max(BigDecimal::compareTo).orElseThrow();
        BigDecimal entry, structure;
        var reasons = new ArrayList<String>();
        var details = new LinkedHashMap<String, BigDecimal>();
        details.put("ATR14", atr);
        details.put("Entry buffer", atr.multiply(ENTRY_BUFFER_ATR));
        if (strategy.getSetup() == StrategyAnalysisResult.Setup.BREAKOUT) {
            if (current.getClose().compareTo(resistance.add(atr.multiply(BigDecimal.valueOf(BREAK_MIN_ATR)))) < 0
                    || current.getClose().compareTo(resistance.add(atr.multiply(BigDecimal.valueOf(BREAK_MAX_ATR)))) > 0)
                return reject(out, UNAVAILABLE, "Breakout reference inconsistent with resistance structure");
            entry = resistance.add(atr.multiply(ENTRY_BUFFER_ATR));
            structure = resistance.min(current.getLow());
            out.entryMethod(TradePlan.EntryMethod.RESISTANCE_RETEST_LIMIT);
            details.put("Prior 20-session resistance", resistance);
            reasons.add("Conditional next-session retest limit at prior 20-session high + 0.10 ATR; no assumed fill");
        } else {
            if (!positive(indicator.getEma20()) || current.getClose().compareTo(indicator.getEma20()) < 0
                    || current.getClose().compareTo(prior.getLast().getHigh()) <= 0
                    || current.getClose().compareTo(current.getOpen()) <= 0)
                return reject(out, UNAVAILABLE, "Pullback reference inconsistent with recovery structure");
            entry = current.getHigh().add(atr.multiply(ENTRY_BUFFER_ATR));
            structure = prices.subList(prices.size() - PULLBACK_SESSIONS - 1, prices.size()).stream()
                    .map(DailyPrice::getLow).min(BigDecimal::compareTo).orElseThrow();
            out.entryMethod(TradePlan.EntryMethod.RECOVERY_HIGH_STOP);
            details.put("Recovery candle high", current.getHigh());
            reasons.add("Conditional next-session buy-stop above recovery high + 0.10 ATR; no assumed fill");
        }
        var structuralStop = structure.subtract(atr.multiply(STOP_BUFFER_ATR));
        var stop = structuralStop.min(entry.subtract(atr.multiply(MIN_STOP_ATR)));
        var distance = entry.subtract(stop);
        details.put("Structural invalidation anchor", structure);
        details.put("Buffered structural stop", structuralStop);
        details.put("Minimum stop distance", atr.multiply(MIN_STOP_ATR));
        out.entryPrice(entry).stopLoss(stop).riskPerShare(distance);
        if (!positive(stop) || stop.compareTo(entry) >= 0)
            return reject(out.calculationBreakdown(Collections.unmodifiableMap(details)), NOT_ACTIONABLE, "Invalid long entry/stop relationship");
        var overhead = prior.stream().map(DailyPrice::getHigh).filter(h -> h.compareTo(entry) > 0)
                .min(BigDecimal::compareTo).orElse(null);
        var target1 = entry.add(distance.multiply(TARGET_ONE_R));
        var target2 = entry.add(distance.multiply(TARGET_TWO_R));
        details.put("Uncapped target 1 (2R)", target1);
        details.put("Uncapped target 2 (3R)", target2);
        if (overhead != null) {
            details.put("Nearest observed overhead high", overhead);
            target1 = target1.min(overhead); target2 = target2.min(overhead);
            reasons.add("Targets capped at nearest observed prior high above entry in up to 60 sessions; not a confirmed resistance pivot");
        } else reasons.add("No observed overhead high in up to 60 prior sessions; targets are explicit 2R/3R objectives, not resistance forecasts");
        var reward1 = target1.subtract(entry);
        out.target1(target1).reward1(reward1).rewardRisk1(reward1.divide(distance, MathContext.DECIMAL128));
        if (target2.compareTo(target1) > 0) {
            var reward2 = target2.subtract(entry);
            out.target2(target2).reward2(reward2).rewardRisk2(reward2.divide(distance, MathContext.DECIMAL128));
        }
        reasons.add("Stop below structure by 0.25 ATR, widened to at least 1 ATR; maximum allowed distance 3 ATR");
        reasons.add("Gross reward/risk minimum 1.50 at target 1; fees, gaps, slippage and tick rounding excluded");
        String invalid = distance.compareTo(atr.multiply(MAX_STOP_ATR)) > 0 ? "Stop distance exceeds 3 ATR swing-horizon limit"
                : reward1.compareTo(distance.multiply(MIN_REWARD_RISK)) < 0 ? "Target 1 reward/risk below 1.50" : null;
        return out.status(invalid == null ? ACTIONABLE : NOT_ACTIONABLE).invalidationReason(invalid)
                .calculationBreakdown(Collections.unmodifiableMap(details)).reasons(List.copyOf(reasons)).build();
    }

    private boolean isLatestExpectedSession(LocalDate latestSession, LocalDate evaluationDate) {
        try { return calendar.isLatestExpectedSession(latestSession, evaluationDate); }
        catch (IllegalArgumentException outsideCoverage) { return false; }
    }
    private TradePlan reject(TradePlan.TradePlanBuilder out, TradePlan.Status status, String reason) {
        return out.status(status).invalidationReason(reason).reasons(List.of(reason)).build();
    }
    private static boolean positive(BigDecimal v) { return v != null && v.signum() > 0; }
    private static boolean valid(DailyPrice p) {
        return positive(p.getOpen()) && positive(p.getHigh()) && positive(p.getLow()) && positive(p.getClose())
                && p.getHigh().compareTo(p.getLow()) > 0 && p.getHigh().compareTo(p.getOpen()) >= 0
                && p.getHigh().compareTo(p.getClose()) >= 0 && p.getLow().compareTo(p.getOpen()) <= 0
                && p.getLow().compareTo(p.getClose()) <= 0 && p.getVolume() != null && p.getVolume() >= 0;
    }
    private static boolean sameBar(DailyPrice a, DailyPrice b) {
        return valid(b) && a.getOpen().compareTo(b.getOpen()) == 0 && a.getHigh().compareTo(b.getHigh()) == 0
                && a.getLow().compareTo(b.getLow()) == 0 && a.getClose().compareTo(b.getClose()) == 0
                && a.getVolume().equals(b.getVolume());
    }
}
