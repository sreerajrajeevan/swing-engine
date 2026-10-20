package com.sree.swingengine.paper;

import com.sree.swingengine.market.DailyPriceService;
import com.sree.swingengine.market.calendar.CompletedNseSessionSelector;
import com.sree.swingengine.market.indicator.IndicatorService;
import com.sree.swingengine.ops.OpsStatusService;
import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PaperDailyOrchestratorTest {
    @Test void explicitOptInRefreshesThenProcessesSelectorSessionAndCanRerunSafely(){
        var prices=mock(DailyPriceService.class);var indicators=mock(IndicatorService.class);var selector=mock(CompletedNseSessionSelector.class);
        var paper=mock(PaperTradingService.class);var properties=new PaperTradingProperties();properties.setEnabled(true);
        var date=LocalDate.of(2026,9,25);properties.setEnabledFromSession(date);configure(properties);
        var summary=new PaperDailySummary(date,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0);
        when(selector.select(any())).thenReturn(date);when(paper.processSession(date,true)).thenReturn(summary);
        var orchestrator=new PaperDailyOrchestrator(prices,indicators,selector,paper,properties,mock(PaperAutomationGuard.class),mock(OpsStatusService.class));
        assertThat(orchestrator.runDaily()).isEqualTo(summary);assertThat(orchestrator.runDaily()).isEqualTo(summary);
        verify(prices,times(2)).loadDailyPrices(false);verify(indicators,times(2)).calculateIndicators();verify(paper,times(2)).processSession(date,true);
    }
    @Test void disabledPaperTradingCannotRunAccidentally(){
        var orchestrator=new PaperDailyOrchestrator(mock(DailyPriceService.class),mock(IndicatorService.class),
                mock(CompletedNseSessionSelector.class),mock(PaperTradingService.class),new PaperTradingProperties(),
                mock(PaperAutomationGuard.class),mock(OpsStatusService.class));
        assertThatThrownBy(orchestrator::runDaily).hasMessageContaining("disabled");
    }
    @Test void enabledRunStillRequiresExplicitProspectiveStartSession(){
        var properties=new PaperTradingProperties();properties.setEnabled(true);
        var orchestrator=new PaperDailyOrchestrator(mock(DailyPriceService.class),mock(IndicatorService.class),
                mock(CompletedNseSessionSelector.class),mock(PaperTradingService.class),properties,
                mock(PaperAutomationGuard.class),mock(OpsStatusService.class));
        assertThatThrownBy(orchestrator::runDaily).hasMessageContaining("genuinely prospective");
    }
    @Test void selectorBeforeProspectiveStartCannotBackfillOrRefresh(){
        var prices=mock(DailyPriceService.class);var indicators=mock(IndicatorService.class);
        var selector=mock(CompletedNseSessionSelector.class);var paper=mock(PaperTradingService.class);
        var properties=new PaperTradingProperties();properties.setEnabled(true);
        properties.setEnabledFromSession(LocalDate.of(2026,9,29));
        configure(properties);
        when(selector.select(any())).thenReturn(LocalDate.of(2026,9,28));
        var orchestrator=new PaperDailyOrchestrator(prices,indicators,selector,paper,properties,mock(PaperAutomationGuard.class),mock(OpsStatusService.class));
        assertThatThrownBy(orchestrator::runDaily).hasMessageContaining("not enabled until");
        verifyNoInteractions(prices,indicators,paper);
    }
    @Test void absentPortfolioSizingFailsBeforeSelectorOrRefresh(){
        var prices=mock(DailyPriceService.class);var indicators=mock(IndicatorService.class);var selector=mock(CompletedNseSessionSelector.class);
        var properties=new PaperTradingProperties();properties.setEnabled(true);properties.setEnabledFromSession(LocalDate.of(2026,9,29));
        var orchestrator=new PaperDailyOrchestrator(prices,indicators,selector,mock(PaperTradingService.class),properties,
                mock(PaperAutomationGuard.class),mock(OpsStatusService.class));
        assertThatThrownBy(orchestrator::runDaily).hasMessageContaining("sizing is not configured");
        verifyNoInteractions(prices,indicators,selector);
    }
    private static void configure(PaperTradingProperties p){p.setAccountCapital(new java.math.BigDecimal("100000"));p.setRiskPercentPerTrade(new java.math.BigDecimal("0.5"));
        p.setMaxPositionExposurePercent(new java.math.BigDecimal("10"));p.setMaxConcurrentPositions(10);p.setMaxGrossExposurePercent(new java.math.BigDecimal("100"));}
}
