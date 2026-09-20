package com.sree.swingengine.market;

import com.sree.swingengine.entity.*;
import com.sree.swingengine.market.client.angel.AngelOneClient;
import com.sree.swingengine.market.client.angel.dto.AngelHistoricalCandleResponse;
import com.sree.swingengine.market.mapper.CandleMapper;
import com.sree.swingengine.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class DailyPriceServiceTest {
    AngelOneClient client = mock(AngelOneClient.class);
    StockRepository stocks = mock(StockRepository.class);
    DailyPriceRepository prices = mock(DailyPriceRepository.class);
    DailyPriceService service = new DailyPriceService(client, stocks, prices, new CandleMapper());
    Stock stock = Stock.builder().symbol("TEST").symbolToken("123").build();
    LocalDate yesterday = LocalDate.now(ZoneId.of("Asia/Kolkata")).minusDays(1);

    @BeforeEach void setup() {
        when(stocks.findAll()).thenReturn(List.of(stock));
        when(prices.findTopByStockOrderByTradingDateDesc(stock)).thenReturn(Optional.of(
                DailyPrice.builder().tradingDate(yesterday.minusDays(1)).build()));
    }
    List<Object> candle(LocalDate day) {return List.of(day+"T00:00:00+05:30",100,102,99,101,1000);}
    void response(boolean status, List<List<Object>> data) {
        var r=new AngelHistoricalCandleResponse(); r.setStatus(status); r.setData(data);
        when(client.downloadHistoricalCandles(any(),any(),any())).thenReturn(r);
    }
    @Test void capsAtPriorExchangeDayAndAppends() {
        response(true,List.of(candle(yesterday)));
        service.loadDailyPrices(false);
        verify(client).downloadHistoricalCandles("123",yesterday,yesterday);
        verify(prices).saveAll(argThat(rows -> {
            var it=rows.iterator(); return it.hasNext() && it.next().getTradingDate().equals(yesterday) && !it.hasNext();
        }));
    }
    @Test void rejectsIncompleteCurrentDayBatchBeforeSaving() {
        response(true,List.of(candle(yesterday),candle(yesterday.plusDays(1))));
        service.loadDailyPrices(false); verify(prices,never()).saveAll(any());
    }
    @Test void rejectsApiFailureEvenIfItIncludesData() {
        response(false,List.of(candle(yesterday)));
        service.loadDailyPrices(false); verify(prices,never()).saveAll(any());
    }
    @Test void rejectsDuplicateProviderDates() {
        response(true,List.of(candle(yesterday),candle(yesterday)));
        service.loadDailyPrices(false); verify(prices,never()).saveAll(any());
    }
    @Test void rejectsInvalidOhlcvBeforeSaving() {
        response(true,List.of(List.of(yesterday+"T00:00:00+05:30",100,90,99,101,1000)));
        service.loadDailyPrices(false); verify(prices,never()).saveAll(any());
    }
    @Test void rejectsNegativeVolume() {
        response(true,List.of(List.of(yesterday+"T00:00:00+05:30",100,102,99,101,-1)));
        service.loadDailyPrices(false); verify(prices,never()).saveAll(any());
    }
    @Test void retainsValidZeroVolumeForDownstreamValidation() {
        response(true,List.of(List.of(yesterday+"T00:00:00+05:30",100,102,99,101,0)));
        service.loadDailyPrices(false);
        verify(prices).saveAll(argThat(rows -> rows.iterator().next().getVolume()==0));
    }
    @Test void rejectsProviderDatesBeforeRequestedWindow() {
        response(true,List.of(candle(yesterday.minusDays(1))));
        service.loadDailyPrices(false); verify(prices,never()).saveAll(any());
    }
    @Test void missingTokenFailsWithoutCallingProvider() {
        stock.setSymbolToken(null);
        service.loadDailyPrices(false); verifyNoInteractions(client); verify(prices,never()).saveAll(any());
    }
    @Test void alreadyLoadedLatestSessionDoesNotCallProviderOrSave() {
        when(prices.findTopByStockOrderByTradingDateDesc(stock)).thenReturn(Optional.of(DailyPrice.builder().tradingDate(yesterday).build()));
        service.loadDailyPrices(false); verifyNoInteractions(client); verify(prices,never()).saveAll(any());
    }
    @Test void fullSyncPreservesExistingRows() {
        response(true,List.of(candle(yesterday)));
        when(prices.findByStockAndTradingDate(stock,yesterday)).thenReturn(Optional.of(DailyPrice.builder().tradingDate(yesterday).build()));
        service.loadDailyPrices(true);
        verify(prices).saveAll(argThat(rows -> !rows.iterator().hasNext()));
    }
}
