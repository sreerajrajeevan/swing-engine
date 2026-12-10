package com.sree.swingengine.paper;

import com.sree.swingengine.backtest.BacktestTrade;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

import static com.sree.swingengine.paper.PaperTestFixtures.n;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaperTradeTest {
    private static final LocalDate SIGNAL_DATE = LocalDate.of(2026, 9, 18);
    private static final LocalDate ENTRY_DATE = LocalDate.of(2026, 9, 21);

    @Test
    void frozenDecimalValuesRemainEqualWhenDatabaseAndReplayScalesDiffer() {
        var signal = PaperTestFixtures.signal(SIGNAL_DATE,
                com.sree.swingengine.analysis.planning.TradePlan.EntryMethod.RECOVERY_HIGH_STOP);
        var trade = PaperTrade.pending(signal, n("5"), n("5"), n("10"), 3, 20);

        trade.apply(result("100.0000", "100.0500"), null);

        assertThatCode(() -> trade.apply(result("100.00000000", "100.05000000"), null))
                .doesNotThrowAnyException();
        assertThat(trade.getRawEntryPrice()).isEqualByComparingTo("100");
        assertThat(trade.getActualEntryFill()).isEqualByComparingTo("100.05");
    }

    @Test
    void frozenDecimalValuesStillRejectARealPriceChange() {
        var signal = PaperTestFixtures.signal(SIGNAL_DATE,
                com.sree.swingengine.analysis.planning.TradePlan.EntryMethod.RECOVERY_HIGH_STOP);
        var trade = PaperTrade.pending(signal, n("5"), n("5"), n("10"), 3, 20);
        trade.apply(result("100.0000", "100.0500"), null);

        assertThatThrownBy(() -> trade.apply(result("100.01", "100.0600"), null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Immutable paper raw entry changed");
    }

    private static BacktestTrade result(String rawEntry, String entryFill) {
        var plan = PaperTestFixtures.plan(SIGNAL_DATE,
                com.sree.swingengine.analysis.planning.TradePlan.EntryMethod.RECOVERY_HIGH_STOP);
        return new BacktestTrade(plan, ENTRY_DATE, new BigDecimal(rawEntry), new BigDecimal(entryFill),
                null, null, null, BacktestTrade.ExitReason.DATA_END, 2,
                null, null, null, n("10"), null, "still open");
    }
}
