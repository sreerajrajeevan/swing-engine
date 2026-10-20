package com.sree.swingengine.paper;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sree.swingengine.analysis.planning.TradePlan;
import com.sree.swingengine.analysis.sizing.*;
import org.junit.jupiter.api.Test;
import java.time.*;
import static com.sree.swingengine.paper.PaperTestFixtures.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PaperSignalTest {
    final LocalDate date=LocalDate.of(2026,9,25);

    @Test void productionVersionIsExplicitAndRejectedExperimentsCannotOpenJournal(){
        assertThat(StrategyVersion.production()).isEqualTo(StrategyVersion.BASELINE_V1);
        assertThat(StrategyVersion.BREAKOUT_V2_REJECTED.productionEligible()).isFalse();
        assertThat(StrategyVersion.BREAKOUT_V3_REJECTED.productionEligible()).isFalse();
        assertThatThrownBy(()->PaperJournal.open(StrategyVersion.BREAKOUT_V2_REJECTED,date)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->PaperJournal.open(StrategyVersion.BREAKOUT_V3_REJECTED,date)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void frozenSnapshotAndStrategyVersionSurviveOutcomeTransitions(){
        var signal=signal(date,TradePlan.EntryMethod.RESISTANCE_RETEST_LIMIT);var before=signal.frozenSnapshot();
        signal.transition(PaperSignalStatus.FILLED);signal.transition(PaperSignalStatus.STOPPED);
        assertThat(signal.frozenSnapshot()).isEqualTo(before);assertThat(signal.getStrategyVersion()).isEqualTo(StrategyVersion.BASELINE_V1);
        assertThatThrownBy(()->signal.transition(PaperSignalStatus.TARGET_HIT)).isInstanceOf(IllegalStateException.class);
    }
    @Test void sizingIsOptionalAndConfiguredProfileIsFrozenAtSignalCreation(){
        var journal=PaperJournal.open(StrategyVersion.BASELINE_V1,date);var sizer=new PositionSizer();
        var first=new AccountRiskProfile(n("100000"),n("1"),n("50"),null);
        var sizing=sizer.size(plan(date,TradePlan.EntryMethod.RESISTANCE_RETEST_LIMIT),first);
        var signal=PaperSignal.freeze(journal,StrategyVersion.BASELINE_V1,analysis(date,TradePlan.EntryMethod.RESISTANCE_RETEST_LIMIT),
                "[]","{}",sizing,Instant.EPOCH,true);var snapshot=signal.frozenSnapshot();
        var later=new AccountRiskProfile(n("999999"),n("2"),n("80"),null);sizer.size(plan(date,TradePlan.EntryMethod.RESISTANCE_RETEST_LIMIT),later);
        assertThat(signal.frozenSnapshot()).isEqualTo(snapshot);
        assertThat(signal.getSizingAccountCapital()).isEqualByComparingTo("100000");
        assertThat(signal.getSizingQuantity()).isEqualByComparingTo("100");
    }
    @Test void duplicateDailyCaptureReturnsExistingSnapshotWithoutOverwrite(){
        var journals=mock(PaperJournalRepository.class);var signals=mock(PaperSignalRepository.class);var trades=mock(PaperTradeRepository.class);
        var journal=PaperJournal.open(StrategyVersion.BASELINE_V1,date);var a=analysis(date,TradePlan.EntryMethod.RESISTANCE_RETEST_LIMIT);
        var frozen=signal(date,TradePlan.EntryMethod.RESISTANCE_RETEST_LIMIT);
        when(signals.findByStrategyVersionAndSymbolAndEvaluationDateAndSetupType(any(),any(),any(),any()))
                .thenReturn(java.util.Optional.empty(),java.util.Optional.of(frozen));
        when(signals.save(any())).thenAnswer(i->i.getArgument(0));
        var service=new PaperJournalService(journals,signals,trades,new PositionSizer(),new ObjectMapper(),Clock.fixed(Instant.EPOCH,ZoneOffset.UTC));
        assertThatThrownBy(()->service.capture(journal,a,null,true)).isInstanceOf(IllegalStateException.class).hasMessageContaining("risk sizing");
        assertThat(service.capture(journal,a,new AccountRiskProfile(n("200000"),n("2"),n("60"),null),true).created()).isTrue();
        assertThat(service.capture(journal,a,new AccountRiskProfile(n("200000"),n("2"),n("60"),null),true).created()).isFalse();
        verify(signals,times(1)).save(any());verify(trades,times(1)).save(any());
    }
    @Test void journalRejectsAnyBackdatedSessionButAllowsIdempotentSameSession(){
        var journal=PaperJournal.open(StrategyVersion.BASELINE_V1,date);journal.requireProspective(date);journal.markProcessed(date.plusDays(1));
        journal.requireProspective(date.plusDays(1));
        assertThatThrownBy(()->journal.requireProspective(date)).hasMessageContaining("backdated");
    }
}
