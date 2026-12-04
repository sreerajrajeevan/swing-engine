package com.sree.swingengine.paper;

import com.sree.swingengine.backtest.BacktestTrade;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaperGapReconciliationServiceTest {
    private static final LocalDate DAY = LocalDate.of(2026, 12, 3);

    @Test void waitingSignalCanOnlyBeRejectedWithoutAnyFillResult() {
        var update = new PaperExecutionService.Update(PaperSignalStatus.WAITING_FOR_ENTRY,
                PaperSignalStatus.UNAVAILABLE, null);
        assertThatCode(() -> PaperGapReconciliationService.requireSafeLifecycleUpdate(
                PaperSignalStatus.WAITING_FOR_ENTRY, update)).doesNotThrowAnyException();
    }

    @Test void waitingSignalCannotBeBackfilledAsFilled() {
        var fakeFill = new PaperExecutionService.Update(PaperSignalStatus.WAITING_FOR_ENTRY,
                PaperSignalStatus.FILLED, null);
        assertThatThrownBy(() -> PaperGapReconciliationService.requireSafeLifecycleUpdate(
                PaperSignalStatus.WAITING_FOR_ENTRY, fakeFill))
                .hasMessageContaining("REFUSED_ENTRY_BACKFILL");
    }

    @Test void existingOpenTradeMustRemainOpenOrExitByFrozenStopTargetOrTimeout() {
        var open = new PaperExecutionService.Update(PaperSignalStatus.FILLED,
                PaperSignalStatus.FILLED, filledResult());
        assertThatCode(() -> PaperGapReconciliationService.requireSafeLifecycleUpdate(
                PaperSignalStatus.FILLED, open)).doesNotThrowAnyException();
        var stopped = new PaperExecutionService.Update(PaperSignalStatus.FILLED,
                PaperSignalStatus.STOPPED, filledResult());
        assertThatCode(() -> PaperGapReconciliationService.requireSafeLifecycleUpdate(
                PaperSignalStatus.FILLED, stopped)).doesNotThrowAnyException();
    }

    @Test void filledPositionCannotDisappearWithoutSimulatorResult() {
        var update = new PaperExecutionService.Update(PaperSignalStatus.FILLED,
                PaperSignalStatus.TIMEOUT, null);
        assertThatThrownBy(() -> PaperGapReconciliationService.requireSafeLifecycleUpdate(
                PaperSignalStatus.FILLED, update))
                .hasMessageContaining("EXISTING_TRADE_STATE_INVALID");
    }

    private static BacktestTrade filledResult() {
        return new BacktestTrade("TEST", true, 100, 90, 120, 110, 100,
                DAY.minusDays(1), DAY, DAY, BacktestTrade.ExitReason.STOP,
                0, null, null, null, null, null, null, null, null, false);
    }
}
