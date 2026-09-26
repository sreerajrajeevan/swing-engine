package com.sree.swingengine.paper;

import com.sree.swingengine.market.DailyPriceService;
import com.sree.swingengine.market.calendar.CompletedNseSessionSelector;
import com.sree.swingengine.market.indicator.IndicatorService;
import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PaperDailyOrchestratorTest {
    @Test void explicitOptInRefreshesThenProcessesSelectorSessionAndCanRerunSafely(){
        var prices=mock(DailyPriceService.class);var indicators=mock(IndicatorService.class);var selector=mock(CompletedNseSessionSelector.class);
        var paper=mock(PaperTradingService.class);var properties=new PaperTradingProperties();properties.setEnabled(true);
        var date=LocalDate.of(2026,9,25);properties.setEnabledFromSession(date);
        var summary=new PaperDailySummary(date,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0);
        when(selector.select(any())).thenReturn(date);when(paper.processSession(date)).thenReturn(summary);
        var orchestrator=new PaperDailyOrchestrator(prices,indicators,selector,paper,properties);
        assertThat(orchestrator.runDaily()).isEqualTo(summary);assertThat(orchestrator.runDaily()).isEqualTo(summary);
        verify(prices,times(2)).loadDailyPrices(false);verify(indicators,times(2)).calculateIndicators();verify(paper,times(2)).processSession(date);
    }
    @Test void disabledPaperTradingCannotRunAccidentally(){
        var orchestrator=new PaperDailyOrchestrator(mock(DailyPriceService.class),mock(IndicatorService.class),
                mock(CompletedNseSessionSelector.class),mock(PaperTradingService.class),new PaperTradingProperties());
        assertThatThrownBy(orchestrator::runDaily).hasMessageContaining("disabled");
    }
    @Test void enabledRunStillRequiresExplicitProspectiveStartSession(){
        var properties=new PaperTradingProperties();properties.setEnabled(true);
        var orchestrator=new PaperDailyOrchestrator(mock(DailyPriceService.class),mock(IndicatorService.class),
                mock(CompletedNseSessionSelector.class),mock(PaperTradingService.class),properties);
        assertThatThrownBy(orchestrator::runDaily).hasMessageContaining("genuinely prospective");
    }
}
