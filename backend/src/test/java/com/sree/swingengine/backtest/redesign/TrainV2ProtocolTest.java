package com.sree.swingengine.backtest.redesign;

import com.sree.swingengine.analysis.planning.TradePlan;
import com.sree.swingengine.analysis.strategy.StrategyAnalysisResult.Setup;
import com.sree.swingengine.backtest.*;
import com.sree.swingengine.entity.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.math.BigDecimal;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class TrainV2ProtocolTest {
    @TempDir Path temp;
    @Test void splitIsFrozenChronologicalExhaustiveAndImmutable() {
        var d=TrainV2Protocol.window(TrainV2Protocol.Fold.DEVELOPMENT);
        var f1=TrainV2Protocol.window(TrainV2Protocol.Fold.FORWARD_1);
        var f2=TrainV2Protocol.window(TrainV2Protocol.Fold.FORWARD_2);
        assertThat(d.sessions()).hasSize(91);assertThat(f1.sessions()).hasSize(46);assertThat(f2.sessions()).hasSize(45);
        assertThat(d.start()).isEqualTo("2025-07-01");assertThat(d.end()).isEqualTo("2025-11-11");
        assertThat(f1.start()).isEqualTo("2025-11-12");assertThat(f1.end()).isEqualTo("2026-01-16");
        assertThat(f2.start()).isEqualTo("2026-01-19");assertThat(f2.end()).isEqualTo("2026-03-23");
        var dates=new HashSet<>(d.sessions());dates.addAll(f1.sessions());dates.addAll(f2.sessions());assertThat(dates).hasSize(182);
        assertThatThrownBy(()->d.sessions().clear()).isInstanceOf(UnsupportedOperationException.class);
    }
    @Test void forwardLocksRejectAbsentChangedAndFailedCandidateEvidence() {
        assertThatThrownBy(()->TrainV2Protocol.authorize(TrainV2Protocol.Fold.FORWARD_1,null,null)).hasMessageContaining("Freeze");
        assertThatThrownBy(()->TrainV2Protocol.authorize(TrainV2Protocol.Fold.FORWARD_1,"changed",null)).hasMessageContaining("Freeze");
        assertThatThrownBy(()->TrainV2Protocol.authorize(TrainV2Protocol.Fold.FORWARD_2,FrozenBreakoutV2.SPEC,null)).hasMessageContaining("locked");
        var evidence=TrainV2Protocol.evaluateForward1(FrozenBreakoutV2.SPEC,List.of(),List.of());
        assertThat(evidence.passed()).isFalse();assertThat(evidence.failures()).contains("fewer than 20 completed trades");
        assertThatThrownBy(()->TrainV2Protocol.authorize(TrainV2Protocol.Fold.FORWARD_2,FrozenBreakoutV2.SPEC,evidence)).hasMessageContaining("locked");
    }
    @Test void onlyMatchingSuccessfulForwardOneEvidenceUnlocksForwardTwo() {
        var baseline=trades(12);var candidate=trades(22);
        var evidence=TrainV2Protocol.evaluateForward1(FrozenBreakoutV2.SPEC,baseline,candidate);
        assertThat(evidence.passed()).isTrue();
        assertThat(TrainV2Protocol.authorize(TrainV2Protocol.Fold.FORWARD_2,FrozenBreakoutV2.SPEC,evidence).end()).isEqualTo("2026-03-23");
        assertThatThrownBy(()->TrainV2Protocol.authorize(TrainV2Protocol.Fold.FORWARD_2,"changed",evidence)).isInstanceOf(IllegalStateException.class);
        var futurePlan=TradePlan.builder().symbol("FUTURE").setup(Setup.BREAKOUT).evaluationDate(LocalDate.of(2026,3,24)).build();
        candidate.set(0,new BacktestTrade(futurePlan,null,null,null,null,null,null,BacktestTrade.ExitReason.DATA_END,
                0,null,null,null,null,null,"future"));
        assertThatThrownBy(()->TrainV2Protocol.evaluateForward1(FrozenBreakoutV2.SPEC,baseline,candidate)).hasMessageContaining("FORWARD-1");
    }
    @Test void forwardReservationCannotBeRepeated()throws Exception {
        var marker=temp.resolve("forward.claim");TrainV2Protocol.claimForwardRun(marker);
        assertThatThrownBy(()->TrainV2Protocol.claimForwardRun(marker)).isInstanceOf(FileAlreadyExistsException.class);
    }
    @Test void futureHistoryIsRefusedBeforeReplayIncludingIndicators() {
        var window=TrainV2Protocol.window(TrainV2Protocol.Fold.DEVELOPMENT);
        var p=DailyPrice.builder().tradingDate(window.end().plusDays(1)).build();
        var h=new BacktestEngine.History(Stock.builder().symbol("T").build(),List.of(p),List.of());
        assertThatThrownBy(()->TrainV2Protocol.requireBoundedHistory(window,h)).hasMessageContaining("locked");
        var h2=new BacktestEngine.History(h.stock(),List.of(),List.of(DailyIndicator.builder().tradingDate(LocalDate.of(2026,6,25)).build()));
        assertThatThrownBy(()->TrainV2Protocol.requireBoundedHistory(window,h2)).hasMessageContaining("locked");
    }
    List<BacktestTrade> trades(int wins) {
        var out=new ArrayList<BacktestTrade>();var date=TrainV2Protocol.window(TrainV2Protocol.Fold.FORWARD_1).start();
        for(int i=0;i<40;i++){
            var plan=TradePlan.builder().symbol("S"+i).setup(Setup.BREAKOUT).evaluationDate(date).build();
            out.add(new BacktestTrade(plan,date.plusDays(1),null,null,date.plusDays(2),null,null,
                    i<wins?BacktestTrade.ExitReason.TARGET:BacktestTrade.ExitReason.STOP,2,null,null,null,BigDecimal.ONE,
                    BigDecimal.valueOf(i<wins?2:-1),"synthetic"));
        }return out;
    }
}
