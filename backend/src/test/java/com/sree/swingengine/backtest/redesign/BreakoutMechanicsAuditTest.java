package com.sree.swingengine.backtest.redesign;

import com.sree.swingengine.analysis.planning.TradePlan;
import com.sree.swingengine.analysis.strategy.StrategyAnalysisResult.Setup;
import com.sree.swingengine.backtest.*;
import com.sree.swingengine.backtest.diagnostics.DiagnosticTrade;
import com.sree.swingengine.entity.*;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static org.assertj.core.api.Assertions.*;

class BreakoutMechanicsAuditTest {
    final LocalDate signal=LocalDate.of(2025,7,1),entry=signal.plusDays(1);
    BigDecimal n(double value){return BigDecimal.valueOf(value);}
    DailyPrice bar(LocalDate date,double open,double high,double low,double close){return DailyPrice.builder()
            .tradingDate(date).open(n(open)).high(n(high)).low(n(low)).close(n(close)).volume(1000L).build();}
    DailyIndicator indicator(){return DailyIndicator.builder().tradingDate(signal).atr14(n(2)).build();}
    TradePlan plan(){return TradePlan.builder().symbol("TEST").setup(Setup.BREAKOUT).evaluationDate(signal)
            .entryPrice(n(100.2)).stopLoss(n(98)).riskPerShare(n(2.2)).target1(n(104.6)).build();}
    BacktestEngine.History history(DailyPrice entryBar){
        var prices=new ArrayList<DailyPrice>();
        for(int i=60;i>0;i--)prices.add(bar(signal.minusDays(i),98,100,96,98));
        prices.add(bar(signal,100,104,99,103));prices.add(entryBar);
        prices.add(bar(signal.plusDays(2),100,102,99,101));prices.add(bar(signal.plusDays(3),101,103,100,102));
        return new BacktestEngine.History(Stock.builder().symbol("TEST").build(),prices,List.of(indicator()));
    }
    List<LocalDate> sessions(){return List.of(signal,entry,signal.plusDays(2),signal.plusDays(3));}
    BacktestTrade stopped(TradePlan plan,double rawEntry){return new BacktestTrade(plan,entry,n(rawEntry),n(rawEntry),entry,n(98),n(98),
            BacktestTrade.ExitReason.STOP,1,null,null,null,n(2.2),n(-1),"test");}
    DiagnosticTrade diagnosed(double mfe){return new DiagnosticTrade(null,null,
            new DiagnosticTrade.OutcomeFeatures(mfe,1,mfe>=.5,mfe>=1,mfe>=1.5,1,1));}

    @Test void signalStructureUsesOnlySignalPrefixAndFutureMutationCannotChangeIt(){
        var h=history(bar(entry,101,105,99,100.5));var t=stopped(plan(),100.2);
        var first=BreakoutMechanicsAudit.extract(t,h,sessions(),diagnosed(.2));
        assertThat(first.signal().resistance()).isEqualTo(100);
        assertThat(first.signal().resistanceTouches()).isEqualTo(20);
        assertThat(first.signal().resistanceTouchEpisodes()).isEqualTo(1);
        assertThat(first.signal().baseDuration()).isEqualTo(20);
        h.prices().getLast().setHigh(n(999));h.prices().getLast().setLow(n(1));
        var second=BreakoutMechanicsAudit.extract(t,h,sessions(),diagnosed(.2));
        assertThat(second.signal()).isEqualTo(first.signal());
        assertThat(second.outcome()).isNotEqualTo(first.outcome());
    }

    @Test void openingFillBelowResistanceIsClassifiedDeterministically(){
        var h=history(bar(entry,99,101,97,99.5));var t=stopped(plan(),99);
        var first=BreakoutMechanicsAudit.extract(t,h,sessions(),diagnosed(0));
        assertThat(first.outcome().entryAtOpen()).isTrue();
        assertThat(first.outcome().entryBelowOrAtResistance()).isTrue();
        assertThat(first.outcome().failureType()).isEqualTo(BreakoutMechanicsAudit.FailureType.STRUCTURE_FAILED_AT_FILL);
        assertThat(BreakoutMechanicsAudit.extract(t,h,sessions(),diagnosed(0))).isEqualTo(first);
    }

    @Test void gapAndFadeRequiresOpenAboveResistanceAndCloseBelowIt(){
        var h=history(bar(entry,100.1,102,97,99));var t=stopped(plan(),100.1);
        var audit=BreakoutMechanicsAudit.extract(t,h,sessions(),diagnosed(0));
        assertThat(audit.outcome().gapAndFade()).isTrue();
        assertThat(audit.outcome().failureType()).isEqualTo(BreakoutMechanicsAudit.FailureType.GAP_AND_FADE);
        assertThat(audit.outcome().closedBelowResistanceFirstThree()).isTrue();
    }

    @Test void intradayRetestAndOutcomeOrderingAreMarkedUnknownRatherThanGuessed(){
        var h=history(bar(entry,101,106,97,100.5));var t=stopped(plan(),100.2);
        var audit=BreakoutMechanicsAudit.extract(t,h,sessions(),diagnosed(0));
        assertThat(audit.ambiguity().intradayLimitFill()).isTrue();
        assertThat(audit.ambiguity().entryAndStopSameBar()).isTrue();
        assertThat(audit.ambiguity().entryAndTargetSameBar()).isTrue();
        assertThat(audit.ambiguity().entryHalfRAndStopSameBar()).isTrue();
        assertThat(audit.ambiguity().retestAndContinuationSameBar()).isTrue();
        assertThat(audit.ambiguity().entryBarMfeOrderingUnknown()).isTrue();
        assertThat(audit.ambiguity().stopTargetOrderUnknown()).isTrue();
        assertThat(audit.ambiguity().signalCrossAndRetestSameBar()).isTrue();
    }

    @Test void favorableThenReversalUsesSeparatedOutcomeRecordOnly(){
        var h=history(bar(entry,100.1,103,100,101));var t=stopped(plan(),100.1);
        var audit=BreakoutMechanicsAudit.extract(t,h,sessions(),diagnosed(.75));
        assertThat(audit.outcome().failureType()).isEqualTo(BreakoutMechanicsAudit.FailureType.FAVORABLE_THEN_REVERSAL);
        assertThat(audit.signal().plannedEntry()).isEqualTo(100.2);
    }

    @Test void eventSequenceContainsTMinusFiveThroughTAndTPlusThree(){
        var audit=BreakoutMechanicsAudit.extract(stopped(plan(),100.2),history(bar(entry,101,103,99,101)),sessions(),diagnosed(.1));
        assertThat(audit.outcome().signalWindow()).extracting(BreakoutMechanicsAudit.BarEvent::sessionOffset)
                .containsExactly(-5,-4,-3,-2,-1,0);
        assertThat(audit.outcome().firstThreeAfterSignal()).extracting(BreakoutMechanicsAudit.BarEvent::sessionOffset)
                .containsExactly(1,2,3);
        assertThat(audit.outcome().exitBar().sessionOffset()).isEqualTo(1);
    }

    @Test void developmentBoundaryRejectsEveryLaterPartitionBeforeAudit(){
        var window=TrainV2Protocol.window(TrainV2Protocol.Fold.DEVELOPMENT);
        var h=history(bar(entry,101,103,99,101));
        h.prices().add(bar(window.end().plusDays(1),1,2,.5,1));
        assertThatThrownBy(()->TrainV2Protocol.requireBoundedHistory(window,h)).hasMessageContaining("future folds remain locked");
    }
}
