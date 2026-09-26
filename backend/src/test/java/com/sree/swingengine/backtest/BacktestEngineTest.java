package com.sree.swingengine.backtest;

import com.sree.swingengine.analysis.*;
import com.sree.swingengine.analysis.momentum.MomentumAnalyzer;
import com.sree.swingengine.analysis.overall.OverallScoreCalculator;
import com.sree.swingengine.analysis.planning.TradePlanner;
import com.sree.swingengine.analysis.risk.RiskAnalyzer;
import com.sree.swingengine.analysis.strategy.*;
import com.sree.swingengine.analysis.trend.TrendAnalyzer;
import com.sree.swingengine.analysis.volume.VolumeAnalyzer;
import com.sree.swingengine.entity.*;
import com.sree.swingengine.repository.*;
import com.sree.swingengine.market.enums.TrendDirection;
import com.sree.swingengine.market.calendar.NseTradingCalendar;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.sree.swingengine.backtest.TradeSimulatorTest.*;

class BacktestEngineTest {
    final DailyPriceRepository pr=mock(DailyPriceRepository.class);
    final DailyIndicatorRepository ir=mock(DailyIndicatorRepository.class);
    final AnalysisService pipeline=new AnalysisService(mock(StockRepository.class),mock(AnalysisContextFactory.class),
            new TrendAnalyzer(),new MomentumAnalyzer(),new VolumeAnalyzer(),new RiskAnalyzer(),
            new OverallScoreCalculator(),new StrategyAnalyzer(),new TradePlanner());
    final HistoricalContextBuilder builder=spy(new HistoricalContextBuilder());
    final BacktestEngine engine=new BacktestEngine(builder,pipeline,new TradeSimulator(),pr,ir);
    BacktestEngine.History history() {
        var prices=new ArrayList<DailyPrice>(); var indicators=new ArrayList<DailyIndicator>();
        for(int k=0;k<250;k++) {
            int day=k-249;
            prices.add(bar(day,99,100,98,99));
            indicators.add(DailyIndicator.builder().tradingDate(T.plusDays(day)).ema20(n(95+k*.008))
                    .ema50(n(94+k*.006)).ema200(n(90)).adx(n(30)).atr14(n(2)).rsi14(n(60))
                    .macd(n(2)).macdSignal(n(1)).macdHistogram(n(1)).stochasticK(n(60)).stochasticD(n(50))
                    .mfi(n(60)).obv(n(k*1000)).relativeVolume(n(1.5)).volumeSma20(n(1000))
                    .supertrendDirection(TrendDirection.BUY).build());
        }
        prices.set(249,bar(0,100,101.2,99.5,101));
        return new BacktestEngine.History(Stock.builder().symbol("TEST").active(true).build(),prices,indicators);
    }
    BacktestResult run(BacktestEngine.History h) {
        return engine.run(List.of(h),List.of(T),BacktestConfig.defaults(T,T,BacktestConfig.Costs.frictionlessResearch()));
    }
    @Test void realPipelineProducesCausalActionablePlanAndFutureMutationCannotChangeIt() {
        var h=history(); var expected=run(h);
        assertThat(expected.trades()).hasSize(1);
        assertThat(expected.trades().getFirst().plan().getEntryPrice()).isEqualByComparingTo("100.2");
        h.prices().add(bar(1,500,900,400,800));
        h.indicators().add(DailyIndicator.builder().tradingDate(T.plusDays(1)).ema200(n(9999)).build());
        var actual=run(h);
        assertThat(actual.trades()).isEqualTo(expected.trades());
        assertThat(actual.evaluations().getFirst().analysis()).usingRecursiveComparison().isEqualTo(expected.evaluations().getFirst().analysis());
        h.prices().getLast().setHigh(n(-99)); h.indicators().getLast().setAtr14(n(-99));
        assertThat(run(h).trades()).isEqualTo(expected.trades());
        var c=builder.build(h.stock(),h.prices(),h.indicators(),T,250);
        assertThat(c.getPriceHistory()).allMatch(p -> !p.getTradingDate().isAfter(T));
        assertThat(c.getIndicatorHistory()).allMatch(i -> !i.getTradingDate().isAfter(T));
        assertThat(c.getCurrentPrice().getTradingDate()).isEqualTo(T);
    }
    @Test void riskQuarantineIsPreserved() {
        var h=history(); h.prices().set(249,bar(0,50,101.2,49,101));
        var r=run(h); assertThat(r.trades()).isEmpty(); assertThat(r.exclusions()).containsEntry("RISK_UNAVAILABLE",1L);
    }
    @Test void warmupNeverZeroFillsMissingInputs() {
        var h=history(); h.indicators().getLast().setEma200(null);
        assertThat(run(h).exclusions()).containsEntry("HISTORY_UNAVAILABLE",1L);
        h=history(); h.prices().removeFirst();
        assertThat(run(h).trades()).isEmpty();
    }
    @Test void staleMissingDuplicateInvalidHistoryIsExcluded() {
        var h=history(); h.indicators().removeLast(); assertThat(run(h).trades()).isEmpty();
        h=history(); h.prices().add(h.prices().getFirst()); assertThat(run(h).trades()).isEmpty();
        h=history(); h.prices().getFirst().setHigh(n(1)); assertThat(run(h).trades()).isEmpty();
        h=history(); h.prices().removeLast(); assertThat(run(h).trades()).isEmpty();
    }
    @Test void invalidIndicatorAndUndatedHistoryAreExplicit() {
        var h=history(); h.indicators().getLast().setRsi14(n(101));
        assertThat(run(h).evaluations().getFirst().reason()).contains("RSI14");
        h=history(); h.prices().add(DailyPrice.builder().build());
        assertThat(run(h).evaluations().getFirst().reason()).contains("Undated");
    }
    @Test void inactiveStockRemainsIneligible() {
        var h=history(); h.stock().setActive(false);
        assertThat(run(h).exclusions()).containsEntry("NO_ACTIONABLE_PLAN",1L);
    }
    @Test void repeatedRunsAreDeterministic() {
        var h=history(); assertThat(run(h)).usingRecursiveComparison().isEqualTo(run(h));
    }
    @Test void loadsRepositoriesOnlyOncePerStock() {
        var h=history(); when(pr.findByStockOrderByTradingDateAsc(h.stock())).thenReturn(h.prices());
        when(ir.findByStockOrderByTradingDateAsc(h.stock())).thenReturn(h.indicators());
        var r=engine.runStored(List.of(h.stock()),List.of(T.minusDays(1),T),
                BacktestConfig.defaults(T.minusDays(1),T,BacktestConfig.Costs.frictionlessResearch()));
        assertThat(r.evaluationDates()).isEqualTo(2);
        verify(pr,times(1)).findByStockOrderByTradingDateAsc(h.stock());
        verify(ir,times(1)).findByStockOrderByTradingDateAsc(h.stock()); verifyNoMoreInteractions(pr,ir);
    }
    @Test void setupMetricsAreSeparate() {
        var h=history(); var r=run(h);
        assertThat(r.bySetup().get(StrategyAnalysisResult.Setup.BREAKOUT).signals()).isEqualTo(1);
        assertThat(r.bySetup().get(StrategyAnalysisResult.Setup.PULLBACK).signals()).isZero();
    }
    @Test void realPullbackAndBreakoutAppearInSeparateGroups() {
        var breakout=history();
        var pullback=history(); pullback.stock().setSymbol("PULL");
        for(int k=0;k<250;k++) pullback.indicators().get(k).setEma20(n(99.5+k*.001));
        pullback.prices().set(245,bar(-4,99.5,102,99,100));
        pullback.prices().set(248,bar(-1,99.5,100,99,99.5));
        pullback.prices().set(249,bar(0,100,102.5,99.5,102.3));
        pullback.indicators().getLast().setRelativeVolume(n(1));
        var r=engine.run(List.of(breakout,pullback),List.of(T),
                BacktestConfig.defaults(T,T,BacktestConfig.Costs.frictionlessResearch()));
        assertThat(r.bySetup().get(StrategyAnalysisResult.Setup.BREAKOUT).signals()).isEqualTo(1);
        assertThat(r.bySetup().get(StrategyAnalysisResult.Setup.PULLBACK).signals()).isEqualTo(1);
        assertThat(r.combined().signals()).isEqualTo(2);
    }
    @Test void invalidCalendarAndDuplicateUniverseFailExplicitly() {
        var h=history(); var c=BacktestConfig.defaults(T,T,BacktestConfig.Costs.frictionlessResearch());
        assertThatThrownBy(() -> engine.run(List.of(h),List.of(T,T),c)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> engine.run(List.of(h,h),List.of(T),c)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void suppliedSessionsDoNotBecomeStaleAcrossHolidayGapOrCreateSyntheticDates() {
        var h=history();
        var next=T.plusDays(10);
        var customCalendar=new NseTradingCalendar(List.of(
                new NseTradingCalendar.Session(T,NseTradingCalendar.SessionType.NORMAL,"test-source"),
                new NseTradingCalendar.Session(next,NseTradingCalendar.SessionType.NORMAL,"test-source")));
        var customPipeline=new AnalysisService(mock(StockRepository.class),mock(AnalysisContextFactory.class),
                new TrendAnalyzer(),new MomentumAnalyzer(),new VolumeAnalyzer(),new RiskAnalyzer(),
                new OverallScoreCalculator(),new StrategyAnalyzer(customCalendar),new TradePlanner(customCalendar));
        var customEngine=new BacktestEngine(builder,customPipeline,new TradeSimulator(),pr,ir);
        var price=bar(10,100,102,99,101);h.prices().add(price);
        var indicator=h.indicators().getLast();
        // Move a copy of the last indicator onto the next actual supplied session.
        var copy=DailyIndicator.builder().tradingDate(next).ema20(indicator.getEma20())
            .ema50(indicator.getEma50()).ema200(indicator.getEma200()).adx(indicator.getAdx())
            .atr14(indicator.getAtr14()).rsi14(indicator.getRsi14()).macd(indicator.getMacd())
            .macdSignal(indicator.getMacdSignal()).macdHistogram(indicator.getMacdHistogram())
            .stochasticK(indicator.getStochasticK()).stochasticD(indicator.getStochasticD())
            .mfi(indicator.getMfi()).obv(indicator.getObv()).relativeVolume(indicator.getRelativeVolume())
            .volumeSma20(indicator.getVolumeSma20()).supertrendDirection(indicator.getSupertrendDirection()).build();
        h.indicators().add(copy);
        var result=customEngine.run(List.of(h),List.of(T,next),
            BacktestConfig.defaults(T,next,BacktestConfig.Costs.frictionlessResearch()));
        assertThat(result.evaluations()).extracting(BacktestResult.Evaluation::date).containsExactly(T,next);
        assertThat(result.evaluations()).noneMatch(e -> e.reason().toLowerCase().contains("stale"));
        h.prices().removeLast();
        var missing=customEngine.run(List.of(h),List.of(T,next),
            BacktestConfig.defaults(T,next,BacktestConfig.Costs.frictionlessResearch()));
        assertThat(missing.evaluations().getLast().reason()).contains("Missing/stale");
    }
}
