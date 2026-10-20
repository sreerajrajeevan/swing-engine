package com.sree.swingengine.backtest.redesign;

import com.sree.swingengine.backtest.BacktestConfig;
import com.sree.swingengine.backtest.BacktestEngine;
import com.sree.swingengine.market.calendar.NseTradingCalendar;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** Locked pre-2025-07-01 V4 research folds. Historical holdout access is intentionally absent. */
public final class NewHistoricalV4Protocol {
    private NewHistoricalV4Protocol() {}

    public enum Fold { DEVELOPMENT, FORWARD }

    public record Window(Fold fold, List<LocalDate> sessions) {
        public Window {
            java.util.Objects.requireNonNull(fold);
            sessions = List.copyOf(sessions);
            LocalDate start = fold == Fold.DEVELOPMENT ? LocalDate.of(2025,1,2) : LocalDate.of(2025,3,28);
            LocalDate end = fold == Fold.DEVELOPMENT ? LocalDate.of(2025,3,27) : LocalDate.of(2025,5,16);
            if (!sessions.equals(NseTradingCalendar.loadDefault().tradingSessionsBetween(start,end)))
                throw new IllegalArgumentException("Custom V4 fold boundaries are prohibited");
        }
        public LocalDate start() { return sessions.getFirst(); }
        public LocalDate end() { return sessions.getLast(); }
        public BacktestConfig config() {
            return BacktestConfig.defaults(start(), end(), new BacktestConfig.Costs(
                    true, new BigDecimal("5"), new BigDecimal("5"), new BigDecimal("10")));
        }
    }

    public static Window development() {
        return checked(Fold.DEVELOPMENT, LocalDate.of(2025, 1, 2), LocalDate.of(2025, 3, 27), 60);
    }

    static Window forward() {
        return checked(Fold.FORWARD, LocalDate.of(2025, 3, 28), LocalDate.of(2025, 5, 16), 31);
    }

    static List<LocalDate> sealedHoldoutSessionsForBoundaryTestOnly() {
        return NseTradingCalendar.loadDefault().tradingSessionsBetween(
                LocalDate.of(2025, 5, 19), LocalDate.of(2025, 6, 30));
    }

    public static void requireBoundedHistory(Window window, BacktestEngine.History history) {
        if (window.fold() != Fold.DEVELOPMENT)
            throw new IllegalStateException("Forward remains locked: no V4 candidate selected");
        if (history.prices().stream().anyMatch(p -> p.getTradingDate().isAfter(window.end()))
                || history.indicators().stream().anyMatch(i -> i.getTradingDate().isAfter(window.end()))) {
            throw new IllegalArgumentException("History exceeds authorized V4 fold");
        }
    }

    private static Window checked(Fold fold, LocalDate start, LocalDate end, int expectedSessions) {
        var sessions = NseTradingCalendar.loadDefault().tradingSessionsBetween(start, end);
        var window = new Window(fold, sessions);
        if (sessions.size() != expectedSessions || !window.start().equals(start) || !window.end().equals(end)) {
            throw new IllegalStateException("Frozen new historical split changed");
        }
        return window;
    }
}
