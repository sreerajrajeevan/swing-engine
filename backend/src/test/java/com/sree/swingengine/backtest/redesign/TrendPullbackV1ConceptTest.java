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

class TrendPullbackV1ConceptTest {
    @Test void ema20CandidateUsesOnlyHistoryThroughSignal() {
        var history = fixture(); var signal = history.prices().get(29).getTradingDate();
        var before = TrendPullbackV1Concept.candidate(history, signal,
                TrendPullbackV1Concept.Concept.EMA20_CONTROLLED_RECOVERY);
        assertThat(before).isPresent();
        history.prices().add(price(signal.plusDays(1), "1", "2", ".5", "1", 1));
        history.indicators().add(indicator(signal.plusDays(1), "1", "1", "1", "1"));
        assertThat(TrendPullbackV1Concept.candidate(history, signal,
                TrendPullbackV1Concept.Concept.EMA20_CONTROLLED_RECOVERY)).isEqualTo(before);
    }

    @Test void brokenTrendAlignmentRejectsCandidate() {
        var history = fixture(); var signal = history.prices().get(29).getTradingDate();
        history.indicators().get(29).setEma200(n("200"));
        assertThat(TrendPullbackV1Concept.candidate(history, signal,
                TrendPullbackV1Concept.Concept.EMA20_CONTROLLED_RECOVERY)).isEmpty();
    }

    private static BacktestEngine.History fixture() {
        var stock = Stock.builder().symbol("TEST").active(true).build();
        var prices = new ArrayList<DailyPrice>(); var indicators = new ArrayList<DailyIndicator>();
        LocalDate start = LocalDate.of(2024, 1, 1);
        for (int i = 0; i < 30; i++) {
            var date = start.plusDays(i); double ema20 = 104 + i * .15; double ema50 = 98 + i * .10;
            prices.add(price(date, "108", "110", "107", "109", 1000));
            indicators.add(indicator(date, Double.toString(ema20), Double.toString(ema50), "80", "2"));
        }
        prices.set(23, price(start.plusDays(23), "110", "112", "109", "111", 1200));
        prices.set(24, price(start.plusDays(24), "110", "111", "109", "109.5", 900));
        prices.set(25, price(start.plusDays(25), "109", "110", "108", "108.5", 800));
        prices.set(26, price(start.plusDays(26), "108.5", "109.5", "108.2", "109", 750));
        prices.set(27, price(start.plusDays(27), "109", "110", "108.5", "109.4", 700));
        prices.set(28, price(start.plusDays(28), "109.4", "110", "108.8", "109.6", 700));
        prices.set(29, price(start.plusDays(29), "109.5", "112", "109", "111.5", 1100));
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
