package com.sree.swingengine.analysis.risk;

import com.sree.swingengine.analysis.common.AnalysisContext;
import com.sree.swingengine.analysis.common.Analyzer;
import com.sree.swingengine.entity.DailyPrice;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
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
        bars = new ArrayList<>(bars.subList(bars.size() - PRIOR_SESSIONS, bars.size()));
        if (bars.stream().anyMatch(bar -> duplicates.contains(bar.getTradingDate()) || !validBar(bar))) {
            return unavailable("Recent history contains duplicate dates or invalid OHLC");
        }
        bars.add(current);
        double baseline = 0;
        double recent = 0;
        double maxGap = 0;
        for (int i = 1; i < bars.size(); i++) {
            var bar = bars.get(i);
            double previousClose = bars.get(i - 1).getClose().doubleValue();
            double high = bar.getHigh().doubleValue();
            double low = bar.getLow().doubleValue();
            double trueRange = Math.max(high - low, Math.max(Math.abs(high - previousClose), Math.abs(low - previousClose)));
            double rangePercent = 100 * trueRange / previousClose;
            if (i <= 15) baseline += rangePercent; else recent += rangePercent;
            maxGap = Math.max(maxGap, 100 * Math.abs(bar.getOpen().doubleValue() - previousClose) / previousClose);
        }
        if (baseline <= 0) return unavailable("Prior 15-session true-range baseline must be positive");
        double expansion = (recent / 5) / (baseline / 15);
        double atrPercent = 100 * indicator.getAtr14().doubleValue() / current.getClose().doubleValue();
        if (!Double.isFinite(expansion) || !Double.isFinite(atrPercent) || !Double.isFinite(maxGap)) {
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
        return value != null && value.signum() > 0 && Double.isFinite(value.doubleValue());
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
