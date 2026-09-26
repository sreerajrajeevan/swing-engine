package com.sree.swingengine.paper;

import com.sree.swingengine.analysis.planning.TradePlan;
import com.sree.swingengine.backtest.*;
import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import java.util.*;
import static com.sree.swingengine.paper.PaperTestFixtures.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PaperPerformanceServiceTest {
    @Test void deterministicMetricsStaySeparatedByVersionAndSetup(){
        var date=LocalDate.of(2026,9,18);var first=signal(date,TradePlan.EntryMethod.RESISTANCE_RETEST_LIMIT);
        var second=signal(date.plusDays(1),TradePlan.EntryMethod.RESISTANCE_RETEST_LIMIT);
        var win=PaperTrade.pending(first,n("5"),n("5"),n("10"),3,20);var loss=PaperTrade.pending(second,n("5"),n("5"),n("10"),3,20);
        first.transition(PaperSignalStatus.FILLED);first.transition(PaperSignalStatus.TARGET_HIT);
        second.transition(PaperSignalStatus.FILLED);second.transition(PaperSignalStatus.STOPPED);
        win.apply(result(first,date.plusDays(1),date.plusDays(2),BacktestTrade.ExitReason.TARGET,"2"),new PaperTrade.Excursion(n("2"),n("0.2"),date.plusDays(2),false));
        loss.apply(result(second,date.plusDays(2),date.plusDays(3),BacktestTrade.ExitReason.STOP,"-1"),new PaperTrade.Excursion(n("0.2"),n("1"),null,false));
        var signalRepo=mock(PaperSignalRepository.class);var tradeRepo=mock(PaperTradeRepository.class);
        when(signalRepo.findAll()).thenReturn(List.of(second,first));when(tradeRepo.findAll()).thenReturn(List.of(loss,win));
        var service=new PaperPerformanceService(signalRepo,tradeRepo);var one=service.report();var two=service.report();
        assertThat(two).isEqualTo(one);assertThat(one.rows()).hasSize(1);var row=one.rows().getFirst();
        assertThat(row.strategyVersion()).isEqualTo(StrategyVersion.BASELINE_V1);assertThat(row.signals()).isEqualTo(2);
        assertThat(row.completedTrades()).isEqualTo(2);assertThat(row.winRate()).isEqualByComparingTo("0.5");
        assertThat(row.expectancyR()).isEqualByComparingTo("0.5");assertThat(row.profitFactor()).isEqualByComparingTo("2");
        assertThat(row.sampleStatus()).isEqualTo(PaperPerformanceReport.SampleStatus.INSUFFICIENT_SAMPLE);
    }
    BacktestTrade result(PaperSignal s,LocalDate entry,LocalDate exit,BacktestTrade.ExitReason reason,String r){
        var p=plan(s.getEvaluationDate(),TradePlan.EntryMethod.RESISTANCE_RETEST_LIMIT);var value=n(r);
        return new BacktestTrade(p,entry,n("100"),n("100.05"),exit,reason==BacktestTrade.ExitReason.TARGET?n("120"):n("90"),
                reason==BacktestTrade.ExitReason.TARGET?n("119.94"):n("89.955"),reason,2,n(r).multiply(n("10")),n("0.2"),
                value.multiply(n("10")),n("10"),value,"test");
    }
}
