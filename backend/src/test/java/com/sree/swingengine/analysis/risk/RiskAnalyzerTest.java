package com.sree.swingengine.analysis.risk;

import com.sree.swingengine.analysis.common.AnalysisContext;
import com.sree.swingengine.entity.DailyIndicator;
import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.entity.Stock;
import com.sree.swingengine.market.corporate.CorporateAction;
import com.sree.swingengine.market.corporate.CorporateActionCatalog;
import com.sree.swingengine.market.indicator.calculator.AtrCalculator;
import com.sree.swingengine.market.indicator.calculator.TrueRangeCalculator;
import com.sree.swingengine.market.indicator.calculator.WilderSmoothingCalculator;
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

    @Test void rejectsInvalidAtrSourceHistoryAndZeroRangeBaseline() {
        var context = context();
        var old = price(date.minusDays(21)); old.setClose(BigDecimal.ZERO); context.getPriceHistory().add(old);
        unavailable(context);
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
        var current = context.getCurrentPrice(); current.setOpen(BigDecimal.valueOf(109)); current.setHigh(BigDecimal.valueOf(140));
        var result = analyzer.analyze(context);
        assertThat(result.getScore()).isZero();
        assertThat(result.getStrength()).isEqualTo(RiskStrength.VERY_WEAK);
    }

    @ParameterizedTest
    @CsvSource({"90", "110", "50", "150", "200", "66.6667"})
    void quarantinesUnexplainedGapsInBothDirections(String open) {
        var context = context();
        var bar = context.getCurrentPrice();
        bar.setOpen(new BigDecimal(open));
        bar.setHigh(bar.getOpen().max(bar.getClose()).add(BigDecimal.ONE));
        bar.setLow(bar.getOpen().min(bar.getClose()).subtract(BigDecimal.ONE));
        unavailable(context);
        assertThat(analyzer.analyze(context).getReasons().getFirst()).contains("Unverified price discontinuity", date.toString());
    }

    @ParameterizedTest
    @CsvSource({"90.0001", "109.9999"})
    void gapsJustBelowQuarantineRemainAssessed(String open) {
        var context = context();
        var bar = context.getCurrentPrice();
        bar.setOpen(new BigDecimal(open));
        bar.setHigh(bar.getOpen().max(bar.getClose()).add(BigDecimal.ONE));
        bar.setLow(bar.getOpen().min(bar.getClose()).subtract(BigDecimal.ONE));
        assertThat(analyzer.analyze(context).getScore()).isNotNull();
    }

    @ParameterizedTest
    @CsvSource({"80,true", "120,true", "80.0001,false", "119.9999,false"})
    void closeDiscontinuityBoundary(String close, boolean quarantined) {
        var context = context();
        var bar = context.getCurrentPrice();
        bar.setClose(new BigDecimal(close));
        bar.setHigh(bar.getClose().max(bar.getOpen()).add(BigDecimal.ONE));
        bar.setLow(bar.getClose().min(bar.getOpen()).subtract(BigDecimal.ONE));
        assertThat(analyzer.analyze(context).getScore() == null).isEqualTo(quarantined);
    }

    @Test void quarantinePersistsBeyondScoringWindowButNeverUsesFutureEvents() {
        var context = context();
        var old = price(date.minusDays(22));
        old.setOpen(BigDecimal.valueOf(200)); old.setClose(BigDecimal.valueOf(200));
        old.setHigh(BigDecimal.valueOf(201)); old.setLow(BigDecimal.valueOf(199));
        context.getPriceHistory().add(old);
        context.getPriceHistory().add(price(date.minusDays(21)));
        unavailable(context);
        // The same discontinuity after T must have no effect, even with invalid future OHLC.
        old.setTradingDate(date.plusDays(1)); old.setLow(null);
        assertThat(analyzer.analyze(context).getScore()).isEqualTo(100);
    }

    @Test void rejectsFloatingPointUnderflowOverflowAndInvalidHistoricalFields() {
        for (var value : new BigDecimal[]{new BigDecimal("1e-400"), new BigDecimal("1e400"), BigDecimal.ZERO, BigDecimal.ONE.negate()}) {
            var context = context(); context.getCurrentIndicator().setAtr14(value); unavailable(context);
            context = context(); context.getPriceHistory().getFirst().setClose(value); unavailable(context);
        }
        var context = context(); context.getPriceHistory().getFirst().setHigh(null); unavailable(context);
        context = context(); context.getPriceHistory().getFirst().setLow(BigDecimal.valueOf(102)); unavailable(context);
    }

    @Test void usesExactlyFifteenBaselineAndFiveRecentRangesIncludingCurrent() {
        var context = context();
        // Index 15 is the last baseline range; index 16 is the first recent range.
        context.getPriceHistory().get(15).setHigh(BigDecimal.valueOf(103));
        context.getPriceHistory().get(16).setHigh(BigDecimal.valueOf(105));
        var result = analyzer.analyze(context);
        assertThat(result.getRangeExpansionRatio()).isCloseTo((14.0 / 5) / (32.0 / 15), org.assertj.core.data.Offset.offset(1e-12));
    }

    @Test void wilderAtrAndRiskAreCausalAcrossEveryHistoricalPrefix() {
        var atrCalculator = new AtrCalculator(new TrueRangeCalculator(), new WilderSmoothingCalculator());
        var prices = new ArrayList<DailyPrice>();
        for (int i = 0; i < 60; i++) {
            var bar = price(date.plusDays(i));
            bar.setHigh(BigDecimal.valueOf(101 + i % 5));
            prices.add(bar);
        }
        var allAtr = atrCalculator.calculate(prices, 14);
        assertThat(allAtr.get(12)).isNull();
        // First 14 true ranges: 2,3,4,5,6 repeated, then 2,3,4,5 = 54.
        assertThat(allAtr.get(13)).isEqualByComparingTo(new BigDecimal("3.8571428571"));
        assertThat(allAtr.get(14)).isEqualByComparingTo(new BigDecimal("4.0102040816"));
        for (int i = 20; i < prices.size(); i++) {
            var prefix = prices.subList(0, i + 1);
            var prefixAtr = atrCalculator.calculate(prefix, 14).getLast();
            assertThat(prefixAtr).isEqualByComparingTo(allAtr.get(i));
            var context = AnalysisContext.builder().currentPrice(prices.get(i)).priceHistory(prefix)
                    .currentIndicator(DailyIndicator.builder().tradingDate(prices.get(i).getTradingDate()).atr14(prefixAtr).build()).build();
            var expected = analyzer.analyze(context);
            context.setPriceHistory(prices);
            assertThat(analyzer.analyze(context)).isEqualTo(expected);
        }
    }

    @Test void consistentlyScaledHistoryHasNoArtificialCorporateActionGap() {
        var context = context();
        var factor = new BigDecimal("0.5");
        for (var bar : context.getPriceHistory()) {
            bar.setOpen(bar.getOpen().multiply(factor)); bar.setHigh(bar.getHigh().multiply(factor));
            bar.setLow(bar.getLow().multiply(factor)); bar.setClose(bar.getClose().multiply(factor));
        }
        context.getCurrentIndicator().setAtr14(BigDecimal.ONE);
        assertThat(analyzer.analyze(context).getScore()).isEqualTo(100);
    }

    @Test void historicalDiscontinuityQuarantinesEvenWhenCurrentBarIsOrdinary() {
        var context = context();
        var bar = context.getPriceHistory().get(8);
        bar.setOpen(BigDecimal.valueOf(89)); bar.setLow(BigDecimal.valueOf(88));
        unavailable(context);
    }

    @Test void verifiedMechanicalActionResetsRiskAfterTwentyPostActionSessions() {
        var actionDate=date.minusDays(20);
        var action=new CorporateAction("ACTION",actionDate,CorporateAction.Type.BONUS,"1:1 bonus","official",actionDate.minusDays(10));
        var result=new RiskAnalyzer(new CorporateActionCatalog(List.of(action))).analyze(actionContext(actionDate));
        assertThat(result.getStrength()).isNotEqualTo(RiskStrength.UNAVAILABLE);
        assertThat(result.getAtrPercent()).isEqualTo(4.0);
        assertThat(result.getMaximumGapPercent()).isZero();
    }

    @Test void unverifiedDiscontinuityStaysQuarantinedAndFutureMetadataCannotAffectToday() {
        unavailableResult(new RiskAnalyzer(new CorporateActionCatalog(List.of())).analyze(actionContext(date.minusDays(20))));
        var future=new CorporateAction("ACTION",date.plusDays(1),CorporateAction.Type.SPLIT,"future split","official",date.minusDays(1));
        unavailableResult(new RiskAnalyzer(new CorporateActionCatalog(List.of(future))).analyze(actionContext(date)));
    }

    @Test void verifiedActionRequiresCausalPostActionWarmup() {
        var actionDate=date.minusDays(5);
        var action=new CorporateAction("ACTION",actionDate,CorporateAction.Type.SPLIT,"split","official",actionDate.minusDays(3));
        var result=new RiskAnalyzer(new CorporateActionCatalog(List.of(action))).analyze(actionContext(actionDate));
        assertThat(result.getStrength()).isEqualTo(RiskStrength.UNAVAILABLE);
        assertThat(result.getReasons().getFirst()).contains("20 post-action sessions",actionDate.toString());
    }

    @Test void exactTwoPercentGapAtDecimalPricesKeepsInclusiveTier() {
        // Historical MSUMI boundary: 48.00 -> 48.96 is exactly 2%, not 2.0000000000000018%.
        var context = context();
        for (var bar : context.getPriceHistory()) {
            bar.setOpen(new BigDecimal("48.00")); bar.setClose(new BigDecimal("48.00"));
            bar.setHigh(new BigDecimal("49.00")); bar.setLow(new BigDecimal("47.00"));
        }
        context.getCurrentPrice().setOpen(new BigDecimal("48.96"));
        context.getCurrentIndicator().setAtr14(new BigDecimal("0.96"));
        var result = analyzer.analyze(context);
        assertThat(result.getMaximumGapPercent()).isEqualTo(2.0);
        assertThat(result.getScoreBreakdown()).containsEntry("Overnight gaps", 15);
    }

    private void unavailable(AnalysisContext context) {
        var result = analyzer.analyze(context);
        assertThat(result.getScore()).isNull();
        assertThat(result.getStrength()).isEqualTo(RiskStrength.UNAVAILABLE);
        assertThat(result.getScoreBreakdown()).isEmpty();
        assertThat(result.getReasons()).isNotEmpty();
    }

    private void unavailableResult(RiskAnalysisResult result) {
        assertThat(result.getScore()).isNull();
        assertThat(result.getStrength()).isEqualTo(RiskStrength.UNAVAILABLE);
    }

    private AnalysisContext actionContext(LocalDate actionDate) {
        var prices=new ArrayList<DailyPrice>();
        for(int i=40;i>=0;i--) {
            var day=date.minusDays(i);var level=day.isBefore(actionDate)?new BigDecimal("100"):new BigDecimal("50");
            prices.add(DailyPrice.builder().tradingDate(day).open(level).close(level)
                    .high(level.add(BigDecimal.ONE)).low(level.subtract(BigDecimal.ONE)).build());
        }
        return AnalysisContext.builder().stock(Stock.builder().symbol("ACTION").active(true).build())
                .currentPrice(prices.getLast()).priceHistory(prices)
                .currentIndicator(DailyIndicator.builder().tradingDate(date).atr14(new BigDecimal("99")).build()).build();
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
