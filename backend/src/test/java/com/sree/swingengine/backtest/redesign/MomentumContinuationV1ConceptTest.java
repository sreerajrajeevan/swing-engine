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

class MomentumContinuationV1ConceptTest {
    @Test void fastFlagIsCausalAndIgnoresFutureMutation() {
        var history = fixture(); var signal = history.prices().getLast().getTradingDate();
        var before = MomentumContinuationV1Concept.candidate(history, signal,
                MomentumContinuationV1Concept.Concept.FAST_FLAG_5X3);
        assertThat(before).isPresent();
        history.prices().add(price(signal.plusDays(1), "1", "2", ".5", "1", 1));
        history.indicators().add(indicator(signal.plusDays(1), "1", "1", "1", "1"));
        assertThat(MomentumContinuationV1Concept.candidate(history, signal,
                MomentumContinuationV1Concept.Concept.FAST_FLAG_5X3)).isEqualTo(before);
    }

    @Test void overextendedConfirmationIsRejected() {
        var history = fixture(); var signal = history.prices().getLast().getTradingDate();
        history.prices().getLast().setClose(n("120")); history.prices().getLast().setHigh(n("121"));
        assertThat(MomentumContinuationV1Concept.candidate(history, signal,
                MomentumContinuationV1Concept.Concept.FAST_FLAG_5X3)).isEmpty();
    }

    private static BacktestEngine.History fixture() {
        var stock = Stock.builder().symbol("TEST").active(true).build();
        var prices = new ArrayList<DailyPrice>(); var indicators = new ArrayList<DailyIndicator>();
        LocalDate start = LocalDate.of(2024, 1, 1);
        for (int i = 0; i < 30; i++) {
            var date = start.plusDays(i);
            prices.add(price(date, "100", "102", "99", "101", 1000));
            indicators.add(indicator(date, Double.toString(98 + i * .15),
                    Double.toString(94 + i * .10), "80", "2"));
        }
        prices.set(20, price(start.plusDays(20), "100", "101", "99.5", "100", 1500));
        prices.set(21, price(start.plusDays(21), "101", "102", "100.5", "101.5", 1500));
        prices.set(22, price(start.plusDays(22), "102", "103", "101.5", "102.5", 1500));
        prices.set(23, price(start.plusDays(23), "103", "104", "102.5", "103.5", 1500));
        prices.set(24, price(start.plusDays(24), "104", "105", "103.5", "104.5", 1500));
        prices.set(25, price(start.plusDays(25), "105", "106", "104.5", "105", 1500));
        prices.set(26, price(start.plusDays(26), "105", "106", "104.5", "105.2", 700));
        prices.set(27, price(start.plusDays(27), "105.2", "106", "104.8", "105.4", 700));
        prices.set(28, price(start.plusDays(28), "105.3", "106", "104.7", "105.5", 700));
        prices.set(29, price(start.plusDays(29), "105.5", "108", "105", "107.2", 1200));
        return new BacktestEngine.History(stock, prices, indicators);
    }
    private static DailyPrice price(LocalDate date, String open, String high, String low, String close, long volume) {
        return DailyPrice.builder().tradingDate(date).open(n(open)).high(n(high)).low(n(low)).close(n(close)).volume(volume).build();
    }
    private static DailyIndicator indicator(LocalDate date, String e20, String e50, String e200, String atr) {
        return DailyIndicator.builder().tradingDate(date).ema20(n(e20)).ema50(n(e50)).ema200(n(e200)).atr14(n(atr)).build();
    }
    private static BigDecimal n(String value) { return new BigDecimal(value); }
}
