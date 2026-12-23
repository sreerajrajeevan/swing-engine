package com.sree.swingengine.market;

import com.sree.swingengine.entity.*;
import com.sree.swingengine.market.calendar.*;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.springframework.test.util.ReflectionTestUtils;

class DailyPriceServiceTest {
    AngelOneClient client = mock(AngelOneClient.class);
    StockRepository stocks = mock(StockRepository.class);
    DailyPriceRepository prices = mock(DailyPriceRepository.class);
    NseTradingCalendar calendar = NseTradingCalendar.loadDefault();
    DailyPriceService service = serviceAt("2026-09-24T09:00:00Z");
    DailyPriceService serviceAt(String instant) {
        return new DailyPriceService(client, stocks, prices, new CandleMapper(), calendar,
                new CompletedNseSessionSelector(calendar, Clock.fixed(Instant.parse(instant), ZoneOffset.UTC)));
    }
    Stock stock = Stock.builder().symbol("TEST").symbolToken("123").build();
    LocalDate yesterday = LocalDate.of(2026,9,23);

    @BeforeEach void setup() {
        when(stocks.findAllByActiveTrue()).thenReturn(List.of(stock));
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
    @Test void bootstrapFailsClosedWhenInterruptedDuringApiPacing() {
        Stock second = Stock.builder().symbol("TEST2").symbolToken("456").build();
        when(stocks.findAllByActiveTrue()).thenReturn(List.of(stock, second));
        response(true, List.of(candle(yesterday)));
        ReflectionTestUtils.setField(service, "failOnRefreshErrors", true);
        Thread.currentThread().interrupt();
        try {
            assertThrows(IllegalStateException.class, () -> service.loadDailyPrices(false));
        } finally {
            Thread.interrupted(); // clear the deliberately restored interrupt for the test runner
        }
        verify(prices).saveAll(any());
        verify(client, times(1)).downloadHistoricalCandles(any(), any(), any());
    }
    @Test void bootstrapFailsClosedWhenProviderReturnsNoWarmupCandles() {
        response(true, List.of());
        ReflectionTestUtils.setField(service, "failOnRefreshErrors", true);
        assertThrows(IllegalStateException.class, () -> service.loadDailyPrices(false));
        verify(prices, never()).saveAll(any());
    }
    @Test void bootstrapFailureReportsSafeCandleValidationCategoryAndDate() {
        response(true, List.of(List.of(yesterday+"T00:00:00+05:30",100,90,99,101,1000)));
        ReflectionTestUtils.setField(service, "failOnRefreshErrors", true);

        var failure = assertThrows(IllegalStateException.class, () -> service.loadDailyPrices(false));

        assertTrue(failure.getMessage().contains("VALIDATE_HISTORICAL_CANDLES"));
        assertTrue(failure.getMessage().contains("INCONSISTENT_OHLC_RANGE"));
        assertTrue(failure.getMessage().contains("date=" + yesterday));
        verify(prices, never()).saveAll(any());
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
    @Test void resumedImportSkipsAlreadyPersistedStockAndAddsOnlyMissingRows() {
        Stock completed = Stock.builder().symbol("DONE").symbolToken("111").build();
        Stock pending = Stock.builder().symbol("PENDING").symbolToken("222").build();
        when(stocks.findAllByActiveTrue()).thenReturn(List.of(completed, pending));
        when(prices.findTopByStockOrderByTradingDateDesc(completed)).thenReturn(Optional.of(
                DailyPrice.builder().tradingDate(yesterday).build()));
        when(prices.findTopByStockOrderByTradingDateDesc(pending)).thenReturn(Optional.of(
                DailyPrice.builder().tradingDate(yesterday.minusDays(1)).build()));
        response(true, List.of(candle(yesterday)));

        service.loadDailyPrices(false);

        verify(client, never()).downloadHistoricalCandles("111", yesterday, yesterday);
        verify(client, times(1)).downloadHistoricalCandles("222", yesterday, yesterday);
        verify(prices, times(1)).saveAll(argThat(rows -> {
            var iterator = rows.iterator();
            return iterator.hasNext()
                    && "PENDING".equals(iterator.next().getStock().getSymbol())
                    && !iterator.hasNext();
        }));
    }
    @Test void fullSyncPreservesExistingRows() {
        response(true,List.of(candle(yesterday)));
        when(prices.findByStockAndTradingDate(stock,yesterday)).thenReturn(Optional.of(DailyPrice.builder().tradingDate(yesterday).build()));
        service.loadDailyPrices(true);
        verify(prices).saveAll(argThat(rows -> !rows.iterator().hasNext()));
    }
    @Test void afterCloseWithoutSourceFinalityRequestsOnlyPreviousSession() {
        response(true,List.of(candle(yesterday)));
        serviceAt("2026-09-24T12:00:00Z").loadDailyPrices(false);
        verify(client).downloadHistoricalCandles("123",yesterday,yesterday);
        verify(prices).saveAll(argThat(rows -> rows.iterator().next().getTradingDate().equals(yesterday)));
    }
    @Test void sourceConfirmedCompleteCurrentDayCanBeAppendedAfterClose() {
        var today=yesterday.plusDays(1);
        when(client.isDailySessionFinal("123",today)).thenReturn(true);
        response(true,List.of(candle(yesterday),candle(today)));
        serviceAt("2026-09-24T12:00:00Z").loadDailyPrices(false);
        verify(client).downloadHistoricalCandles("123",yesterday,today);
        verify(prices).saveAll(argThat(rows -> {
            var list=new ArrayList<DailyPrice>();rows.forEach(list::add);
            return list.size()==2 && list.getLast().getTradingDate().equals(today);
        }));
    }
    @Test void configuredAngelAdapterCannotClaimFinalityFromClockAlone() {
        var adapter=new AngelOneClient(null,null,null,null);
        org.assertj.core.api.Assertions.assertThat(adapter.isDailySessionFinal("123",yesterday.plusDays(1))).isFalse();
    }
    @Test void rejectsNonSessionRowsInsideRequestedRange() {
        when(prices.findTopByStockOrderByTradingDateDesc(stock)).thenReturn(Optional.of(
                DailyPrice.builder().tradingDate(LocalDate.of(2026,9,18)).build()));
        response(true,List.of(candle(LocalDate.of(2026,9,19))));
        service.loadDailyPrices(false);verify(prices,never()).saveAll(any());
    }
    @Test void selectsOneRefreshTargetForAllStocks() {
        Stock second = Stock.builder().symbol("TEST2").symbolToken("456").build();
        when(stocks.findAllByActiveTrue()).thenReturn(List.of(stock, second));
        when(prices.findTopByStockOrderByTradingDateDesc(any())).thenReturn(Optional.of(
                DailyPrice.builder().tradingDate(yesterday.minusDays(1)).build()));
        response(true, List.of(candle(yesterday)));

        CompletedNseSessionSelector selector = mock(CompletedNseSessionSelector.class);
        when(selector.select(any())).thenReturn(yesterday);
        DailyPriceService run = new DailyPriceService(client, stocks, prices, new CandleMapper(), calendar, selector);

        run.loadDailyPrices(false);

        verify(selector, times(1)).select(any());
        verify(client).downloadHistoricalCandles("123", yesterday, yesterday);
        verify(client).downloadHistoricalCandles("456", yesterday, yesterday);
    }

    @Test void refreshUsesOnlyOperationallyActiveStocks() {
        response(true, List.of(candle(yesterday)));
        service.loadDailyPrices(false);
        verify(stocks).findAllByActiveTrue();
        verify(stocks, never()).findAll();
    }


    private void partialDenial(boolean persistent) {
        service = spy(service);
        doNothing().when(service).pauseRetry(anyLong());
        var current = Stock.builder().symbol("CURRENT").symbolToken("456").build();
        when(stocks.findAllByActiveTrue()).thenReturn(List.of(current, stock));
        when(prices.findTopByStockOrderByTradingDateDesc(current)).thenReturn(Optional.of(
                DailyPrice.builder().tradingDate(yesterday).build()));
        var denied = new org.springframework.web.client.HttpClientErrorException(
                org.springframework.http.HttpStatus.FORBIDDEN);
        var stub = when(client.downloadHistoricalCandles("123", yesterday, yesterday)).thenThrow(denied);
        if (!persistent) {
            var ok = new AngelHistoricalCandleResponse();
            ok.setStatus(true);
            ok.setData(List.of(candle(yesterday)));
            stub.thenReturn(ok);
        }
        service.loadDailyPrices(false);
        verify(service).pauseRetry(15000);
        verify(client,times(2)).downloadHistoricalCandles("123", yesterday, yesterday);
        verifyNoMoreInteractions(client);
    }

    @Test void delayedRetryAppendsOnceWithFrozenDates() {
        partialDenial(false);
        verify(prices).saveAll(any());
    }

    @Test void persistentDenialStopsWithoutWriting() {
        partialDenial(true);
        verify(prices,never()).saveAll(any());
    }

    private void largeSweep(int deniedCount, boolean outage, boolean expired) throws Exception {
        service = spy(service);
        doNothing().when(service).pauseInitialSweep();
        doNothing().when(service).pauseRetry(anyLong());
        if (expired) doReturn(0L, Duration.ofMinutes(22).toNanos()).when(service).nanoTime();
        var universe = new ArrayList<Stock>();
        var ok = new AngelHistoricalCandleResponse();
        ok.setStatus(true);
        ok.setData(List.of(candle(yesterday)));
        var seen = new HashSet<String>();
        when(client.downloadHistoricalCandles(anyString(),eq(yesterday),eq(yesterday))).thenAnswer(call -> {
            String token = call.getArgument(0);
            if (!token.equals("good") && (outage || seen.add(token)))
                throw new org.springframework.web.client.HttpClientErrorException(org.springframework.http.HttpStatus.FORBIDDEN);
            return ok;
        });
        for (int i=0; i<=deniedCount; i++) {
            var item = Stock.builder().symbol("S"+i).symbolToken(i==0?"good":"T"+i).build();
            universe.add(item);
            when(prices.findTopByStockOrderByTradingDateDesc(item)).thenReturn(Optional.of(
                    DailyPrice.builder().tradingDate(yesterday.minusDays(1)).build()));
        }
        when(stocks.findAllByActiveTrue()).thenReturn(universe);
        service.loadDailyPrices(false);
        verify(client).downloadHistoricalCandles("good",yesterday,yesterday);
    }

    @Test void recoversAllSeventyWithoutRepeatingSuccess() throws Exception {
        largeSweep(70,false,false);
        verify(prices,times(71)).saveAll(any());
        verify(service,times(69)).pauseRetry(1500);
        verify(client,times(141)).downloadHistoricalCandles(any(),eq(yesterday),eq(yesterday));
    }

    @Test void sustainedDenialsStopAfterFiveRetryFailures() throws Exception {
        largeSweep(70,true,false);
        verify(client,times(76)).downloadHistoricalCandles(any(),any(),any());
        verify(prices).saveAll(any());
    }

    @Test void exhaustedRefreshBudgetSkipsRetries() throws Exception {
        largeSweep(70,false,true);
        verify(client,times(71)).downloadHistoricalCandles(any(),any(),any());
        verify(service,never()).pauseRetry(anyLong());
    }
}
