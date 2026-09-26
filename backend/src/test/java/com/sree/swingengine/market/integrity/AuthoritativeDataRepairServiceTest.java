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
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class AuthoritativeDataRepairServiceTest {
    @Test void appliesExactOfficialRepairRebuildsAffectedIndicatorsAndIsIdempotent() {
        var stocks=mock(StockRepository.class);var prices=mock(DailyPriceRepository.class);
        var indicators=mock(DailyIndicatorRepository.class);var calculator=mock(IndicatorHistoryCalculator.class);
        var stock=Stock.builder().symbol("HEG").build();var date=LocalDate.parse("2026-08-05");
        var price=DailyPrice.builder().stock(stock).tradingDate(date).open(n("242.3600")).high(n("249.2000"))
                .low(n("240.6700")).close(n("244.9900")).volume(8895635L).build();
        var persisted=DailyIndicator.builder().stock(stock).tradingDate(date).atr14(n("2")).build();
        var rebuilt=DailyIndicator.builder().stock(stock).tradingDate(date).atr14(n("3")).build();
        when(stocks.findBySymbol("HEG")).thenReturn(Optional.of(stock));
        when(prices.findByStockAndTradingDate(stock,date)).thenReturn(Optional.of(price));
        when(prices.findByStockOrderByTradingDateAsc(stock)).thenReturn(List.of(price));
        when(indicators.findByStockOrderByTradingDateAsc(stock)).thenReturn(List.of(persisted));
        when(calculator.calculate(stock,List.of(price))).thenReturn(List.of(rebuilt));
        var service=new AuthoritativeDataRepairService(stocks,prices,indicators,calculator);

        var repair=new AuthoritativeDataRepairService.Repair("HEG",date,n("242.3600"),n("249.2000"),
                n("240.6700"),n("244.9900"),8895635L,n("678.8500"),n("698.0000"),
                n("674.1000"),n("686.2000"),3175922L,"official");
        assertThat(service.apply(List.of(repair))).isEqualTo(new AuthoritativeDataRepairService.Result(1,1,1));
        assertThat(price.getOpen()).isEqualByComparingTo("678.8500");
        assertThat(price.getClose()).isEqualByComparingTo("686.2000");
        assertThat(price.getVolume()).isEqualTo(3175922L);
        assertThat(persisted.getAtr14()).isEqualByComparingTo("3.0000000000");

        assertThat(service.apply(List.of(repair))).isEqualTo(new AuthoritativeDataRepairService.Result(1,0,0));
        verify(prices,times(1)).save(price);
        verify(indicators,times(1)).saveAll(List.of(persisted));
    }

    private static BigDecimal n(String value) { return new BigDecimal(value); }
}
