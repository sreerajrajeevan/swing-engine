package com.sree.swingengine.analysis.risk;

import com.sree.swingengine.analysis.common.AnalysisContext;
import com.sree.swingengine.analysis.common.Analyzer;
import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.market.corporate.CorporateAction;
import com.sree.swingengine.market.corporate.CorporateActionCatalog;
import com.sree.swingengine.market.indicator.calculator.AtrCalculator;
import com.sree.swingengine.market.indicator.calculator.TrueRangeCalculator;
import com.sree.swingengine.market.indicator.calculator.WilderSmoothingCalculator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * V1 volatility suitability, not trade construction. Thresholds are uncalibrated
 * heuristics; see docs/risk-analysis.md. No entry, stop, target or reward/risk logic.
 */
@Component
public class RiskAnalyzer implements Analyzer<RiskAnalysisResult> {
    private static final int PRIOR_SESSIONS = 20;
    // Data-quality quarantine, not calibrated market-risk thresholds or action detection.
    private static final BigDecimal UNEXPLAINED_GAP = new BigDecimal("0.10");
    private static final BigDecimal UNEXPLAINED_CLOSE_CHANGE = new BigDecimal("0.20");
    private final CorporateActionCatalog corporateActions;

    public RiskAnalyzer() { this(CorporateActionCatalog.loadDefault()); }

    @Autowired
    public RiskAnalyzer(CorporateActionCatalog corporateActions) {
        this.corporateActions = java.util.Objects.requireNonNull(corporateActions);
    }

    @Override
    public RiskAnalysisResult analyze(AnalysisContext context) {
        if (context == null || context.getCurrentPrice() == null || context.getCurrentIndicator() == null) {
            return unavailable("Current price and indicator are required");
        }
        var current = context.getCurrentPrice();
        var indicator = context.getCurrentIndicator();
        if (current.getTradingDate() == null || !current.getTradingDate().equals(indicator.getTradingDate())) {
            return unavailable("Current price and indicator dates must match");
        }
        if (!validBar(current) || !positive(indicator.getAtr14())) {
            return unavailable("Valid current OHLC and positive ATR14 are required");
        }
        // Select by date before validating: never silently replace a bad recent bar with an older one.
        TreeMap<LocalDate, DailyPrice> history = new TreeMap<>();
        var duplicates = new java.util.HashSet<LocalDate>();
        if (context.getPriceHistory() != null) {
            for (var bar : context.getPriceHistory()) {
                if (bar == null || bar.getTradingDate() == null) {
                    return unavailable("History contains a null or undated bar");
                }
                if (bar.getTradingDate().isBefore(current.getTradingDate())
                        && history.putIfAbsent(bar.getTradingDate(), bar) != null) {
                    duplicates.add(bar.getTradingDate());
                }
            }
        }
        if (history.size() < PRIOR_SESSIONS) {
            return unavailable("At least 20 distinct prior price sessions are required");
        }
        List<DailyPrice> bars = new ArrayList<>(history.values());
        if (!duplicates.isEmpty() || bars.stream().anyMatch(bar -> !validBar(bar))) {
            return unavailable("ATR source history contains duplicate dates or invalid OHLC");
        }
        bars.add(current);
        String symbol = context.getStock() == null ? null : context.getStock().getSymbol();
        // Wilder ATR retains earlier shocks. Do not release quarantine just because an
        // unexplained event has rolled out of the 20-session scoring window.
        for (int i = 1; i < bars.size(); i++) {
            var bar = bars.get(i);
            var previousClose = bars.get(i - 1).getClose();
            if (bar.getOpen().subtract(previousClose).abs().compareTo(previousClose.multiply(UNEXPLAINED_GAP)) >= 0
                    || bar.getClose().subtract(previousClose).abs()
                    .compareTo(previousClose.multiply(UNEXPLAINED_CLOSE_CHANGE)) >= 0) {
                if (corporateActions.verifiedAction(symbol, bar.getTradingDate()).isPresent()) continue;
                return unavailable("Unverified price discontinuity on " + bar.getTradingDate()
                        + "; verify corporate actions and rebuild consistent prices and ATR history");
            }
        }
        CorporateAction latestAction = corporateActions.latestActionOnOrBefore(symbol, current.getTradingDate()).orElse(null);
        BigDecimal atr = indicator.getAtr14();
        if (latestAction != null) {
            bars = bars.stream().filter(bar -> !bar.getTradingDate().isBefore(latestAction.effectiveDate())).toList();
            if (bars.size() < PRIOR_SESSIONS + 1)
                return unavailable("At least 20 post-action sessions are required after verified "
                        + latestAction.type() + " on " + latestAction.effectiveDate());
            atr = new AtrCalculator(new TrueRangeCalculator(), new WilderSmoothingCalculator())
                    .calculate(bars, 14).getLast();
            if (!positive(atr)) return unavailable("Positive post-action ATR14 is required");
        }
        bars = new ArrayList<>(bars.subList(bars.size() - PRIOR_SESSIONS - 1, bars.size()));
        BigDecimal baseline = BigDecimal.ZERO;
        BigDecimal recent = BigDecimal.ZERO;
        BigDecimal maximumGap = BigDecimal.ZERO;
        for (int i = 1; i < bars.size(); i++) {
            var bar = bars.get(i);
            var previousClose = bars.get(i - 1).getClose();
            var trueRange = bar.getHigh().subtract(bar.getLow())
                    .max(bar.getHigh().subtract(previousClose).abs())
                    .max(bar.getLow().subtract(previousClose).abs());
            var rangePercent = trueRange.multiply(BigDecimal.valueOf(100)).divide(previousClose, MathContext.DECIMAL128);
            if (i <= 15) baseline = baseline.add(rangePercent); else recent = recent.add(rangePercent);
            maximumGap = maximumGap.max(bar.getOpen().subtract(previousClose).abs()
                    .multiply(BigDecimal.valueOf(100)).divide(previousClose, MathContext.DECIMAL128));
        }
        if (baseline.signum() <= 0) return unavailable("Prior 15-session true-range baseline must be positive");
        // (recent / 5) / (baseline / 15) = 3 * recent / baseline.
        double expansion = recent.multiply(BigDecimal.valueOf(3)).divide(baseline, MathContext.DECIMAL128).doubleValue();
        double atrPercent = atr.multiply(BigDecimal.valueOf(100))
                .divide(current.getClose(), MathContext.DECIMAL128).doubleValue();
        double maxGap = maximumGap.doubleValue();
        if (!Double.isFinite(expansion) || !Double.isFinite(atrPercent) || atrPercent <= 0 || !Double.isFinite(maxGap)) {
            return unavailable("Volatility metrics are not finite");
        }
        Map<String, Integer> breakdown = new LinkedHashMap<>();
        breakdown.put("ATR percent", tier(atrPercent, 2, 4, 6, 50, 35, 15));
        breakdown.put("Range expansion", tier(expansion, 1.25, 1.75, 2.5, 25, 15, 5));
        breakdown.put("Overnight gaps", tier(maxGap, 1, 2, 4, 25, 15, 5));
        int score = breakdown.values().stream().mapToInt(Integer::intValue).sum();
        return RiskAnalysisResult.builder().score(score).strength(strength(score))
                .atrPercent(atrPercent).rangeExpansionRatio(expansion).maximumGapPercent(maxGap)
                .scoreBreakdown(breakdown)
                .reasons(List.of("ATR14 / close (%) = " + atrPercent,
                        "Recent 5 / preceding 15 mean normalized true range = " + expansion,
                        "Maximum absolute overnight gap over 20 sessions (%) = " + maxGap))
                .build();
    }

    private int tier(double value, double first, double second, double third, int best, int middle, int low) {
        return value <= first ? best : value <= second ? middle : value <= third ? low : 0;
    }

    private boolean positive(BigDecimal value) {
        return value != null && value.signum() > 0 && value.doubleValue() > 0 && Double.isFinite(value.doubleValue());
    }

    private boolean validBar(DailyPrice bar) {
        return positive(bar.getOpen()) && positive(bar.getHigh()) && positive(bar.getLow()) && positive(bar.getClose())
                && bar.getLow().compareTo(bar.getOpen()) <= 0 && bar.getLow().compareTo(bar.getClose()) <= 0
                && bar.getHigh().compareTo(bar.getOpen()) >= 0 && bar.getHigh().compareTo(bar.getClose()) >= 0;
    }

    private RiskStrength strength(int score) {
        if (score >= 85) return RiskStrength.VERY_STRONG;
        if (score >= 70) return RiskStrength.STRONG;
        if (score >= 50) return RiskStrength.NEUTRAL;
        if (score >= 25) return RiskStrength.WEAK;
        return RiskStrength.VERY_WEAK;
    }

    private RiskAnalysisResult unavailable(String reason) {
        return RiskAnalysisResult.builder().strength(RiskStrength.UNAVAILABLE)
                .scoreBreakdown(Map.of()).reasons(List.of(reason)).build();
    }
}
