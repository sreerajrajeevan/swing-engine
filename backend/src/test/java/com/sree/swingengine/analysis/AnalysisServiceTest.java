package com.sree.swingengine.analysis;

import com.sree.swingengine.analysis.common.AnalysisContext;
import com.sree.swingengine.analysis.momentum.MomentumAnalyzer;
import com.sree.swingengine.analysis.overall.OverallScoreCalculator;
import com.sree.swingengine.analysis.risk.RiskAnalyzer;
import com.sree.swingengine.analysis.trend.TrendAnalyzer;
import com.sree.swingengine.analysis.volume.VolumeAnalyzer;
import com.sree.swingengine.entity.DailyIndicator;
import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.entity.Stock;
import com.sree.swingengine.repository.StockRepository;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class AnalysisServiceTest {
    @Test void integratesRealAnalyzersAndKeepsUnavailableRiskProvisional() {
        var repository = mock(StockRepository.class);
        var factory = mock(AnalysisContextFactory.class);
        var service = new AnalysisService(repository, factory, new TrendAnalyzer(), new MomentumAnalyzer(),
                new VolumeAnalyzer(), new RiskAnalyzer(), new OverallScoreCalculator(), new com.sree.swingengine.analysis.strategy.StrategyAnalyzer(), new com.sree.swingengine.analysis.planning.TradePlanner());
        var stock = new Stock();
        var date = LocalDate.of(2026, 9, 18);
        var prices = new ArrayList<DailyPrice>();
        for (int i = 20; i >= 0; i--) {
            prices.add(DailyPrice.builder().tradingDate(date.minusDays(i)).open(BigDecimal.valueOf(100))
                    .close(BigDecimal.valueOf(100)).high(BigDecimal.valueOf(101)).low(BigDecimal.valueOf(99)).build());
        }
        var context = AnalysisContext.builder().stock(stock).priceHistory(prices).currentPrice(prices.getLast())
                .currentIndicator(DailyIndicator.builder().tradingDate(date).atr14(BigDecimal.valueOf(2)).build()).build();
        when(factory.build(eq(stock), any(LocalDate.class))).thenReturn(context);
        when(factory.latestSession(any())).thenReturn(date);
        var result = service.analyze(stock);
        assertThat(result.getStock()).isSameAs(stock);
        assertThat(result.getRisk().getScore()).isEqualTo(100);
        assertThat(result.getOverall().getFinalScore()).isEqualTo(15.0);
        assertThat(result.getOverall().getWeightedBreakdown()).containsEntry("Risk", 15.0);
        context.getCurrentPrice().setOpen(BigDecimal.valueOf(50));
        context.getCurrentPrice().setLow(BigDecimal.valueOf(49));
        var guarded = service.analyze(stock);
        assertThat(guarded.getRisk().getScore()).isNull();
        assertThat(guarded.getRisk().getReasons().getFirst()).contains("Unverified price discontinuity");
        assertThat(guarded.getOverall().getFinalScore()).isNull();
        assertThat(guarded.getOverall().getWeightedBreakdown()).doesNotContainKey("Risk");
        context.getCurrentPrice().setOpen(BigDecimal.valueOf(100));
        context.getCurrentPrice().setLow(BigDecimal.valueOf(99));
        context.getCurrentIndicator().setAtr14(null);
        var unavailable = service.analyze(stock);
        assertThat(unavailable.getTradePlan().getStatus()).isEqualTo(com.sree.swingengine.analysis.planning.TradePlan.Status.UNAVAILABLE);
        assertThat(unavailable.getRisk().getScore()).isNull();
        assertThat(unavailable.getStrategy().getReasons()).contains("Risk UNAVAILABLE");
        assertThat(unavailable.getOverall().getFinalScore()).isNull();
        assertThat(unavailable.getOverall().getWeightedBreakdown()).doesNotContainKey("Risk");
    }
    @Test void realPipelineProducesPlanAndFactoryExcludesFutureInputs() {
        var stock = Stock.builder().symbol("TEST").build();
        var date = LocalDate.of(2026, 9, 18);
        var prices = new ArrayList<DailyPrice>();
        var indicators = new ArrayList<DailyIndicator>();
        for (int k=0; k<=20; k++) {
            var day=date.minusDays(20-k);
            prices.add(DailyPrice.builder().tradingDate(day).open(BigDecimal.valueOf(99))
                    .high(BigDecimal.valueOf(100)).low(BigDecimal.valueOf(98)).close(BigDecimal.valueOf(99)).volume(1000L).build());
            indicators.add(DailyIndicator.builder().tradingDate(day).atr14(BigDecimal.valueOf(2))
                    .ema20(BigDecimal.valueOf(95+k*.1)).ema50(BigDecimal.valueOf(94+k*.1))
                    .ema200(BigDecimal.valueOf(90)).adx(BigDecimal.valueOf(30))
                    .rsi14(BigDecimal.valueOf(60)).macd(BigDecimal.valueOf(2)).macdSignal(BigDecimal.ONE)
                    .macdHistogram(BigDecimal.ONE).relativeVolume(BigDecimal.valueOf(1.5)).build());
        }
        prices.set(20, DailyPrice.builder().tradingDate(date).open(BigDecimal.valueOf(100))
                .high(BigDecimal.valueOf(101.2)).low(BigDecimal.valueOf(99.5)).close(BigDecimal.valueOf(101)).volume(1500L).build());
        var priceRepo = mock(com.sree.swingengine.repository.DailyPriceRepository.class);
        var indicatorRepo = mock(com.sree.swingengine.repository.DailyIndicatorRepository.class);
        when(priceRepo.findByStockOrderByTradingDateAsc(stock)).thenReturn(prices);
        when(indicatorRepo.findByStockOrderByTradingDateAsc(stock)).thenReturn(indicators);
        when(priceRepo.findTopByTradingDateLessThanEqualOrderByTradingDateDesc(date)).thenReturn(java.util.Optional.of(prices.getLast()));
        var service = new AnalysisService(mock(StockRepository.class), new AnalysisContextFactory(priceRepo, indicatorRepo),
                new TrendAnalyzer(), new MomentumAnalyzer(), new VolumeAnalyzer(), new RiskAnalyzer(),
                new OverallScoreCalculator(), new com.sree.swingengine.analysis.strategy.StrategyAnalyzer(),
                new com.sree.swingengine.analysis.planning.TradePlanner());
        var expected=service.analyze(stock,date);
        assertThat(expected.getTradePlan().getStatus()).isEqualTo(com.sree.swingengine.analysis.planning.TradePlan.Status.ACTIONABLE);
        assertThat(expected.getTradePlan().getEntryPrice()).isEqualByComparingTo("100.2");
        prices.add(DailyPrice.builder().tradingDate(date.plusDays(1)).high(BigDecimal.valueOf(999)).build());
        indicators.add(DailyIndicator.builder().tradingDate(date.plusDays(1)).atr14(BigDecimal.valueOf(999)).build());
        var actual=service.analyze(stock,date);
        assertThat(actual.getStrategy()).isEqualTo(expected.getStrategy());
        assertThat(actual.getTradePlan()).isEqualTo(expected.getTradePlan());
        assertThat(actual.getOverall()).isEqualTo(expected.getOverall());
    }

}
