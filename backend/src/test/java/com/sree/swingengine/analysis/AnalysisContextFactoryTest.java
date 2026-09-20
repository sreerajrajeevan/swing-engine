package com.sree.swingengine.analysis;

import com.sree.swingengine.entity.*;
import com.sree.swingengine.repository.*;
import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class AnalysisContextFactoryTest {
    @Test void historicalContextExcludesFutureBeforeComponentAnalysis() {
        var prices = mock(DailyPriceRepository.class);
        var indicators = mock(DailyIndicatorRepository.class);
        var factory = new AnalysisContextFactory(prices, indicators);
        var stock = new Stock(); var date = LocalDate.of(2026, 9, 18);
        var p = DailyPrice.builder().tradingDate(date).build();
        var future = DailyPrice.builder().tradingDate(date.plusDays(1)).build();
        var i = DailyIndicator.builder().tradingDate(date).build();
        var futureI = DailyIndicator.builder().tradingDate(date.plusDays(1)).build();
        when(prices.findByStockOrderByTradingDateAsc(stock)).thenReturn(List.of(p, future));
        when(indicators.findByStockOrderByTradingDateAsc(stock)).thenReturn(List.of(i, futureI));
        when(prices.findTopByTradingDateLessThanEqualOrderByTradingDateDesc(date)).thenReturn(Optional.of(p));
        var c = factory.build(stock, date);
        assertThat(c.getPriceHistory()).containsExactly(p);
        assertThat(c.getIndicatorHistory()).containsExactly(i);
        assertThat(c.getCurrentPrice()).isSameAs(p);
        assertThat(c.getCurrentIndicator()).isSameAs(i);
        assertThat(factory.latestSession(date)).isEqualTo(date);
    }
}
