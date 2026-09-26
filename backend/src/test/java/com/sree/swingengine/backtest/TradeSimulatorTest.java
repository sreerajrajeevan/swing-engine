package com.sree.swingengine.backtest;

import com.sree.swingengine.analysis.planning.TradePlan;
import com.sree.swingengine.analysis.strategy.StrategyAnalysisResult.Setup;
import com.sree.swingengine.entity.DailyPrice;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static com.sree.swingengine.backtest.BacktestTrade.ExitReason.*;

class TradeSimulatorTest {
    static final LocalDate T=LocalDate.of(2025,1,1);
    static BigDecimal n(double v) { return BigDecimal.valueOf(v); }
    static DailyPrice bar(int day,double o,double h,double l,double c) {
        return DailyPrice.builder().tradingDate(T.plusDays(day)).open(n(o)).high(n(h)).low(n(l)).close(n(c)).volume(1000L).build();
    }
    static TradePlan plan(TradePlan.EntryMethod method) {
        return TradePlan.builder().symbol("TEST").evaluationDate(T).tradingDate(T).status(TradePlan.Status.ACTIONABLE)
                .setup(method==TradePlan.EntryMethod.RECOVERY_HIGH_STOP ? Setup.PULLBACK : Setup.BREAKOUT)
                .entryMethod(method).entryPrice(n(100)).stopLoss(n(90)).target1(n(120)).target2(n(130)).riskPerShare(n(10))
                .reasons(List.of("synthetic")).calculationBreakdown(Map.of()).build();
    }
    static TradePlan stop() { return plan(TradePlan.EntryMethod.RECOVERY_HIGH_STOP); }
    static TradePlan limit() { return plan(TradePlan.EntryMethod.RESISTANCE_RETEST_LIMIT); }
    static BacktestConfig config(int expiry,int holding,BacktestConfig.Costs costs) {
        return new BacktestConfig(T,T.plusDays(30),250,expiry,holding,costs);
    }
    BacktestTrade run(TradePlan p,int expiry,int holding, DailyPrice... bars) {
        return new TradeSimulator().simulate(p,List.of(bars),Arrays.stream(bars).map(DailyPrice::getTradingDate).toList(),
                config(expiry,holding,BacktestConfig.Costs.frictionlessResearch()));
    }
    @Test void noEntryOnSignalCandle() {
        assertThat(run(stop(),3,20,bar(0,100,125,85,105)).exitReason()).isEqualTo(DATA_END);
        assertThat(run(stop(),3,20,bar(0,100,125,85,105)).filled()).isFalse();
    }
    @Test void normalEntryThenTargetUsesT1NotT2() {
        var r=run(stop(),3,20,bar(1,99,105,95,101),bar(2,110,135,100,130));
        assertThat(r.exitReason()).isEqualTo(TARGET); assertThat(r.exitFillPrice()).isEqualByComparingTo("120");
        assertThat(r.holdingSessions()).isEqualTo(2); assertThat(r.realizedR()).isEqualByComparingTo("2");
        assertThat(r.plan().getTarget2()).isEqualByComparingTo("130");
    }
    @Test void normalStop() {
        var r=run(stop(),3,20,bar(1,100,105,95,101),bar(2,100,105,89,95));
        assertThat(r.exitReason()).isEqualTo(STOP); assertThat(r.realizedR()).isEqualByComparingTo("-1");
    }
    @Test void entryExpiresOnExactBoundary() {
        var r=run(stop(),2,20,bar(1,95,99,91,95),bar(2,95,99,91,95),bar(3,100,125,95,120));
        assertThat(r.exitReason()).isEqualTo(ENTRY_EXPIRED); assertThat(r.filled()).isFalse();
    }
    @Test void entryMayFillOnLastAllowedSession() {
        assertThat(run(stop(),2,1,bar(1,95,99,91,95),bar(2,100,110,95,105)).exitReason()).isEqualTo(TIMEOUT);
    }
    @Test void timeoutCountsEntryAsSessionOne() {
        var r=run(stop(),3,2,bar(1,100,110,95,105),bar(2,105,115,100,110),bar(3,110,125,100,120));
        assertThat(r.exitReason()).isEqualTo(TIMEOUT); assertThat(r.exitDate()).isEqualTo(T.plusDays(2));
        assertThat(r.exitFillPrice()).isEqualByComparingTo("110");
    }
    @Test void twentySessionBoundary() {
        var bars=new ArrayList<DailyPrice>(); for(int k=1;k<=21;k++) bars.add(bar(k,100,110,95,105));
        var r=run(stop(),3,20,bars.toArray(DailyPrice[]::new));
        assertThat(r.holdingSessions()).isEqualTo(20); assertThat(r.exitDate()).isEqualTo(T.plusDays(20));
    }
    @Test void stopEntryGapPaysOpen() {
        var r=run(stop(),3,1,bar(1,110,115,105,112));
        assertThat(r.entryFillPrice()).isEqualByComparingTo("110"); assertThat(r.realizedR()).isEqualByComparingTo(".2");
    }
    @Test void limitGapFillsAtOpenAndNeverOverLimit() {
        var r=run(limit(),3,1,bar(1,95,110,94,105));
        assertThat(r.entryFillPrice()).isEqualByComparingTo("95");
        var costs=new BacktestConfig.Costs(true,n(1000),n(0),n(0));
        r=new TradeSimulator().simulate(limit(),List.of(bar(1,95,110,94,105)),List.of(T.plusDays(1)),config(3,1,costs));
        assertThat(r.entryFillPrice()).isEqualByComparingTo("100");
    }
    @Test void limitAboveMarketMustActuallyBeTouched() {
        assertThat(run(limit(),1,20,bar(1,110,115,105,112)).exitReason()).isEqualTo(ENTRY_EXPIRED);
    }
    @Test void stopGapPaysWorseOpen() {
        var r=run(stop(),3,20,bar(1,100,110,95,105),bar(2,80,85,75,82));
        assertThat(r.exitFillPrice()).isEqualByComparingTo("80"); assertThat(r.realizedR()).isEqualByComparingTo("-2");
    }
    @Test void limitGapBelowStopImmediatelyStopsAtOpen() {
        var r=run(limit(),3,20,bar(1,80,95,75,85));
        assertThat(r.exitReason()).isEqualTo(STOP); assertThat(r.entryFillPrice()).isEqualByComparingTo("80");
        assertThat(r.exitFillPrice()).isEqualByComparingTo("80");
    }
    @Test void targetGapUsesTargetAndOpeningOrderIsUnambiguous() {
        var r=run(stop(),3,20,bar(1,100,110,95,105),bar(2,125,130,85,100));
        assertThat(r.exitReason()).isEqualTo(TARGET); assertThat(r.exitFillPrice()).isEqualByComparingTo("120");
    }
    @Test void bothTouchedStopFirstOnEntryAndLaterBars() {
        assertThat(run(stop(),3,20,bar(1,99,125,85,105)).exitReason()).isEqualTo(STOP);
        assertThat(run(stop(),3,20,bar(1,100,110,95,105),bar(2,105,125,85,110)).exitReason()).isEqualTo(STOP);
    }
    @Test void intradayLimitDoesNotClaimEarlierHighAsTarget() {
        assertThat(run(limit(),3,20,bar(1,110,125,99,105)).exitReason()).isEqualTo(DATA_END);
        assertThat(run(limit(),3,20,bar(1,110,125,99,121)).exitReason()).isEqualTo(TARGET);
    }
    @Test void stopEntryGapAboveTargetIsNotFavorableFill() {
        var r=run(stop(),3,20,bar(1,125,130,122,128));
        assertThat(r.entryFillPrice()).isEqualByComparingTo("125"); assertThat(r.realizedR()).isEqualByComparingTo("-.5");
    }
    @Test void costsHaveAdverseDirectionAndExactFeeMath() {
        var bars=List.of(bar(1,100,110,95,105),bar(2,110,125,100,120));
        var r=new TradeSimulator().simulate(stop(),bars,List.of(T.plusDays(1),T.plusDays(2)),
                config(3,20,new BacktestConfig.Costs(true,n(100),n(100),n(100))));
        assertThat(r.entryFillPrice()).isEqualByComparingTo("101"); assertThat(r.exitFillPrice()).isEqualByComparingTo("118.8");
        assertThat(r.grossPnlPerShare()).isEqualByComparingTo("20"); assertThat(r.feesPerShare()).isEqualByComparingTo("2.198");
        assertThat(r.netPnlPerShare()).isEqualByComparingTo("15.602"); assertThat(r.realizedR()).isEqualByComparingTo("1.5602");
    }
    @Test void cutoffCensorsOpenPositionAndPendingOrder() {
        assertThat(run(stop(),3,20,bar(1,100,110,95,105)).completed()).isFalse();
        assertThat(run(stop(),3,20,bar(1,95,99,91,95)).exitReason()).isEqualTo(DATA_END);
    }
    @Test void missingAndInvalidFutureBarDoNotInventFills() {
        var r=new TradeSimulator().simulate(stop(),List.of(bar(2,100,125,95,120)),List.of(T.plusDays(1),T.plusDays(2)),
                config(3,20,BacktestConfig.Costs.frictionlessResearch()));
        assertThat(r.exitReason()).isEqualTo(UNAVAILABLE);
        assertThat(run(stop(),3,20,bar(1,100,90,95,100)).exitReason()).isEqualTo(UNAVAILABLE);
    }
    @Test void zeroVolumeCannotFillAndCountsTowardExpiry() {
        var p=bar(1,100,125,95,120); p.setVolume(0L);
        assertThat(run(stop(),1,20,p).exitReason()).isEqualTo(ENTRY_EXPIRED);
    }
    @Test void duplicateOutcomeBarUnavailable() {
        var p=bar(1,100,125,95,120);
        assertThat(run(stop(),1,20,p,p).exitReason()).isEqualTo(UNAVAILABLE);
    }
    @Test void invalidPlanIsExplicit() {
        assertThat(run(TradePlan.builder().build(),3,20).exitReason()).isEqualTo(INVALID);
    }
    @Test void configValidationAndDefaults() {
        assertThat(BacktestConfig.defaults(T,T,BacktestConfig.Costs.frictionlessResearch()).maxHoldingSessions()).isEqualTo(20);
        assertThatThrownBy(() -> config(0,20,BacktestConfig.Costs.frictionlessResearch())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> config(3,21,BacktestConfig.Costs.frictionlessResearch())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BacktestConfig(T,T,199,3,20,BacktestConfig.Costs.frictionlessResearch())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BacktestConfig.Costs(false,n(1),n(0),n(0))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BacktestConfig.Costs(true,n(-1),n(0),n(0))).isInstanceOf(IllegalArgumentException.class);
    }
}
