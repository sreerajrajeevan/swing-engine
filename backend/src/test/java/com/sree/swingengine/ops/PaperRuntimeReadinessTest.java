package com.sree.swingengine.ops;

import com.sree.swingengine.entity.DailyIndicator;
import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.entity.Stock;
import com.sree.swingengine.market.calendar.CompletedNseSessionSelector;
import com.sree.swingengine.market.calendar.NseTradingCalendar;
import com.sree.swingengine.paper.*;
import com.sree.swingengine.repository.*;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PaperRuntimeReadinessTest {
    private static final LocalDate SAFE = LocalDate.of(2026, 11, 6);

    @Test void readinessPassesOnlyForFreshCleanReadOnlyRuntimeState() {
        var service = service(SAFE, false, false);
        assertThat(service.paperReadinessReport()).contains("PAPER READINESS PASS")
                .contains("Active eligible stocks checked: 1")
                .contains("scheduler: DISABLED");
    }

    @Test void expectedEma200WarmupForNewListingIsReportedButDoesNotFailReadiness() {
        var service = service(SAFE, false, false, 150, indicatorWithoutEma200());
        assertThat(service.paperReadinessReport()).contains("PAPER READINESS PASS")
                .contains("EMA200 warmup pending (<200 price observations): 1")
                .contains("TEST");
    }

    @Test void missingEma200AfterTwoHundredPriceObservationsFailsReadiness() {
        var service = service(SAFE, false, false, 200, indicatorWithoutEma200());
        assertThatThrownBy(service::paperReadinessReport)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MARKET_DATA_INTEGRITY_FAILURE")
                .hasMessageContaining("incomplete or invalid required latest indicators");
    }

    @Test void missingOtherRequiredIndicatorDuringWarmupStillFailsReadiness() {
        var service = service(SAFE, false, false, 150,
                DailyIndicator.builder().tradingDate(SAFE).ema50(new BigDecimal("9"))
                        .atr14(new BigDecimal("1")).build());
        assertThatThrownBy(service::paperReadinessReport)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MARKET_DATA_INTEGRITY_FAILURE");
    }

    @Test void readinessFailsClosedForStaleStockData() {
        var service = service(SAFE.minusDays(1), false, false);
        assertThatThrownBy(service::paperReadinessReport)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PAPER_READINESS_FAILED")
                .hasMessageContaining("ACTIVE_STOCK_PRICES_STALE");
    }

    @Test void dataIntegrityModeReturnsFailureForIntegrityWarnings() {
        var service = service(SAFE.minusDays(1), false, false);
        assertThatThrownBy(service::integrityReport)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DATA_INTEGRITY_FAILED");
    }

    @Test void readinessRejectsEnabledPaperOrSchedulerAndRiskSettingDrift() {
        assertThatThrownBy(() -> service(SAFE, true, false).paperReadinessReport())
                .hasMessageContaining("PAPER_TRADING_MUST_REMAIN_DISABLED_DURING_READINESS");
        assertThatThrownBy(() -> service(SAFE, false, true).paperReadinessReport())
                .hasMessageContaining("PAPER_SCHEDULER_MUST_REMAIN_DISABLED");
    }

    @Test void paperRuntimeGuardRejectsOpenPositionWhenJournalHasMissedSessions() {
        var prices = mock(DailyPriceRepository.class);
        var indicators = mock(DailyIndicatorRepository.class);
        var stocks = mock(StockRepository.class);
        var journals = mock(PaperJournalRepository.class);
        var signals = mock(PaperSignalRepository.class);
        var portfolios = mock(PaperPortfolioRepository.class);
        var selector = mock(CompletedNseSessionSelector.class);
        var access = mock(RuntimeDatabaseAccessAudit.class);
        var properties = new PaperTradingProperties();
        properties.setEnabled(false);
        properties.setScheduleEnabled(false);
        properties.setAccountCapital(new BigDecimal("100000"));
        properties.setRiskPercentPerTrade(new BigDecimal("0.5"));
        properties.setMaxPositionExposurePercent(new BigDecimal("10"));
        properties.setMaxConcurrentPositions(10);
        properties.setMaxGrossExposurePercent(new BigDecimal("100"));

        var start = LocalDate.of(2026, 10, 1);
        var journal = PaperJournal.open(StrategyVersion.BASELINE_V1, start);
        when(journals.findByStrategyVersion(StrategyVersion.BASELINE_V1)).thenReturn(Optional.of(journal));
        var openSignal = mock(PaperSignal.class);
        when(openSignal.getStrategyVersion()).thenReturn(StrategyVersion.BASELINE_V1);
        when(openSignal.getStatus()).thenReturn(PaperSignalStatus.FILLED);
        when(signals.findAll()).thenReturn(List.of(openSignal));
        when(selector.select(any())).thenReturn(SAFE);
        when(access.audit()).thenReturn(List.of());
        var calendar = new NseTradingCalendar(List.of(
                new NseTradingCalendar.Session(start, NseTradingCalendar.SessionType.NORMAL, "test"),
                new NseTradingCalendar.Session(start.plusDays(1), NseTradingCalendar.SessionType.NORMAL, "test"),
                new NseTradingCalendar.Session(SAFE, NseTradingCalendar.SessionType.NORMAL, "test")));
        var service = new OpsStatusService(prices, indicators, stocks, journals, signals, portfolios,
                properties, calendar, selector, access);

        assertThatThrownBy(service::requireRuntimeAccessAndRiskSettings)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PAPER_JOURNAL_GAP_WITH_OPEN_POSITIONS");
        assertThatThrownBy(service::paperReadinessReport)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PAPER_JOURNAL_GAP_WITH_OPEN_POSITIONS");
    }

    private static DailyIndicator indicatorWithoutEma200() {
        return DailyIndicator.builder().ema20(new BigDecimal("10")).ema50(new BigDecimal("9"))
                .atr14(new BigDecimal("1")).build();
    }

    private static OpsStatusService service(LocalDate latest, boolean enabled, boolean scheduler) {
        return service(latest, enabled, scheduler, 500, DailyIndicator.builder().stock(null).tradingDate(latest)
                .ema20(new BigDecimal("10")).ema50(new BigDecimal("9"))
                .ema200(new BigDecimal("8")).atr14(new BigDecimal("1")).build());
    }

    private static OpsStatusService service(LocalDate latest, boolean enabled, boolean scheduler,
                                            long priceObservations, DailyIndicator latestIndicator) {
        var prices = mock(DailyPriceRepository.class);
        var indicators = mock(DailyIndicatorRepository.class);
        var stocks = mock(StockRepository.class);
        var journals = mock(PaperJournalRepository.class);
        var signals = mock(PaperSignalRepository.class);
        var portfolios = mock(PaperPortfolioRepository.class);
        var selector = mock(CompletedNseSessionSelector.class);
        var access = mock(RuntimeDatabaseAccessAudit.class);
        var properties = new PaperTradingProperties();
        properties.setEnabled(enabled); properties.setScheduleEnabled(scheduler);
        properties.setAccountCapital(new BigDecimal("100000"));
        properties.setRiskPercentPerTrade(new BigDecimal("0.5"));
        properties.setMaxPositionExposurePercent(new BigDecimal("10"));
        properties.setMaxConcurrentPositions(10);
        properties.setMaxGrossExposurePercent(new BigDecimal("100"));

        var stock = mock(Stock.class);
        when(stock.getSymbol()).thenReturn("TEST");
        when(stocks.findAllByActiveTrue()).thenReturn(List.of(stock));
        when(selector.select(any())).thenReturn(SAFE);
        when(prices.findLatestTradingDate()).thenReturn(latest);
        when(indicators.findLatestTradingDate()).thenReturn(latest);
        when(prices.countByStockAndTradingDateLessThanEqual(stock, SAFE)).thenReturn(priceObservations);
        when(prices.findTopByStockOrderByTradingDateDesc(stock)).thenReturn(Optional.of(DailyPrice.builder()
                .stock(stock).tradingDate(latest).open(new BigDecimal("10")).high(new BigDecimal("11"))
                .low(new BigDecimal("9")).close(new BigDecimal("10")).volume(100L).build()));
        if (latestIndicator == null) {
            latestIndicator = DailyIndicator.builder().stock(stock).tradingDate(latest)
                    .ema20(new BigDecimal("10")).ema50(new BigDecimal("9"))
                    .ema200(new BigDecimal("8")).atr14(new BigDecimal("1")).build();
        } else {
            latestIndicator.setStock(stock);
            latestIndicator.setTradingDate(latest);
        }
        when(indicators.findTopByStockOrderByTradingDateDesc(stock)).thenReturn(Optional.of(latestIndicator));
        when(journals.findByStrategyVersion(StrategyVersion.BASELINE_V1)).thenReturn(Optional.empty());
        when(signals.findAll()).thenReturn(List.of());
        when(access.audit()).thenReturn(List.of());
        var calendar = new NseTradingCalendar(List.of(
                new NseTradingCalendar.Session(SAFE, NseTradingCalendar.SessionType.NORMAL, "test"),
                new NseTradingCalendar.Session(SAFE.plusDays(1), NseTradingCalendar.SessionType.NORMAL, "test")));
        return new OpsStatusService(prices, indicators, stocks, journals, signals, portfolios,
                properties, calendar, selector, access);
    }
}
