package com.sree.swingengine.paper;

import com.sree.swingengine.analysis.AnalysisService;
import com.sree.swingengine.analysis.planning.TradePlan;
import com.sree.swingengine.analysis.risk.*;
import com.sree.swingengine.repository.StockRepository;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import static com.sree.swingengine.paper.PaperTestFixtures.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PaperTradingServiceTest {
    final LocalDate date=LocalDate.of(2026,9,25);
    StockRepository stocks=mock(StockRepository.class);AnalysisService analysis=mock(AnalysisService.class);
    PaperJournalService journals=mock(PaperJournalService.class);PaperExecutionService execution=mock(PaperExecutionService.class);
    PaperSignalRepository signals=mock(PaperSignalRepository.class);PaperTradingProperties properties=new PaperTradingProperties();
    PaperPortfolioService portfolios=mock(PaperPortfolioService.class);
    PaperTradingService service=new PaperTradingService(stocks,analysis,journals,execution,signals,properties,portfolios);
    void configure(){properties.setAccountCapital(n("100000"));properties.setRiskPercentPerTrade(n("0.5"));properties.setMaxPositionExposurePercent(n("10"));
        properties.setMaxConcurrentPositions(10);properties.setMaxGrossExposurePercent(n("100"));}
    void base(){configure();when(portfolios.snapshot(any())).thenReturn(new PaperPortfolioService.Snapshot(
            new BigDecimal("100000"),new BigDecimal("100000"),BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO,0));
        var stock=stock();when(stocks.findAllByActiveTrue()).thenReturn(List.of(stock));when(journals.openOrGet(date)).thenReturn(PaperJournal.open(StrategyVersion.BASELINE_V1,date));
        when(signals.findByStatusIn(any())).thenReturn(List.of());when(signals.countByStatusIn(any())).thenReturn(0L);}

    @Test void riskUnavailableCreatesNoPaperSignal(){
        base();var a=analysis(date,TradePlan.EntryMethod.RESISTANCE_RETEST_LIMIT);
        a.setRisk(RiskAnalysisResult.builder().strength(RiskStrength.UNAVAILABLE).reasons(List.of("unavailable")).build());
        when(analysis.analyze(any(),eq(date))).thenReturn(a);var summary=service.processSession(date,true);
        assertThat(summary.riskUnavailable()).isEqualTo(1);assertThat(summary.newSignals()).isZero();verify(journals,never()).capture(any(),any(),any(),anyBoolean());
    }
    @Test void stalePlanCreatesNoPaperSignal(){
        base();var a=analysis(date,TradePlan.EntryMethod.RESISTANCE_RETEST_LIMIT);
        a.setTradePlan(TradePlan.builder().symbol("TEST").evaluationDate(date).tradingDate(date.minusDays(1))
                .status(TradePlan.Status.NOT_ACTIONABLE).invalidationReason("Missing or stale price session").build());
        when(analysis.analyze(any(),eq(date))).thenReturn(a);var summary=service.processSession(date,true);
        assertThat(summary.staleExcluded()).isEqualTo(1);assertThat(summary.actionablePlans()).isZero();verify(journals,never()).capture(any(),any(),any(),anyBoolean());
    }
    @Test void repeatedSessionOnlyCountsNewCaptureOnce(){
        base();var a=analysis(date,TradePlan.EntryMethod.RESISTANCE_RETEST_LIMIT);when(analysis.analyze(any(),eq(date))).thenReturn(a);
        var frozen=signal(date,TradePlan.EntryMethod.RESISTANCE_RETEST_LIMIT);
        when(journals.capture(any(),eq(a),any(),eq(true))).thenReturn(new PaperJournalService.Capture(frozen,true),new PaperJournalService.Capture(frozen,false));
        var first=service.processSession(date,true);var rerun=service.processSession(date,true);
        assertThat(first.newSignals()).isEqualTo(1);assertThat(first.actionablePlans()).isEqualTo(1);
        assertThat(rerun.newSignals()).isZero();assertThat(rerun.actionablePlans()).isZero();
    }
    @Test void absentPortfolioSettingsFailBeforeJournalIsOpened(){
        assertThatThrownBy(()->service.processSession(date,true)).isInstanceOf(IllegalStateException.class).hasMessageContaining("not configured");
        verify(journals,never()).openOrGet(any());
    }

    @Test void portfolioOnlyInitializationUsesExistingJournalWithoutRunningCycle(){
        configure();var journal=PaperJournal.open(StrategyVersion.BASELINE_V1,date);
        var portfolio=PaperPortfolio.open(journal,properties.requirePortfolioPolicy());
        when(journals.requireExistingProductionJournal()).thenReturn(journal);
        when(portfolios.openOrGet(eq(journal),any())).thenReturn(portfolio);
        var result=service.initializePortfolioOnly();
        assertThat(result.getCash()).isEqualByComparingTo("100000");
        assertThat(result.getEquity()).isEqualByComparingTo("100000");
        assertThat(result.getRealizedPnl()).isZero();assertThat(result.getGrossExposure()).isZero();
        verify(journals).requireExistingProductionJournal();verify(journals,never()).openOrGet(any());
        verifyNoInteractions(stocks,analysis,execution,signals);
    }
}
