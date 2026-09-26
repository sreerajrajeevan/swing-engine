package com.sree.swingengine.backtest.validation;

import com.sree.swingengine.analysis.planning.TradePlan;
import com.sree.swingengine.analysis.strategy.StrategyAnalysisResult.Setup;
import com.sree.swingengine.backtest.*;
import com.sree.swingengine.backtest.diagnostics.*;
import com.sree.swingengine.entity.*;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import static com.sree.swingengine.backtest.validation.FrozenCandidate.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class FrozenCandidateTest {
    BigDecimal n(String s) { return new BigDecimal(s); }
    Features f(String risk,String atr,String close,String high) { return new Features(n(risk),n(atr),n(close),n(high)); }
    @Test void exactC1BoundaryIsInclusive() {
        assertThat(C1_BREAKOUT_STOP_MIN_1_25_ATR.accepts(Setup.BREAKOUT,f("1.25","1","100","99"))).isTrue();
        assertThat(C1_BREAKOUT_STOP_MIN_1_25_ATR.accepts(Setup.BREAKOUT,f("1.249999","1","100","99"))).isFalse();
    }
    @Test void exactC2BoundaryIsInclusive() {
        assertThat(C2_BREAKOUT_ATR_PERCENT_MIN_2.accepts(Setup.BREAKOUT,f("1","2","100","99"))).isTrue();
        assertThat(C2_BREAKOUT_ATR_PERCENT_MIN_2.accepts(Setup.BREAKOUT,f("1","1.999999","100","99"))).isFalse();
    }
    @Test void exactC3BoundaryIsExclusive() {
        assertThat(C3_BREAKOUT_EXTENSION_MAX_1_25_ATR.accepts(Setup.BREAKOUT,f("1","1","101.25","100"))).isFalse();
        assertThat(C3_BREAKOUT_EXTENSION_MAX_1_25_ATR.accepts(Setup.BREAKOUT,f("1","1","101.249999","100"))).isTrue();
    }
    @Test void exactC4BoundaryIsInclusive() {
        assertThat(C4_PULLBACK_STOP_MIN_2_75_ATR.accepts(Setup.PULLBACK,f("2.75","1","100","99"))).isTrue();
        assertThat(C4_PULLBACK_STOP_MIN_2_75_ATR.accepts(Setup.PULLBACK,f("2.749999","1","100","99"))).isFalse();
    }
    @Test void wrongSetupAndBaselineAreUnaffectedAndFiltersAreIndependent() {
        for(var c:List.of(C1_BREAKOUT_STOP_MIN_1_25_ATR,C2_BREAKOUT_ATR_PERCENT_MIN_2,C3_BREAKOUT_EXTENSION_MAX_1_25_ATR))
            assertThat(c.accepts(Setup.PULLBACK,null)).isTrue();
        assertThat(C4_PULLBACK_STOP_MIN_2_75_ATR.accepts(Setup.BREAKOUT,null)).isTrue();
        assertThat(BASELINE_V1.accepts(Setup.BREAKOUT,null)).isTrue();
        var features=f("3","2","100","96"); // passes C1,C2; fails C3
        assertThat(C1_BREAKOUT_STOP_MIN_1_25_ATR.accepts(Setup.BREAKOUT,features)).isTrue();
        assertThat(C2_BREAKOUT_ATR_PERCENT_MIN_2.accepts(Setup.BREAKOUT,features)).isTrue();
        assertThat(C3_BREAKOUT_EXTENSION_MAX_1_25_ATR.accepts(Setup.BREAKOUT,features)).isFalse();
    }
    BacktestEngine.History history() {
        var prices=new ArrayList<DailyPrice>(); var indicators=new ArrayList<DailyIndicator>();
        for(int i=20;i>=0;i--) prices.add(DailyPrice.builder().tradingDate(CandidateValidation.START.minusDays(i)).high(n("100")).close(n(i==0?"102.5":"100")).build());
        indicators.add(DailyIndicator.builder().tradingDate(CandidateValidation.START).atr14(n("2")).build());
        return new BacktestEngine.History(Stock.builder().symbol("TEST").build(),prices,indicators);
    }
    TradePlan plan() { return TradePlan.builder().symbol("TEST").evaluationDate(CandidateValidation.START)
            .setup(Setup.BREAKOUT).riskPerShare(n("2.5")).entryPrice(n("100.2")).build(); }
    @Test void extractionUsesFrozenCloseExtensionAndCannotSeeFuture() {
        var h=history(); var plan=plan(); var first=FrozenCandidate.features(plan,h);
        assertThat(C3_BREAKOUT_EXTENSION_MAX_1_25_ATR.accepts(Setup.BREAKOUT,first)).isFalse();
        h.prices().add(DailyPrice.builder().tradingDate(CandidateValidation.START.plusDays(1)).high(n("999")).close(n("999")).build());
        h.indicators().add(DailyIndicator.builder().tradingDate(CandidateValidation.START.plusDays(1)).atr14(n("999")).build());
        assertThat(FrozenCandidate.features(plan,h)).isEqualTo(first);
    }
    @Test void onlyValidationDatesAndFixedCostsAreAvailable() {
        assertThat(CandidateValidation.sessions()).hasSize(61).allMatch(d->!d.isBefore(CandidateValidation.START)&&!d.isAfter(CandidateValidation.END));
        assertThatThrownBy(()->CandidateValidation.requireValidationDate(CandidateValidation.START.minusDays(1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->CandidateValidation.requireValidationDate(CandidateValidation.END.plusDays(1))).isInstanceOf(IllegalArgumentException.class);
        assertThat(CandidateValidation.config().costs().entrySlippageBps()).isEqualByComparingTo("5");
        assertThat(CandidateValidation.config().costs().exitSlippageBps()).isEqualByComparingTo("5");
        assertThat(CandidateValidation.config().costs().feeBpsPerSide()).isEqualByComparingTo("10");
        assertThatThrownBy(()->HoldoutGuard.locked().requireDetailedAccess(DiagnosticSplit.Name.HOLDOUT)).hasMessageContaining("locked");
    }
    @Test void refusesHoldoutBeforeEngineRuns() {
        var h=history(); h.prices().add(DailyPrice.builder().tradingDate(CandidateValidation.END.plusDays(1)).build());
        var engine=mock(BacktestEngine.class);
        assertThatThrownBy(()->CandidateValidation.run(engine,h)).hasMessageContaining("HOLDOUT");
        verifyNoInteractions(engine);
        h.prices().removeLast();h.indicators().add(DailyIndicator.builder().tradingDate(CandidateValidation.END.plusDays(1)).build());
        assertThatThrownBy(()->CandidateValidation.run(engine,h)).hasMessageContaining("HOLDOUT");
        verifyNoInteractions(engine);
    }
    @Test void independentReplayKeepsBaselineUnmodifiedAndIsDeterministicIncludingUnfilledSignals() {
        var trade=new BacktestTrade(plan(),null,null,null,null,null,null,BacktestTrade.ExitReason.DATA_END,0,null,null,null,n("2.5"),null,"censored");
        var engine=mock(BacktestEngine.class); var h=history();
        var baseline=new BacktestResult(CandidateValidation.config(),1,61,List.of(),List.of(trade),BacktestMetrics.calculate(List.of(trade)),Map.of(),Map.of());
        when(engine.run(List.of(h),CandidateValidation.sessions(),CandidateValidation.config())).thenReturn(baseline);
        var first=CandidateValidation.run(engine,h);
        assertThat(first.get(BASELINE_V1)).containsExactly(trade);
        assertThat(first.get(C1_BREAKOUT_STOP_MIN_1_25_ATR)).containsExactly(trade);
        assertThat(first.get(C2_BREAKOUT_ATR_PERCENT_MIN_2)).isEmpty();
        assertThat(first.get(C3_BREAKOUT_EXTENSION_MAX_1_25_ATR)).isEmpty();
        assertThat(first.get(C4_PULLBACK_STOP_MIN_2_75_ATR)).containsExactly(trade);
        assertThat(CandidateValidation.run(engine,h)).isEqualTo(first);
        assertThat(baseline.trades()).containsExactly(trade);
        assertThat(trade.plan().getEntryPrice()).isEqualByComparingTo("100.2");
    }
}
