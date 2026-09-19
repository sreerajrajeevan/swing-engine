package com.sree.swingengine.analysis.risk;

import com.sree.swingengine.analysis.common.AnalysisContext;
import com.sree.swingengine.entity.DailyIndicator;
import com.sree.swingengine.entity.DailyPrice;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RiskAnalyzerTest {
    private final RiskAnalyzer analyzer = new RiskAnalyzer();
    private final LocalDate date = LocalDate.of(2026, 9, 18);

    @Test void scoresStableHistoryAndPreservesBreakdown() {
        var result = analyzer.analyze(context());
        assertThat(result.getScore()).isEqualTo(100);
        assertThat(result.getStrength()).isEqualTo(RiskStrength.VERY_STRONG);
        assertThat(result.getAtrPercent()).isEqualTo(2.0);
        assertThat(result.getRangeExpansionRatio()).isEqualTo(1.0);
        assertThat(result.getMaximumGapPercent()).isZero();
        assertThat(result.getScoreBreakdown()).containsEntry("ATR percent", 50)
                .containsEntry("Range expansion", 25).containsEntry("Overnight gaps", 25);
        assertThat(result.getScoreBreakdown().values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(result.getScore());
    }

    @ParameterizedTest
    @CsvSource({"0.01,50", "2,50", "2.0001,35", "4,35", "4.0001,15", "6,15", "6.0001,0"})
    void atrBoundaries(String atr, int points) {
        var context = context();
        context.getCurrentIndicator().setAtr14(new BigDecimal(atr));
        assertThat(analyzer.analyze(context).getScoreBreakdown()).containsEntry("ATR percent", points);
    }

    @ParameterizedTest
    @CsvSource({"1.25,25", "1.2501,15", "1.75,15", "1.7501,5", "2.5,5", "2.5001,0"})
    void expansionBoundaries(double ratio, int points) {
        var context = context();
        for (var bar : context.getPriceHistory()) {
            if (!bar.getTradingDate().isBefore(date.minusDays(4))) {
                bar.setHigh(BigDecimal.valueOf(100 + ratio));
                bar.setLow(BigDecimal.valueOf(100 - ratio));
            }
        }
        assertThat(analyzer.analyze(context).getScoreBreakdown()).containsEntry("Range expansion", points);
    }

    @ParameterizedTest
    @CsvSource({"1,25", "1.0001,15", "2,15", "2.0001,5", "4,5", "4.0001,0", "-4.0001,0"})
    void gapBoundariesIncludeBothDirections(double gap, int points) {
        var context = context();
        var bar = context.getCurrentPrice();
        bar.setOpen(BigDecimal.valueOf(100 + gap));
        bar.setHigh(BigDecimal.valueOf(Math.max(101, 101 + gap)));
        bar.setLow(BigDecimal.valueOf(Math.min(99, 99 + gap)));
        assertThat(analyzer.analyze(context).getScoreBreakdown()).containsEntry("Overnight gaps", points);
    }

    @Test void ignoresFutureAndCurrentHistoryCopiesAndDoesNotMutateInput() {
        var context = context();
        var future = price(date.plusDays(1)); future.setHigh(BigDecimal.valueOf(9999));
        context.getPriceHistory().add(future);
        context.getPriceHistory().add(price(date));
        Collections.reverse(context.getPriceHistory());
        var original = List.copyOf(context.getPriceHistory());
        assertThat(analyzer.analyze(context).getScore()).isEqualTo(100);
        assertThat(context.getPriceHistory()).containsExactlyElementsOf(original);
    }

    @Test void requiresTwentyPriorSessionsAndAcceptsCurrentOutsideHistory() {
        var context = context();
        context.getPriceHistory().remove(context.getCurrentPrice());
        assertThat(analyzer.analyze(context).getScore()).isEqualTo(100);
        context.getPriceHistory().removeFirst();
        unavailable(context);
        context.setPriceHistory(null);
        unavailable(context);
    }

    @Test void rejectsMissingInputsAndDateMismatch() {
        unavailable(null);
        unavailable(AnalysisContext.builder().build());
        var context = context(); context.getCurrentIndicator().setTradingDate(date.minusDays(1)); unavailable(context);
        context = context(); context.getCurrentPrice().setTradingDate(null); unavailable(context);
        context = context(); context.setCurrentIndicator(null); unavailable(context);
    }

    @Test void rejectsInvalidAtrAndOhlcRatherThanAwardingLowRisk() {
        for (var atr : new BigDecimal[]{null, BigDecimal.ZERO, BigDecimal.ONE.negate()}) {
            var context = context(); context.getCurrentIndicator().setAtr14(atr); unavailable(context);
        }
        var context = context(); context.getCurrentPrice().setClose(BigDecimal.ZERO); unavailable(context);
        context = context(); context.getCurrentPrice().setLow(BigDecimal.valueOf(101)); unavailable(context);
        context = context(); context.getPriceHistory().get(5).setOpen(null); unavailable(context);
        context = context(); context.getPriceHistory().add(null); unavailable(context);
        context = context(); context.getPriceHistory().add(DailyPrice.builder().build()); unavailable(context);
        context = context(); context.getPriceHistory().add(price(date.minusDays(1))); unavailable(context);
    }

    @Test void ignoresInvalidOldBarsOutsideWindowButRejectsZeroRangeBaseline() {
        var context = context();
        var old = price(date.minusDays(21)); old.setClose(BigDecimal.ZERO); context.getPriceHistory().add(old);
        assertThat(analyzer.analyze(context).getScore()).isEqualTo(100);
        context = context();
        for (var bar : context.getPriceHistory()) { bar.setHigh(BigDecimal.valueOf(100)); bar.setLow(BigDecimal.valueOf(100)); }
        unavailable(context);
    }

    @Test void scaleInvariantAndUsesWorstHistoricalGap() {
        var context = context();
        context.getPriceHistory().get(4).setOpen(BigDecimal.valueOf(105));
        context.getPriceHistory().get(4).setHigh(BigDecimal.valueOf(106));
        var first = analyzer.analyze(context);
        assertThat(first.getMaximumGapPercent()).isEqualTo(5.0);
        context.getCurrentIndicator().setAtr14(BigDecimal.valueOf(20));
        for (var bar : context.getPriceHistory()) {
            bar.setOpen(bar.getOpen().multiply(BigDecimal.TEN)); bar.setClose(bar.getClose().multiply(BigDecimal.TEN));
            bar.setHigh(bar.getHigh().multiply(BigDecimal.TEN)); bar.setLow(bar.getLow().multiply(BigDecimal.TEN));
        }
        assertThat(analyzer.analyze(context).getScore()).isEqualTo(first.getScore());
    }

    @Test void validExtremeRiskCanScoreZero() {
        var context = context(); context.getCurrentIndicator().setAtr14(BigDecimal.TEN);
        var current = context.getCurrentPrice(); current.setOpen(BigDecimal.valueOf(110)); current.setHigh(BigDecimal.valueOf(130));
        var result = analyzer.analyze(context);
        assertThat(result.getScore()).isZero();
        assertThat(result.getStrength()).isEqualTo(RiskStrength.VERY_WEAK);
    }

    private void unavailable(AnalysisContext context) {
        var result = analyzer.analyze(context);
        assertThat(result.getScore()).isNull();
        assertThat(result.getStrength()).isEqualTo(RiskStrength.UNAVAILABLE);
        assertThat(result.getScoreBreakdown()).isEmpty();
        assertThat(result.getReasons()).isNotEmpty();
    }

    private AnalysisContext context() {
        List<DailyPrice> prices = new ArrayList<>();
        for (int i = 20; i >= 0; i--) prices.add(price(date.minusDays(i)));
        return AnalysisContext.builder().currentPrice(prices.getLast()).priceHistory(prices)
                .currentIndicator(DailyIndicator.builder().tradingDate(date).atr14(BigDecimal.valueOf(2)).build()).build();
    }

    private DailyPrice price(LocalDate day) {
        return DailyPrice.builder().tradingDate(day).open(BigDecimal.valueOf(100)).close(BigDecimal.valueOf(100))
                .high(BigDecimal.valueOf(101)).low(BigDecimal.valueOf(99)).build();
    }
}
