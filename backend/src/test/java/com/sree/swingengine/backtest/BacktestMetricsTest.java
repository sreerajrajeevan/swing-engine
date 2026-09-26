package com.sree.swingengine.backtest;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static com.sree.swingengine.backtest.TradeSimulatorTest.*;
import static com.sree.swingengine.backtest.BacktestTrade.ExitReason.*;

class BacktestMetricsTest {
    BacktestTrade trade(int day,double r,BacktestTrade.ExitReason reason) {
        return new BacktestTrade(stop(),T,n(100),n(100),T.plusDays(day),n(100+r*10),n(100+r*10),reason,
                day,n(r*10),n(0),n(r*10),n(10),n(r),"synthetic");
    }
    @Test void exactMetricsClassificationsAndStreaks() {
        var m=BacktestMetrics.calculate(List.of(trade(1,2,TARGET),trade(2,1,TARGET),trade(3,-1,STOP),trade(4,0,TIMEOUT)));
        assertThat(m.signals()).isEqualTo(4); assertThat(m.filledTrades()).isEqualTo(4);
        assertThat(m.wins()).isEqualTo(2); assertThat(m.losses()).isEqualTo(1); assertThat(m.breakeven()).isEqualTo(1);
        assertThat(m.winRate()).isEqualByComparingTo(".5"); assertThat(m.averageWinningR()).isEqualByComparingTo("1.5");
        assertThat(m.averageLosingR()).isEqualByComparingTo("-1"); assertThat(m.expectancyR()).isEqualByComparingTo(".5");
        assertThat(m.averageR()).isEqualByComparingTo(".5"); assertThat(m.medianR()).isEqualByComparingTo(".5");
        assertThat(m.profitFactor()).isEqualByComparingTo("3"); assertThat(m.targetHitRate()).isEqualByComparingTo(".5");
        assertThat(m.stopHitRate()).isEqualByComparingTo(".25"); assertThat(m.timeoutRate()).isEqualByComparingTo(".25");
        assertThat(m.averageHoldingSessions()).isEqualByComparingTo("2.5");
        assertThat(m.maxConsecutiveWins()).isEqualTo(2); assertThat(m.maxConsecutiveLosses()).isEqualTo(1);
    }
    @Test void zeroLossAndEmptyProfitFactorAreExplicit() {
        var win=BacktestMetrics.calculate(List.of(trade(1,2,TARGET)));
        assertThat(win.profitFactor()).isNull(); assertThat(win.profitFactorStatus()).isEqualTo(BacktestMetrics.ProfitFactorStatus.NO_LOSSES);
        var empty=BacktestMetrics.calculate(List.of());
        assertThat(empty.winRate()).isNull(); assertThat(empty.medianR()).isNull();
        assertThat(empty.profitFactorStatus()).isEqualTo(BacktestMetrics.ProfitFactorStatus.NO_COMPLETED_PNL);
        assertThat(BacktestMetrics.calculate(List.of(trade(1,-1,STOP))).profitFactor()).isEqualByComparingTo("0");
        assertThat(BacktestMetrics.calculate(List.of(trade(1,0,TIMEOUT))).profitFactorStatus()).isEqualTo(BacktestMetrics.ProfitFactorStatus.NO_COMPLETED_PNL);
    }
    @Test void excludesCensoredAndExpiredFromWinRateDenominator() {
        var sim=new TradeSimulatorTest();
        var expired=sim.run(stop(),1,20,bar(1,95,99,91,95));
        var censored=sim.run(stop(),3,20,bar(1,100,110,95,105));
        var m=BacktestMetrics.calculate(List.of(trade(1,2,TARGET),expired,censored));
        assertThat(m.signals()).isEqualTo(3); assertThat(m.filledTrades()).isEqualTo(2);
        assertThat(m.completedTrades()).isEqualTo(1); assertThat(m.expiredEntries()).isEqualTo(1);
        assertThat(m.censoredOrInvalid()).isEqualTo(1); assertThat(m.winRate()).isEqualByComparingTo("1");
    }
    @Test void oddMedianAndLossStreak() {
        var m=BacktestMetrics.calculate(List.of(trade(3,2,TARGET),trade(2,-2,STOP),trade(1,-1,STOP)));
        assertThat(m.medianR()).isEqualByComparingTo("-1"); assertThat(m.maxConsecutiveLosses()).isEqualTo(2);
    }
}
