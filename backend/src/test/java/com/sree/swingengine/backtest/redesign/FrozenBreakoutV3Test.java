package com.sree.swingengine.backtest.redesign;

import com.sree.swingengine.analysis.planning.TradePlan;
import com.sree.swingengine.backtest.*;
import com.sree.swingengine.entity.*;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import static com.sree.swingengine.analysis.strategy.StrategyAnalysisResult.Setup.BREAKOUT;
import static org.assertj.core.api.Assertions.*;

class FrozenBreakoutV3Test {
    final LocalDate signal=LocalDate.of(2025,10,1);
    BigDecimal n(String x){return new BigDecimal(x);}
    DailyPrice bar(LocalDate d,String o,String h,String l,String c){return DailyPrice.builder().tradingDate(d)
            .open(n(o)).high(n(h)).low(n(l)).close(n(c)).volume(1000L).build();}
    DailyIndicator indicator(LocalDate d){return DailyIndicator.builder().tradingDate(d).atr14(n("2")).build();}
    TradePlan baseline(){return TradePlan.builder().symbol("TEST").evaluationDate(signal).tradingDate(signal).setup(BREAKOUT)
            .setupScore(80).status(TradePlan.Status.ACTIONABLE).entryMethod(TradePlan.EntryMethod.RESISTANCE_RETEST_LIMIT)
            .entryPrice(n("100.2")).stopLoss(n("98")).target1(n("104.6")).riskPerShare(n("2.2"))
            .calculationBreakdown(Map.of("Prior 20-session resistance",n("100"))).build();}
    BacktestTrade baselineTrade(){return new BacktestTrade(baseline(),null,null,null,null,null,null,
            BacktestTrade.ExitReason.ENTRY_EXPIRED,0,null,null,null,n("2.2"),null,"baseline identity only");}
    BacktestEngine.History history(boolean twoEpisodes,String confirmationClose,String entryOpen){
        var prices=new ArrayList<DailyPrice>();var indicators=new ArrayList<DailyIndicator>();
        for(int i=250;i>=1;i--){var d=signal.minusDays(i);String high="99";
            if(i==18||(twoEpisodes&&i==10))high="100";
            prices.add(bar(d,"98",""+high,"97","98"));indicators.add(indicator(d));}
        prices.add(bar(signal,"100","103","99","102"));indicators.add(indicator(signal));
        prices.add(bar(signal.plusDays(1),"101","103","99",confirmationClose));
        prices.add(bar(signal.plusDays(2),entryOpen,"107","99","104"));
        prices.add(bar(signal.plusDays(3),"104","108","103","107"));
        return new BacktestEngine.History(Stock.builder().symbol("TEST").active(true).build(),prices,indicators);
    }
    List<LocalDate> sessions(){return List.of(signal,signal.plusDays(1),signal.plusDays(2),signal.plusDays(3));}
    BacktestConfig config(){return BacktestConfig.defaults(signal,signal.plusDays(3),
            new BacktestConfig.Costs(true,n("5"),n("5"),n("10")));}

    @Test void structuralResistanceRequiresTwoSeparatedEpisodesAndFiveSessionBase(){
        assertThat(FrozenBreakoutV3.candidate(baseline(),history(true,"101","102"))).isPresent();
        assertThat(FrozenBreakoutV3.candidate(baseline(),history(false,"101","102"))).isEmpty();
        var h=history(true,"101","102");h.prices().get(h.prices().size()-6).setLow(n("90"));
        assertThat(FrozenBreakoutV3.candidate(baseline(),h)).isEmpty();
    }

    @Test void futureBarsCannotChangeSignalStructure(){
        var h=history(true,"101","102");var first=FrozenBreakoutV3.candidate(baseline(),h).orElseThrow().structure();
        h.prices().getLast().setHigh(n("999"));h.prices().getLast().setLow(n("1"));
        assertThat(FrozenBreakoutV3.candidate(baseline(),h).orElseThrow().structure()).isEqualTo(first);
    }

    @Test void confirmationIsNextCompletedCloseAndEntryIsFollowingActualOpen(){
        var run=FrozenBreakoutV3.run(history(true,"101","102"),sessions(),config(),List.of(baselineTrade()));
        assertThat(run.signals()).hasSize(1);assertThat(run.confirmations()).isEqualTo(1);
        assertThat(run.trades()).hasSize(1);var t=run.trades().getFirst();
        assertThat(t.entryDate()).isEqualTo(signal.plusDays(2));assertThat(t.rawEntryPrice()).isEqualByComparingTo("102");
        assertThat(t.entryFillPrice()).isEqualByComparingTo("102.0510");
    }

    @Test void failedCloseConfirmationAndFailedOvernightHoldNeverFill(){
        var failedClose=FrozenBreakoutV3.run(history(true,"99.9","102"),sessions(),config(),List.of(baselineTrade()));
        assertThat(failedClose.confirmationRejected()).isEqualTo(1);assertThat(failedClose.trades()).isEmpty();
        var failedOpen=FrozenBreakoutV3.run(history(true,"101","99.9"),sessions(),config(),List.of(baselineTrade()));
        assertThat(failedOpen.confirmations()).isEqualTo(1);assertThat(failedOpen.entryRejected()).isEqualTo(1);
    }

    @Test void higherGapUsesActualOpenWithoutFavorableCapAndAdverseFirstExit(){
        var h=history(true,"103","104");h.prices().get(h.prices().size()-2).setLow(n("98"));
        var run=FrozenBreakoutV3.run(h,sessions(),config(),List.of(baselineTrade()));var t=run.trades().getFirst();
        assertThat(t.rawEntryPrice()).isEqualByComparingTo("104");assertThat(t.entryFillPrice()).isGreaterThan(t.rawEntryPrice());
        assertThat(t.exitReason()).isEqualTo(BacktestTrade.ExitReason.STOP);
    }

    @Test void ambiguousEntryDayStopAndTargetUsesAdverseFirstConvention(){
        var h=history(true,"101","102");var entry=h.prices().get(h.prices().size()-2);
        entry.setHigh(n("120"));entry.setLow(n("97"));entry.setClose(n("104"));
        var trade=FrozenBreakoutV3.run(h,sessions(),config(),List.of(baselineTrade())).trades().getFirst();
        assertThat(entry.getLow()).isLessThanOrEqualTo(trade.plan().getStopLoss());
        assertThat(entry.getHigh()).isGreaterThanOrEqualTo(trade.plan().getTarget1());
        assertThat(trade.exitReason()).isEqualTo(BacktestTrade.ExitReason.STOP);
    }

    @Test void missingPostSignalSessionExpiresWithoutInventingConfirmationOrFill(){
        var h=history(true,"101","102");var run=FrozenBreakoutV3.run(h,List.of(signal),config(),List.of(baselineTrade()));
        assertThat(run.foldEndExpired()).isEqualTo(1);assertThat(run.confirmations()).isZero();assertThat(run.trades()).isEmpty();
    }

    @Test void runIsDeterministicAndSpecIsImmutableConstant(){
        var h=history(true,"101","102");var baseline=baseline();
        assertThat(FrozenBreakoutV3.run(h,sessions(),config(),List.of(baselineTrade())))
                .isEqualTo(FrozenBreakoutV3.run(h,sessions(),config(),List.of(baselineTrade())));
        FrozenBreakoutV3.candidate(baseline,h);
        assertThat(baseline.getEntryMethod()).isEqualTo(TradePlan.EntryMethod.RESISTANCE_RETEST_LIMIT);
        assertThat(baseline.getEntryPrice()).isEqualByComparingTo("100.2");
        assertThat(FrozenBreakoutV3.SPEC).isEqualTo("BREAKOUT_V3_STRUCTURAL_BASE_20D_5D_3ATR_2_TOUCH_EPISODES_T1_CLOSE_HOLD_T2_OPEN");
    }
}
