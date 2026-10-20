package com.sree.swingengine.market.integrity;

import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.entity.Stock;
import com.sree.swingengine.market.calendar.NseTradingCalendar;
import com.sree.swingengine.market.client.angel.AngelOneClient;
import com.sree.swingengine.market.client.angel.dto.AngelHistoricalCandleResponse;
import com.sree.swingengine.market.mapper.CandleMapper;
import com.sree.swingengine.repository.DailyPriceRepository;
import com.sree.swingengine.repository.StockRepository;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class HistoricalPriceBackfillServiceTest {
    AngelOneClient client=mock(AngelOneClient.class); StockRepository stocks=mock(StockRepository.class);
    DailyPriceRepository prices=mock(DailyPriceRepository.class); Stock stock=Stock.builder().symbol("TEST").symbolToken("1").build();
    HistoricalPriceBackfillService service=new HistoricalPriceBackfillService(client,stocks,prices,new CandleMapper(),NseTradingCalendar.loadDefault());
    LocalDate first=LocalDate.of(2024,1,1), second=LocalDate.of(2024,1,2);

    List<Object> candle(LocalDate date,int close){return List.of(date+"T00:00:00+05:30",100,102,99,close,1000);}
    AngelHistoricalCandleResponse response(List<List<Object>> data){var r=new AngelHistoricalCandleResponse();r.setStatus(true);r.setData(data);return r;}

    @Test void appendsOnlyMissingRowsAndIsIdempotent() {
        when(stocks.findAll()).thenReturn(List.of(stock));
        when(client.downloadHistoricalCandles("1",first,second)).thenReturn(response(List.of(candle(first,101),candle(second,101))));
        var existing=DailyPrice.builder().stock(stock).tradingDate(first).open(BigDecimal.valueOf(100)).high(BigDecimal.valueOf(102))
                .low(BigDecimal.valueOf(99)).close(BigDecimal.valueOf(101)).volume(1000L).build();
        when(prices.findByStockOrderByTradingDateAsc(stock)).thenReturn(List.of(existing));
        var result=service.backfill(first,second,0);
        assertThat(result.rowsAdded()).isEqualTo(1); assertThat(result.failed()).isZero();
        verify(prices).saveAll(argThat(rows -> {var list=new java.util.ArrayList<DailyPrice>();rows.forEach(list::add);return list.size()==1&&list.getFirst().getTradingDate().equals(second);}));
        reset(prices); when(prices.findByStockOrderByTradingDateAsc(stock)).thenReturn(List.of(existing,
                DailyPrice.builder().stock(stock).tradingDate(second).open(BigDecimal.valueOf(100)).high(BigDecimal.valueOf(102)).low(BigDecimal.valueOf(99)).close(BigDecimal.valueOf(101)).volume(1000L).build()));
        when(stocks.findAll()).thenReturn(List.of(stock));
        result=service.backfill(first,second,0); assertThat(result.rowsAdded()).isZero(); verify(prices,never()).saveAll(any());
    }

    @Test void conflictingExistingRowIsNeverOverwritten() {
        when(stocks.findAll()).thenReturn(List.of(stock));
        when(client.downloadHistoricalCandles("1",first,second)).thenReturn(response(List.of(candle(first,101))));
        when(prices.findByStockOrderByTradingDateAsc(stock)).thenReturn(List.of(DailyPrice.builder().stock(stock)
                .tradingDate(first).open(BigDecimal.valueOf(100)).high(BigDecimal.valueOf(102)).low(BigDecimal.valueOf(99))
                .close(BigDecimal.valueOf(100)).volume(1000L).build()));
        var result=service.backfill(first,second,0); assertThat(result.failed()).isEqualTo(1); verify(prices,never()).saveAll(any());
    }

    @Test void emptyProviderHistoryIsLegitimateLeadingAbsence() {
        when(stocks.findAll()).thenReturn(List.of(stock));
        when(client.downloadHistoricalCandles("1",first,second)).thenReturn(response(List.of()));
        var result=service.backfill(first,second,0); assertThat(result.noData()).isEqualTo(1); assertThat(result.failed()).isZero();
        verifyNoInteractions(prices);
    }
    @Test void archivedResponseUsesSameChecksWithoutAnotherNetworkRequest() {
        when(prices.findByStockOrderByTradingDateAsc(stock)).thenReturn(List.of());
        var result=service.importResponse(stock,first,second,response(List.of(candle(first,101))));
        assertThat(result.rowsAdded()).isEqualTo(1);
        verifyNoInteractions(client);
        org.assertj.core.api.Assertions.assertThatThrownBy(()->service.importResponse(stock,first,second,
                response(List.of(candle(first,101),candle(first,101))))).hasMessageContaining("duplicate");
    }
}
