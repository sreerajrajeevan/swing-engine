package com.sree.swingengine.backtest;

import com.sree.swingengine.backtest.redesign.*;
import org.junit.jupiter.api.Test;
import java.time.temporal.ChronoUnit;
import java.util.List;
import static org.assertj.core.api.Assertions.*;

class TrainV2ReplayTest {
    @Test void frozenCandidateIsDeterministicAndNeverMutatesRealBaselinePlans(){
        var fixture=new BacktestEngineTest();var history=fixture.history();var window=TrainV2Protocol.window(TrainV2Protocol.Fold.DEVELOPMENT);
        long shift=ChronoUnit.DAYS.between(history.prices().getLast().getTradingDate(),window.start());
        history.prices().forEach(p->p.setTradingDate(p.getTradingDate().plusDays(shift)));
        history.indicators().forEach(i->{
            i.setTradingDate(i.getTradingDate().plusDays(shift));
            i.setPlusDi(java.math.BigDecimal.valueOf(30));i.setMinusDi(java.math.BigDecimal.valueOf(10));
        });
        TrainV2Protocol.requireBoundedHistory(window,history);
        var baseline=fixture.engine.run(List.of(history),window.sessions(),window.config());
        assertThat(baseline.trades()).hasSize(1);
        var selected=baseline.trades().stream().filter(t->FrozenBreakoutV2.accepts(t.plan().getSetup(),StructuralFeatures.extract(t.plan(),history))).toList();
        assertThat(selected).hasSize(1);
        var again=fixture.engine.run(List.of(history),window.sessions(),window.config());
        assertThat(again).usingRecursiveComparison().isEqualTo(baseline);
        assertThat(baseline.trades().getFirst().plan().getEntryPrice()).isEqualByComparingTo("100.2");
    }
}
