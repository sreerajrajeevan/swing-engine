package com.sree.swingengine.market.integrity;

import com.sree.swingengine.entity.DailyIndicator;
import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.entity.Stock;
import com.sree.swingengine.market.indicator.IndicatorHistoryCalculator;
import com.sree.swingengine.repository.DailyIndicatorRepository;
import com.sree.swingengine.repository.DailyPriceRepository;
import com.sree.swingengine.repository.StockRepository;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class HistoricalIndicatorRebuildServiceTest {
    private final StockRepository stocks = mock(StockRepository.class);
    private final DailyPriceRepository prices = mock(DailyPriceRepository.class);
    private final DailyIndicatorRepository indicators = mock(DailyIndicatorRepository.class);
    private final IndicatorHistoryCalculator calculator = mock(IndicatorHistoryCalculator.class);
    private final Stock stock = Stock.builder().symbol("TEST").build();
    private final LocalDate start = LocalDate.of(2024, 1, 1);

    @Test void rebuildsAffectedHistoryThenRerunsWithoutChanges() {
        var source = List.of(price(0), price(1), price(2));
        var before = indicator(0, "10");
        var stale = indicator(1, "11");
        var expected = List.of(indicator(0, "10"), indicator(1, "20"), indicator(2, "30"));
        when(stocks.findAll()).thenReturn(List.of(stock));
        when(prices.findByStockOrderByTradingDateAsc(stock)).thenReturn(source);
        when(calculator.calculate(stock, source)).thenReturn(expected);
        when(indicators.findByStockOrderByTradingDateAsc(stock)).thenReturn(new ArrayList<>(List.of(before, stale)));

        var service = new HistoricalIndicatorRebuildService(stocks, prices, indicators, calculator);
        var first = service.rebuild(start.plusDays(1), start.plusDays(2));
        assertThat(first.rowsInserted()).isEqualTo(1);
        assertThat(first.rowsUpdated()).isEqualTo(1);
        assertThat(stale.getEma20()).isEqualByComparingTo("20.0000");

        var inserted = expected.get(2);
        when(indicators.findByStockOrderByTradingDateAsc(stock)).thenReturn(List.of(before, stale, inserted));
        var second = service.rebuild(start.plusDays(1), start.plusDays(2));
        assertThat(second.rowsInserted()).isZero();
        assertThat(second.rowsUpdated()).isZero();
        verify(indicators, times(1)).saveAll(any());
    }

    @Test void calculatorResultAtASessionDoesNotDependOnFutureRows() {
        var real = new IndicatorHistoryCalculator();
        var full = new ArrayList<DailyPrice>();
        for (int index = 0; index < 230; index++) full.add(price(index));
        var prefix = real.calculate(stock, full.subList(0, 210));
        var extended = real.calculate(stock, full);
        var a = prefix.get(209);
        var b = extended.get(209);
        assertThat(a).usingRecursiveComparison().ignoringFields("id", "stock").isEqualTo(b);
        assertThat(prefix.get(198).getEma200()).isNull();
        assertThat(prefix.get(199).getEma200()).isNotNull();
    }

    @Test void boundedRebuildDoesNotCalculateOrModifyProtectedRows() {
        var first=price(0);var last=price(1);var protectedPrice=price(2);
        var protectedIndicator=indicator(2,"999");
        when(stocks.findAll()).thenReturn(List.of(stock));
        when(prices.findByStockOrderByTradingDateAsc(stock)).thenReturn(List.of(first,last,protectedPrice));
        when(indicators.findByStockOrderByTradingDateAsc(stock)).thenReturn(List.of(protectedIndicator));
        when(calculator.calculate(stock,List.of(first,last))).thenReturn(List.of(indicator(0,"10"),indicator(1,"20")));
        var service=new HistoricalIndicatorRebuildService(stocks,prices,indicators,calculator);
        var result=service.rebuild(start,start,start.plusDays(1));
        assertThat(result.rowsInserted()).isEqualTo(2);
        assertThat(protectedIndicator.getEma20()).isEqualByComparingTo("999");
        verify(calculator).calculate(stock,List.of(first,last));
        verify(indicators).saveAll(argThat(rows -> {
            for(var row:rows) if(row.getTradingDate().isAfter(start.plusDays(1))) return false;
            return true;
        }));
    }

    private DailyPrice price(int offset) {
        var close = BigDecimal.valueOf(100L + offset);
        return DailyPrice.builder().stock(stock).tradingDate(start.plusDays(offset))
                .open(close).high(close.add(BigDecimal.ONE)).low(close.subtract(BigDecimal.ONE))
                .close(close).volume(1_000L + offset).build();
    }

    private DailyIndicator indicator(int offset, String ema20) {
        return DailyIndicator.builder().stock(stock).tradingDate(start.plusDays(offset))
                .ema20(new BigDecimal(ema20)).build();
    }
}
