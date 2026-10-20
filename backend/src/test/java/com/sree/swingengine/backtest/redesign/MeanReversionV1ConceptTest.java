package com.sree.swingengine.backtest.redesign;

import com.sree.swingengine.backtest.BacktestEngine;
import com.sree.swingengine.entity.DailyIndicator;
import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.entity.Stock;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;

import static org.assertj.core.api.Assertions.assertThat;

class MeanReversionV1ConceptTest {
    @Test void exhaustionRecoveryUsesNoFutureRows() {
        var history = fixture(); var signal = history.prices().getLast().getTradingDate();
        var before = MeanReversionV1Concept.candidate(history, signal,
                MeanReversionV1Concept.Concept.ATR_CAPITULATION_RECOVERY);
        assertThat(before).isPresent();
        history.prices().add(price(signal.plusDays(1), "1", "2", ".5", "1", 1));
        history.indicators().add(indicator(signal.plusDays(1), "1", "1", "1", "1", "1", "1"));
        assertThat(MeanReversionV1Concept.candidate(history, signal,
                MeanReversionV1Concept.Concept.ATR_CAPITULATION_RECOVERY)).isEqualTo(before);
    }

    @Test void unhealthyLongTermRegimeRejectsRecovery() {
        var history = fixture(); var signal = history.prices().getLast().getTradingDate();
        history.indicators().getLast().setEma200(n("100"));
        assertThat(MeanReversionV1Concept.candidate(history, signal,
                MeanReversionV1Concept.Concept.ATR_CAPITULATION_RECOVERY)).isEmpty();
    }

    private static BacktestEngine.History fixture() {
        var stock = Stock.builder().symbol("TEST").active(true).build();
        var prices = new ArrayList<DailyPrice>(); var indicators = new ArrayList<DailyIndicator>();
        LocalDate start = LocalDate.of(2024, 1, 1);
        for (int i = 0; i < 30; i++) {
            var date = start.plusDays(i);
            prices.add(price(date, "101", "102", "99", "100", 1000));
            indicators.add(indicator(date, "100", Double.toString(87 + i * .1), "80", "2", "95", "1000"));
        }
        prices.set(26, price(start.plusDays(26), "101", "102", "99", "100", 1000));
        prices.set(27, price(start.plusDays(27), "99", "100", "97", "98", 1200));
        prices.set(28, price(start.plusDays(28), "97", "98", "93", "94", 2000));
        prices.set(29, price(start.plusDays(29), "94", "99", "93.5", "98.5", 1000));
        return new BacktestEngine.History(stock, prices, indicators);
    }
    private static DailyPrice price(LocalDate date, String open, String high, String low, String close, long volume) {
        return DailyPrice.builder().tradingDate(date).open(n(open)).high(n(high)).low(n(low)).close(n(close)).volume(volume).build();
    }
    private static DailyIndicator indicator(LocalDate date, String e20, String e50, String e200,
                                            String atr, String lower, String volumeSma) {
        return DailyIndicator.builder().tradingDate(date).ema20(n(e20)).ema50(n(e50)).ema200(n(e200))
                .atr14(n(atr)).bbLower(n(lower)).volumeSma20(n(volumeSma)).build();
    }
    private static BigDecimal n(String value) { return new BigDecimal(value); }
}
