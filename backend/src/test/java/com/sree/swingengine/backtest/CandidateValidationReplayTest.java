package com.sree.swingengine.backtest;

import com.sree.swingengine.backtest.validation.*;
import org.junit.jupiter.api.Test;
import java.time.temporal.ChronoUnit;
import static org.assertj.core.api.Assertions.*;

class CandidateValidationReplayTest {
    @Test void realProductionPipelineAndCensoredReplayAreDeterministicWithoutMutatingBaseline() {
        var fixture=new BacktestEngineTest();
        var history=fixture.history();
        long shift=ChronoUnit.DAYS.between(history.prices().getLast().getTradingDate(),CandidateValidation.START);
        history.prices().forEach(p->p.setTradingDate(p.getTradingDate().plusDays(shift)));
        history.indicators().forEach(i->i.setTradingDate(i.getTradingDate().plusDays(shift)));
        var baseline=fixture.engine.run(java.util.List.of(history),CandidateValidation.sessions(),CandidateValidation.config());
        assertThat(baseline.trades()).hasSize(1);
        var first=CandidateValidation.run(fixture.engine,history);
        var second=CandidateValidation.run(fixture.engine,history);
        assertThat(first).usingRecursiveComparison().isEqualTo(second);
        assertThat(first.get(FrozenCandidate.BASELINE_V1)).usingRecursiveComparison().isEqualTo(baseline.trades());
        assertThat(first.values()).allSatisfy(trades->assertThat(trades).allSatisfy(t->{
            assertThat(t.plan().getEvaluationDate()).isBetween(CandidateValidation.START,CandidateValidation.END);
            if(t.exitDate()!=null) assertThat(t.exitDate()).isBeforeOrEqualTo(CandidateValidation.END);
        }));
    }
}
