package com.sree.swingengine.backtest.redesign;

import com.sree.swingengine.backtest.BacktestEngine;
import com.sree.swingengine.entity.DailyIndicator;
import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.entity.Stock;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NewHistoricalV4ProtocolTest {
    @Test void locksExactDevelopmentForwardAndSealedHoldoutBoundaries() {
        var development = NewHistoricalV4Protocol.development();
        var forward = NewHistoricalV4Protocol.forward();
        var holdout = NewHistoricalV4Protocol.sealedHoldoutSessionsForBoundaryTestOnly();

        assertThat(development.start()).isEqualTo("2025-01-02");
        assertThat(development.end()).isEqualTo("2025-03-27");
        assertThat(development.sessions()).hasSize(60);
        assertThat(forward.start()).isEqualTo("2025-03-28");
        assertThat(forward.end()).isEqualTo("2025-05-16");
        assertThat(forward.sessions()).hasSize(31);
        assertThat(holdout.getFirst()).isEqualTo("2025-05-19");
        assertThat(holdout.getLast()).isEqualTo("2025-06-30");
        assertThat(holdout).hasSize(31);
        assertThat(development.sessions()).doesNotContainAnyElementsOf(forward.sessions());
        assertThat(development.sessions()).doesNotContainAnyElementsOf(holdout);
        assertThat(forward.sessions()).doesNotContainAnyElementsOf(holdout);
    }

    @Test void rejectsRowsAfterAuthorizedFold() {
        var window = NewHistoricalV4Protocol.development();
        var prices = new ArrayList<DailyPrice>();
        prices.add(DailyPrice.builder().tradingDate(window.end()).build());
        var indicators = new ArrayList<DailyIndicator>();
        indicators.add(DailyIndicator.builder().tradingDate(window.end()).build());
        var history = new BacktestEngine.History(Stock.builder().symbol("TEST").build(), prices, indicators);
        NewHistoricalV4Protocol.requireBoundedHistory(window, history);

        prices.add(DailyPrice.builder().tradingDate(window.end().plusDays(1)).build());
        assertThatThrownBy(() -> NewHistoricalV4Protocol.requireBoundedHistory(window, history))
                .hasMessageContaining("exceeds authorized V4 fold");
    }


    @Test void cannotConstructCustomDatesOrUseForwardHistoryWithoutSelection() {
        var dev=NewHistoricalV4Protocol.development();
        assertThatThrownBy(()->new NewHistoricalV4Protocol.Window(NewHistoricalV4Protocol.Fold.DEVELOPMENT,
                dev.sessions().subList(1,dev.sessions().size()))).hasMessageContaining("prohibited");
        var h=new BacktestEngine.History(Stock.builder().symbol("TEST").build(),java.util.List.of(),java.util.List.of());
        assertThatThrownBy(()->NewHistoricalV4Protocol.requireBoundedHistory(NewHistoricalV4Protocol.forward(),h))
                .hasMessageContaining("Forward remains locked");
    }
}
