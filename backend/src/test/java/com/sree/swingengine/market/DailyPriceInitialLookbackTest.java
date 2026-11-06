package com.sree.swingengine.market;

import com.sree.swingengine.entity.Stock;
import com.sree.swingengine.market.calendar.CompletedNseSessionSelector;
import com.sree.swingengine.market.calendar.NseTradingCalendar;
import com.sree.swingengine.market.client.angel.AngelOneClient;
import com.sree.swingengine.market.client.angel.dto.AngelHistoricalCandleResponse;
import com.sree.swingengine.market.mapper.CandleMapper;
import com.sree.swingengine.repository.DailyPriceRepository;
import com.sree.swingengine.repository.StockRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class DailyPriceInitialLookbackTest {
    private static final LocalDate TARGET = LocalDate.of(2026, 10, 19);

    @Test void cloudBoundedLookbackCanBeSetWithoutChangingExistingFiveYearDefault() {
        var calendar = new NseTradingCalendar(List.of(
                new NseTradingCalendar.Session(TARGET, NseTradingCalendar.SessionType.NORMAL, "test"),
                new NseTradingCalendar.Session(TARGET.plusDays(1), NseTradingCalendar.SessionType.NORMAL, "test")
        ));
        var selector = new CompletedNseSessionSelector(calendar, Clock.fixed(Instant.parse("2026-10-20T01:00:00Z"), ZoneOffset.UTC));
        var stocks = mock(StockRepository.class); var prices = mock(DailyPriceRepository.class);
        var angel = mock(AngelOneClient.class); var mapper = mock(CandleMapper.class);
        var stock = Stock.builder().symbol("TEST").companyName("Test").nifty500(true).active(true).symbolToken("token").build();
        when(stocks.findAllByActiveTrue()).thenReturn(List.of(stock));
        when(prices.findTopByStockOrderByTradingDateDesc(stock)).thenReturn(Optional.empty());
        var response = new AngelHistoricalCandleResponse(); response.setStatus(true); response.setData(List.of());
        when(angel.downloadHistoricalCandles(eq("token"), any(), eq(TARGET))).thenReturn(response);

        var bounded = new DailyPriceService(angel, stocks, prices, mapper, calendar, selector);
        ReflectionTestUtils.setField(bounded, "initialLookbackDays", 460);
        bounded.loadDailyPrices(false);
        verify(angel).downloadHistoricalCandles("token", TARGET.minusDays(460), TARGET);

        reset(angel);
        when(angel.downloadHistoricalCandles(eq("token"), any(), eq(TARGET))).thenReturn(response);
        var unchangedDefault = new DailyPriceService(angel, stocks, prices, mapper, calendar, selector);
        unchangedDefault.loadDailyPrices(false);
        verify(angel).downloadHistoricalCandles("token", TARGET.minusYears(5), TARGET);
    }
}
