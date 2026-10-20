package com.sree.swingengine.market.integrity;

import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.entity.Stock;
import com.sree.swingengine.market.calendar.NseTradingCalendar;
import com.sree.swingengine.repository.DailyPriceRepository;
import com.sree.swingengine.repository.StockRepository;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class OfficialHistoricalGapImportServiceTest {
    private final StockRepository stocks = mock(StockRepository.class);
    private final DailyPriceRepository prices = mock(DailyPriceRepository.class);
    private final Stock stock = Stock.builder().symbol("TEST").build();
    private final LocalDate date = LocalDate.of(2024, 3, 28);
    private final OfficialHistoricalGapImportService service = new OfficialHistoricalGapImportService(
            stocks, prices, NseTradingCalendar.loadDefault());
    private final OfficialHistoricalGapImportService.OfficialBar bar =
            new OfficialHistoricalGapImportService.OfficialBar("TEST", date, n("100"), n("101"),
                    n("103"), n("99"), n("102"), 1000, "EQ", "official");

    @Test void appendsOnceAndAcceptsAnExactRerun() {
        when(stocks.findBySymbol("TEST")).thenReturn(Optional.of(stock));
        when(prices.findByStockOrderByTradingDateAsc(stock)).thenReturn(List.of(price(date.minusDays(1), "100")));
        when(prices.findByStockAndTradingDate(stock, date)).thenReturn(Optional.empty());
        assertThat(service.apply(List.of(bar)).added()).isEqualTo(1);
        var exact = price(date, "102"); exact.setOpen(n("101")); exact.setHigh(n("103"));
        exact.setLow(n("99")); exact.setVolume(1000L);
        when(prices.findByStockAndTradingDate(stock, date)).thenReturn(Optional.of(exact));
        assertThat(service.apply(List.of(bar)).alreadyPresent()).isEqualTo(1);
        verify(prices, times(1)).save(any(DailyPrice.class));
    }

    @Test void refusesScaleMismatchOrExistingConflict() {
        when(stocks.findBySymbol("TEST")).thenReturn(Optional.of(stock));
        when(prices.findByStockOrderByTradingDateAsc(stock)).thenReturn(List.of(price(date.minusDays(1), "10")));
        assertThatThrownBy(() -> service.apply(List.of(bar))).hasMessageContaining("stored scale");
        verify(prices, never()).save(any());
    }

    private DailyPrice price(LocalDate d, String close) {
        var value = n(close);
        return DailyPrice.builder().stock(stock).tradingDate(d).open(value).high(value).low(value)
                .close(value).volume(1L).build();
    }
    private BigDecimal n(String value) { return new BigDecimal(value); }
}
