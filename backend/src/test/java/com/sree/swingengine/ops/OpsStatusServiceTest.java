package com.sree.swingengine.ops;

import com.sree.swingengine.market.calendar.CompletedNseSessionSelector;
import com.sree.swingengine.market.calendar.NseTradingCalendar;
import com.sree.swingengine.paper.*;
import com.sree.swingengine.repository.*;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class OpsStatusServiceTest {
    @Test void statusReportsWatermarksSchedulerCountsAndCalendarCoverage() {
        var prices=mock(DailyPriceRepository.class);var indicators=mock(DailyIndicatorRepository.class);
        var stocks=mock(StockRepository.class);var journals=mock(PaperJournalRepository.class);
        var signals=mock(PaperSignalRepository.class);var selector=mock(CompletedNseSessionSelector.class);
        var properties=new PaperTradingProperties();properties.setScheduleEnabled(false);
        var safe=LocalDate.of(2026,9,29);when(selector.select(any())).thenReturn(safe);
        when(prices.findLatestTradingDate()).thenReturn(safe);when(indicators.findLatestTradingDate()).thenReturn(safe);
        when(stocks.findAllByActiveTrue()).thenReturn(List.of());when(signals.findAllByActiveTrue()).thenReturn(List.of());
        when(journals.findByStrategyVersion(StrategyVersion.BASELINE_V1)).thenReturn(Optional.empty());
        var calendar=new NseTradingCalendar(List.of(
                new NseTradingCalendar.Session(LocalDate.of(2026,9,28), NseTradingCalendar.SessionType.NORMAL,"test"),
                new NseTradingCalendar.Session(safe, NseTradingCalendar.SessionType.NORMAL,"test")));
        var service=new OpsStatusService(prices,indicators,stocks,journals,signals,properties,calendar,selector);
        var report=service.snapshot().format();
        assertThat(report).contains("Latest DailyPrice / DailyIndicator: 2026-09-29 / 2026-09-29")
                .contains("Paper scheduler: DISABLED").contains("Calendar coverage: 2026-09-28..2026-09-29")
                .contains("Integrity warnings: NONE");
    }
}
