package com.sree.swingengine.analysis.strategy;

import com.sree.swingengine.analysis.common.AnalysisContext;
import com.sree.swingengine.analysis.trend.TrendAnalysisResult;
import com.sree.swingengine.analysis.momentum.MomentumAnalysisResult;
import com.sree.swingengine.analysis.risk.*;
import com.sree.swingengine.entity.*;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import static org.assertj.core.api.Assertions.assertThat;
import static com.sree.swingengine.analysis.strategy.StrategyAnalysisResult.*;

class StrategyAnalyzerTest {
    final LocalDate date = LocalDate.of(2026, 9, 18);
    final StrategyAnalyzer analyzer = new StrategyAnalyzer();
    final TrendAnalysisResult trend = TrendAnalysisResult.builder().score(70).build();
    final MomentumAnalysisResult momentum = MomentumAnalysisResult.builder().score(50).build();
    RiskAnalysisResult risk = RiskAnalysisResult.builder().score(70).strength(RiskStrength.STRONG).build();
    static BigDecimal n(double x) { return BigDecimal.valueOf(x); }
    DailyPrice bar(LocalDate d, double o, double h, double l, double c) {
        return DailyPrice.builder().tradingDate(d).open(n(o)).high(n(h)).low(n(l)).close(n(c)).volume(1000L).build();
    }
    AnalysisContext fixture() {
        var prices = new ArrayList<DailyPrice>();
        var indicators = new ArrayList<DailyIndicator>();
        for (int k = 0; k <= 20; k++) {
            var d = date.minusDays(20-k);
            prices.add(bar(d, 99, 100, 98, 99));
            indicators.add(DailyIndicator.builder().tradingDate(d).ema20(n(95 + k * .1))
                    .ema50(n(94 + k * .1)).atr14(n(2)).relativeVolume(n(1.5)).build());
        }
        prices.set(20, bar(date, 100, 101.2, 99.5, 101));
        return AnalysisContext.builder().priceHistory(prices).indicatorHistory(indicators)
                .currentPrice(prices.getLast()).currentIndicator(indicators.getLast()).build();
    }
    StrategyAnalysisResult run(AnalysisContext c) { return analyzer.analyze(c, date, date, trend, momentum, risk); }
    void candle(AnalysisContext c, double o, double h, double l, double close) {
        var p = bar(date, o, h, l, close); c.getPriceHistory().set(20, p); c.setCurrentPrice(p);
    }
    @Test void validBreakoutScoresStructureAndConfirmations() {
        var result = run(fixture());
        assertThat(result.getSetup()).isEqualTo(Setup.BREAKOUT);
        assertThat(result.getScore()).isEqualTo(100);
        assertThat(result.getScoreBreakdown().values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(100);
        assertThat(result.getEvaluationDate()).isEqualTo(date);
    }
    @Test void highVolumeAndAboveEmaAreNotStructuralBreakout() {
        var c = fixture(); candle(c, 99.5, 101, 99, 100.1);
        c.getCurrentIndicator().setRelativeVolume(n(10));
        assertThat(run(c).getStatus()).isEqualTo(Status.NONE);
    }
    @Test void wickAboveResistanceDoesNotQualify() {
        var c = fixture(); candle(c, 99, 104, 98, 100);
        assertThat(run(c).getSetup()).isEqualTo(Setup.NONE);
    }
    @Test void confirmationGatesAreRequired() {
        var c = fixture(); c.getCurrentIndicator().setRelativeVolume(n(1.1999));
        assertThat(run(c).getStatus()).isEqualTo(Status.NONE);
        c.getCurrentIndicator().setRelativeVolume(n(1.5)); trend.setScore(69);
        assertThat(run(c).getStatus()).isEqualTo(Status.NONE);
        trend.setScore(70); momentum.setScore(49);
        assertThat(run(c).getStatus()).isEqualTo(Status.NONE);
    }
    AnalysisContext pullback() {
        var c = fixture();
        for (int k = 0; k <= 20; k++) c.getIndicatorHistory().get(k).setEma20(n(97 + k * .1));
        c.getPriceHistory().set(16, bar(date.minusDays(4), 99, 102, 98.8, 100));
        c.getPriceHistory().set(19, bar(date.minusDays(1), 99.5, 100, 98.9, 99));
        candle(c, 99, 101, 98.8, 100.8);
        c.getCurrentIndicator().setRelativeVolume(n(.8));
        return c;
    }
    @Test void validPullback() {
        var result = run(pullback());
        assertThat(result.getSetup()).isEqualTo(Setup.PULLBACK);
        assertThat(result.getScore()).isEqualTo(90);
    }
    @Test void ordinaryDeclineHasNoRecovery() {
        var c = pullback(); candle(c, 100, 100.5, 97, 98);
        assertThat(run(c).getStatus()).isEqualTo(Status.NONE);
    }
    @Test void pullbackRequiresEstablishedRisingAverages() {
        var c = pullback(); c.getCurrentIndicator().setEma50(n(94));
        assertThat(run(c).getStatus()).isEqualTo(Status.NONE);
    }
    @Test void pullbackMustHaveEarlierPeakAndSupportTouch() {
        var c = pullback();
        for (var p : c.getPriceHistory().subList(15, 20)) { p.setHigh(n(99.9)); p.setClose(n(99)); p.setOpen(n(99)); p.setLow(n(98.9)); }
        assertThat(run(c).getStatus()).isEqualTo(Status.NONE);
    }
    @Test void insufficientAndMissingHistoryAreExplicit() {
        var c = fixture(); c.getPriceHistory().removeFirst();
        assertThat(run(c).getStatus()).isEqualTo(Status.NOT_ELIGIBLE);
        c = fixture(); c.setIndicatorHistory(null);
        assertThat(run(c).getScore()).isNull();
        assertThat(run(c).getStatus()).isEqualTo(Status.NOT_ELIGIBLE);
    }
    @Test void invalidAndDuplicateHistoryAreExplicit() {
        var c = fixture(); c.getPriceHistory().getFirst().setHigh(n(1));
        assertThat(run(c).getStatus()).isEqualTo(Status.NOT_ELIGIBLE);
        c = fixture(); c.getPriceHistory().set(0, c.getPriceHistory().get(1));
        assertThat(run(c).getStatus()).isEqualTo(Status.NOT_ELIGIBLE);
        c = fixture(); c.getIndicatorHistory().add(c.getCurrentIndicator());
        assertThat(run(c).getStatus()).isEqualTo(Status.NOT_ELIGIBLE);
    }
    @Test void missingRequiredIndicatorIsUnavailable() {
        var c = fixture(); c.getCurrentIndicator().setAtr14(null);
        assertThat(run(c).getStatus()).isEqualTo(Status.NOT_ELIGIBLE);
        c = fixture(); c.getIndicatorHistory().remove(19);
        assertThat(run(c).getStatus()).isEqualTo(Status.NOT_ELIGIBLE);
    }
    @Test void unavailableRiskCannotProduceSetup() {
        risk = RiskAnalysisResult.builder().strength(RiskStrength.UNAVAILABLE).build();
        assertThat(run(fixture()).getReasons()).containsExactly("Risk UNAVAILABLE");
        assertThat(run(fixture()).getScore()).isNull();
    }
    @Test void staleOrUnknownMarketSessionIsIneligible() {
        assertThat(analyzer.analyze(fixture(), date.plusDays(1), date.plusDays(1), trend, momentum, risk).getStatus()).isEqualTo(Status.NOT_ELIGIBLE);
        assertThat(analyzer.analyze(fixture(), date, null, trend, momentum, risk).getStatus()).isEqualTo(Status.NOT_ELIGIBLE);
    }
    @Test void snapshotBecomesStaleAtTheNextExpectedExchangeSession() {
        assertThat(analyzer.analyze(fixture(), date.plusDays(2), date, trend, momentum, risk).getStatus()).isEqualTo(Status.DETECTED);
        assertThat(analyzer.analyze(fixture(), date.plusDays(3), date, trend, momentum, risk).getStatus()).isEqualTo(Status.NOT_ELIGIBLE);
    }
    @Test void sameDayAndNonTradingEvaluationDateUseStoredSession() {
        assertThat(run(fixture()).getStatus()).isEqualTo(Status.DETECTED);
        var r = analyzer.analyze(fixture(), date.plusDays(2), date, trend, momentum, risk);
        assertThat(r.getStatus()).isEqualTo(Status.DETECTED);
        assertThat(r.getTradingDate()).isEqualTo(date);
    }
    @Test void futureRowsCannotChangeResult() {
        var c = fixture(); var expected = run(c);
        c.getPriceHistory().add(bar(date.plusDays(1), 500, 600, 400, 550));
        c.getIndicatorHistory().add(DailyIndicator.builder().tradingDate(date.plusDays(1)).ema20(n(1000)).build());
        assertThat(run(c)).isEqualTo(expected);
        c.setCurrentPrice(c.getPriceHistory().getLast());
        assertThat(run(c).getStatus()).isEqualTo(Status.NOT_ELIGIBLE);
    }
    @Test void breakoutExtensionAndVolumeBoundaries() {
        var c = fixture(); candle(c, 99.9, 100.3, 99.8, 100.2);
        c.getCurrentIndicator().setRelativeVolume(n(1.2));
        assertThat(run(c).getSetup()).isEqualTo(Setup.BREAKOUT);
        candle(c, 99.9, 100.3, 99.8, 100.1999);
        assertThat(run(c).getStatus()).isEqualTo(Status.NONE);
        candle(c, 100, 103.2, 99.9, 103);
        assertThat(run(c).getSetup()).isEqualTo(Setup.BREAKOUT);
        candle(c, 100, 103.2, 99.9, 103.0001);
        assertThat(run(c).getStatus()).isEqualTo(Status.NONE);
    }
    @Test void pullbackVolumeBoundary() {
        var c = pullback(); assertThat(run(c).getSetup()).isEqualTo(Setup.PULLBACK);
        c.getCurrentIndicator().setRelativeVolume(n(.7999));
        assertThat(run(c).getStatus()).isEqualTo(Status.NONE);
    }
    @Test void bothCandidatesSelectHigherScoreThenBreakoutOnTie() {
        var b = run(fixture()); var p = run(pullback());
        assertThat(analyzer.select(b, p, date, date).getSetup()).isEqualTo(Setup.BREAKOUT);
        var c = pullback(); c.getCurrentIndicator().setRelativeVolume(n(1)); var strongPullback = run(c);
        assertThat(analyzer.select(b, strongPullback, date, date).getSetup()).isEqualTo(Setup.BREAKOUT);
        var lowBreakout = StrategyAnalysisResult.builder().setup(Setup.BREAKOUT).score(80).build();
        assertThat(analyzer.select(lowBreakout, strongPullback, date, date).getSetup()).isEqualTo(Setup.PULLBACK);
    }
    @Test void bothStructuresCanQualifyAndTieSelectsBreakout() {
        var c = fixture();
        for (int k = 0; k <= 20; k++) c.getIndicatorHistory().get(k).setEma20(n(97 + k * .1));
        var result = run(c);
        assertThat(result.getSetup()).isEqualTo(Setup.BREAKOUT);
        assertThat(result.getReasons()).contains("Both qualified: higher score wins; equal scores favor BREAKOUT");
    }
    @Test void inactiveOrNonTradingStockCannotQualify() {
        var c = fixture();
        c.setStock(Stock.builder().symbol("TEST").active(false).build());
        assertThat(run(c).getStatus()).isEqualTo(Status.NOT_ELIGIBLE);
        c.getStock().setActive(true);
        c.getCurrentPrice().setVolume(0L);
        assertThat(run(c).getStatus()).isEqualTo(Status.NOT_ELIGIBLE);
    }
    @Test void noneHasNoInventedScoreOrStrength() {
        var c = fixture(); trend.setScore(0); var result = run(c);
        assertThat(result.getStatus()).isEqualTo(Status.NONE);
        assertThat(result.getScore()).isNull(); assertThat(result.getStrength()).isNull();
        assertThat(result.getScoreBreakdown()).isEmpty();
    }
}
