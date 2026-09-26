package com.sree.swingengine.analysis.planning;

import com.sree.swingengine.analysis.common.AnalysisContext;
import com.sree.swingengine.analysis.strategy.*;
import com.sree.swingengine.analysis.risk.*;
import com.sree.swingengine.analysis.trend.TrendAnalysisResult;
import com.sree.swingengine.analysis.momentum.MomentumAnalysisResult;
import com.sree.swingengine.entity.*;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;
import static com.sree.swingengine.analysis.planning.TradePlan.Status.*;
import static com.sree.swingengine.analysis.strategy.StrategyAnalysisResult.Setup.*;

class TradePlannerTest {
    final LocalDate date = LocalDate.of(2026, 9, 18);
    final TradePlanner planner = new TradePlanner();
    final RiskAnalysisResult risk = RiskAnalysisResult.builder().score(70).strength(RiskStrength.STRONG).build();
    static BigDecimal n(String v) { return new BigDecimal(v); }
    DailyPrice bar(LocalDate d, String o, String h, String l, String c) {
        return DailyPrice.builder().tradingDate(d).open(n(o)).high(n(h)).low(n(l)).close(n(c)).volume(1000L).build();
    }
    AnalysisContext fixture(boolean pullback) {
        var prices = new ArrayList<DailyPrice>(); var indicators = new ArrayList<DailyIndicator>();
        for (int k=0;k<=20;k++) {
            var d=date.minusDays(20-k);
            prices.add(bar(d,"99","100","98","99"));
            indicators.add(DailyIndicator.builder().tradingDate(d).atr14(n("2")).relativeVolume(n("1.5"))
                    .ema20(n("97").add(BigDecimal.valueOf(k).multiply(n("0.1"))))
                    .ema50(n("94").add(BigDecimal.valueOf(k).multiply(n("0.1")))).build());
        }
        if(pullback) {
            // Earlier 20-session high is a real overhead reference. Five-bar peak precedes support touch.
            prices.set(0,bar(date.minusDays(20),"105","110","98","99"));
            prices.set(16,bar(date.minusDays(4),"100","103","98.8","100"));
            prices.set(19,bar(date.minusDays(1),"99.5","100","98.9","99"));
            prices.set(20,bar(date,"99","101","98.8","100.8"));
        } else prices.set(20,bar(date,"100","101.2","99.5","101"));
        return AnalysisContext.builder().stock(Stock.builder().symbol("TEST").active(true).build())
                .priceHistory(prices).indicatorHistory(indicators).currentPrice(prices.getLast())
                .currentIndicator(indicators.getLast()).build();
    }
    StrategyAnalysisResult strategy(AnalysisContext c) {
        return new StrategyAnalyzer().analyze(c,date,date,TrendAnalysisResult.builder().score(70).build(),
                MomentumAnalysisResult.builder().score(50).build(),risk);
    }
    TradePlan run(AnalysisContext c) { return planner.plan(c,date,date,strategy(c),risk); }
    StrategyAnalysisResult reference(StrategyAnalysisResult.Setup setup, LocalDate evaluation) {
        return StrategyAnalysisResult.builder().status(StrategyAnalysisResult.Status.DETECTED).setup(setup)
                .score(90).evaluationDate(evaluation).tradingDate(date).build();
    }
    @Test void actionableBreakoutUsesResistanceRetestNotCloseAndHasExactMath() {
        var c=fixture(false); var p=run(c);
        assertThat(p.getStatus()).isEqualTo(ACTIONABLE);
        assertThat(p.getSetup()).isEqualTo(BREAKOUT);
        assertThat(p.getEntryMethod()).isEqualTo(TradePlan.EntryMethod.RESISTANCE_RETEST_LIMIT);
        assertThat(p.getEntryPrice()).isEqualByComparingTo("100.2");
        assertThat(p.getEntryPrice()).isNotEqualByComparingTo(c.getCurrentPrice().getClose());
        assertThat(p.getStopLoss()).isEqualByComparingTo("98.2");
        assertThat(p.getRiskPerShare()).isEqualByComparingTo("2");
        assertThat(p.getTarget1()).isEqualByComparingTo("104.2");
        assertThat(p.getTarget2()).isEqualByComparingTo("106.2");
        assertThat(p.getReward1()).isEqualByComparingTo("4");
        assertThat(p.getReward2()).isEqualByComparingTo("6");
        assertThat(p.getRewardRisk1()).isEqualByComparingTo("2");
        assertThat(p.getRewardRisk2()).isEqualByComparingTo("3");
        assertThat(p.getSymbol()).isEqualTo("TEST");
        assertThat(p.getSetupScore()).isEqualTo(strategy(c).getScore());
    }
    @Test void actionablePullbackUsesRecoveryHighAndStructuralLow() {
        var c=fixture(true);
        // Put five-bar peak below entry so observed overhead does not constrain target 1.
        c.getPriceHistory().get(16).setHigh(n("101.1"));
        var p=run(c);
        assertThat(p.getStatus()).isEqualTo(ACTIONABLE);
        assertThat(p.getSetup()).isEqualTo(PULLBACK);
        assertThat(p.getEntryMethod()).isEqualTo(TradePlan.EntryMethod.RECOVERY_HIGH_STOP);
        assertThat(p.getEntryPrice()).isEqualByComparingTo("101.2");
        assertThat(p.getEntryPrice()).isNotEqualByComparingTo(c.getCurrentIndicator().getEma20());
        assertThat(p.getStopLoss()).isEqualByComparingTo("97.5");
        assertThat(p.getTarget1()).isEqualByComparingTo("108.6");
        assertThat(p.getTarget2()).isEqualByComparingTo("110");
        assertThat(p.getRewardRisk1()).isEqualByComparingTo("2");
    }
    @Test void nearbyObservedHighRejectsLowRewardRiskAndOmitsDuplicateTarget() {
        var p=run(fixture(true));
        assertThat(p.getStatus()).isEqualTo(NOT_ACTIONABLE);
        assertThat(p.getTarget1()).isEqualByComparingTo("103");
        assertThat(p.getReward1()).isEqualByComparingTo("1.8");
        assertThat(p.getRiskPerShare()).isEqualByComparingTo("3.7");
        assertThat(p.getTarget2()).isNull();
        assertThat(p.getReward2()).isNull();
        assertThat(p.getInvalidationReason()).contains("below 1.50");
    }
    @Test void structuralStopCanBeWiderThanOneAtr() {
        var c=fixture(false); c.getCurrentPrice().setLow(n("97"));
        var p=run(c);
        assertThat(p.getStatus()).isEqualTo(ACTIONABLE);
        assertThat(p.getStopLoss()).isEqualByComparingTo("96.5");
        assertThat(p.getRiskPerShare()).isEqualByComparingTo("3.7");
    }
    @Test void stopNoiseFloorIsOneAtr() {
        var p=run(fixture(false));
        assertThat(p.getRiskPerShare()).isEqualByComparingTo("2");
        assertThat(p.getCalculationBreakdown().get("Buffered structural stop")).isEqualByComparingTo("99");
    }
    void olderOverhead(AnalysisContext c, String high) {
        c.getPriceHistory().addFirst(bar(date.minusDays(21),"100",high,"98","100"));
    }
    @Test void exactMinimumRewardRiskBoundaryIsInclusive() {
        var c=fixture(false); olderOverhead(c,"103.2");
        var p=run(c);
        assertThat(p.getStatus()).isEqualTo(ACTIONABLE);
        assertThat(p.getRewardRisk1()).isEqualByComparingTo("1.5");
        c.getPriceHistory().getFirst().setHigh(n("103.199999999999999999"));
        assertThat(run(c).getStatus()).isEqualTo(NOT_ACTIONABLE);
    }
    @Test void maximumStopBoundaryIsInclusive() {
        var c=fixture(false); c.getCurrentPrice().setLow(n("94.7"));
        assertThat(run(c).getStatus()).isEqualTo(ACTIONABLE);
        assertThat(run(c).getRiskPerShare()).isEqualByComparingTo("6");
        c.getCurrentPrice().setLow(n("94.6999"));
        assertThat(run(c).getInvalidationReason()).contains("exceeds 3 ATR");
    }
    @Test void noneHasNoLevels() {
        var c=fixture(false);
        var none=StrategyAnalysisResult.builder().status(StrategyAnalysisResult.Status.NONE).setup(NONE).build();
        var p=planner.plan(c,date,date,none,risk);
        assertThat(p.getStatus()).isEqualTo(NOT_ACTIONABLE); assertThat(p.getEntryPrice()).isNull();
    }
    @Test void notEligibleCannotProduceLevels() {
        var c=fixture(false);
        var s=StrategyAnalysisResult.builder().status(StrategyAnalysisResult.Status.NOT_ELIGIBLE).setup(NONE).build();
        assertThat(planner.plan(c,date,date,s,risk).getStatus()).isEqualTo(NOT_ACTIONABLE);
    }
    @Test void unavailableRiskCannotProduceLevelsEvenWithDetectedReference() {
        var c=fixture(false);
        var p=planner.plan(c,date,date,strategy(c),RiskAnalysisResult.builder().strength(RiskStrength.UNAVAILABLE).build());
        assertThat(p.getStatus()).isEqualTo(UNAVAILABLE); assertThat(p.getEntryPrice()).isNull();
    }
    @Test void staleSymbolAndMissedExpectedExchangeSessionAreBlocked() {
        var c=fixture(false);
        assertThat(planner.plan(c,date.plusDays(1),date.plusDays(1),strategy(c),risk).getStatus()).isEqualTo(NOT_ACTIONABLE);
        assertThat(planner.plan(c,date.plusDays(3),date,reference(BREAKOUT,date.plusDays(3)),risk).getStatus()).isEqualTo(NOT_ACTIONABLE);
        assertThat(planner.plan(c,date.plusDays(2),date,reference(BREAKOUT,date.plusDays(2)),risk).getStatus()).isEqualTo(ACTIONABLE);
    }
    @Test void inactiveAndZeroVolumeAreBlockedIndependentlyOfStrategyReference() {
        var c=fixture(false); var s=strategy(c); c.getStock().setActive(false);
        assertThat(planner.plan(c,date,date,s,risk).getStatus()).isEqualTo(NOT_ACTIONABLE);
        c.getStock().setActive(true); c.getCurrentPrice().setVolume(0L);
        assertThat(planner.plan(c,date,date,s,risk).getStatus()).isEqualTo(NOT_ACTIONABLE);
    }
    @Test void insufficientHistoryIsUnavailable() {
        var c=fixture(false); var s=strategy(c); c.getPriceHistory().removeFirst();
        assertThat(planner.plan(c,date,date,s,risk).getStatus()).isEqualTo(UNAVAILABLE);
    }
    @Test void invalidOhlcIsUnavailable() {
        var c=fixture(false); var s=strategy(c); c.getCurrentPrice().setLow(n("102"));
        assertThat(planner.plan(c,date,date,s,risk).getStatus()).isEqualTo(UNAVAILABLE);
    }
    @Test void nonpositiveStopIsExplicitlyRejected() {
        var c=fixture(false); c.getCurrentPrice().setLow(n("0.1"));
        var p=planner.plan(c,date,date,reference(BREAKOUT,date),risk);
        assertThat(p.getStatus()).isEqualTo(NOT_ACTIONABLE);
        assertThat(p.getInvalidationReason()).contains("Invalid long entry/stop");
        assertThat(p.getTarget1()).isNull();
    }
    @Test void missingAtrIsUnavailable() {
        var c=fixture(false); var s=strategy(c); c.getCurrentIndicator().setAtr14(null);
        assertThat(planner.plan(c,date,date,s,risk).getStatus()).isEqualTo(UNAVAILABLE);
    }
    @Test void duplicateHistoryAndDuplicateAlignedIndicatorAreUnavailable() {
        var c=fixture(false); var s=strategy(c); c.getPriceHistory().add(c.getCurrentPrice());
        assertThat(planner.plan(c,date,date,s,risk).getStatus()).isEqualTo(UNAVAILABLE);
        c=fixture(false); s=strategy(c); c.getIndicatorHistory().add(c.getCurrentIndicator());
        assertThat(planner.plan(c,date,date,s,risk).getStatus()).isEqualTo(UNAVAILABLE);
    }
    @Test void mismatchedCurrentPriceAndStrategyDateAreUnavailable() {
        var c=fixture(false); var s=strategy(c);
        c.setCurrentPrice(bar(date,"100","102","99","101"));
        assertThat(planner.plan(c,date,date,s,risk).getStatus()).isEqualTo(UNAVAILABLE);
        c=fixture(false);
        assertThat(planner.plan(c,date,date,reference(BREAKOUT,date.minusDays(1)),risk).getStatus()).isEqualTo(UNAVAILABLE);
    }
    @Test void futureCandlesAndIndicatorsCannotChangeLevels() {
        var c=fixture(false); var s=strategy(c); var expected=run(c);
        c.getPriceHistory().add(bar(date.plusDays(1),"103","103.2","100","102"));
        c.getIndicatorHistory().add(DailyIndicator.builder().tradingDate(date.plusDays(1)).atr14(n("500")).build());
        assertThat(planner.plan(c,date,date,s,risk)).isEqualTo(expected);
        c.setCurrentPrice(c.getPriceHistory().getLast());
        assertThat(planner.plan(c,date,date,s,risk).getStatus()).isEqualTo(NOT_ACTIONABLE);
    }
    @Test void futureRecoveryCannotMakeTodaysPullbackReferenceValid() {
        var c=fixture(true); c.getCurrentPrice().setClose(n("99.5"));
        c.getPriceHistory().add(bar(date.plusDays(1),"100","110","99","109"));
        assertThat(planner.plan(c,date,date,reference(PULLBACK,date),risk).getStatus()).isEqualTo(UNAVAILABLE);
    }
    @Test void deterministicIncludingShuffledHistory() {
        var c=fixture(false); var expected=run(c);
        Collections.reverse(c.getPriceHistory()); Collections.reverse(c.getIndicatorHistory());
        assertThat(run(c)).isEqualTo(expected); assertThat(run(c)).isEqualTo(expected);
    }
    @Test void malformedOrAbsentInputsAreUnavailable() {
        var c=fixture(false); var s=strategy(c); c.getPriceHistory().add(null);
        assertThat(planner.plan(c,date,date,s,risk).getStatus()).isEqualTo(UNAVAILABLE);
        assertThat(planner.plan(null,date,date,s,risk).getStatus()).isEqualTo(UNAVAILABLE);
        assertThat(planner.plan(fixture(false),date,date,null,risk).getStatus()).isEqualTo(UNAVAILABLE);
    }
}
