package com.sree.swingengine.paper;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PaperDailySummaryTest {
    @Test void reportIncludesDecisionRejectionsPortfolioStateAndJournalWatermark() {
        var date = LocalDate.of(2026, 11, 9);
        var summary = new PaperDailySummary(date, 494, 494, 0, 2, 1, 1, 2, 1, 0, 1, 0, 0, 2, 0, 0,
                1, new BigDecimal("90000.0000"), new BigDecimal("101000.0000"),
                new BigDecimal("1000.0000"), new BigDecimal("0.0000"), new BigDecimal("10000.0000"),
                Map.of("RISK_UNAVAILABLE", 3, "NO_ACTIONABLE_PLAN", 489), date);
        var report = summary.format();

        assertThat(report).contains("Evaluation session: 2026-11-09")
                .contains("Stocks scanned: 494")
                .contains("New actionable signals: 2 (BREAKOUT=1, PULLBACK=1)")
                .contains("Rejected by reason: NO_ACTIONABLE_PLAN=489, RISK_UNAVAILABLE=3")
                .contains("Available cash / equity: 90000.0000 / 101000.0000")
                .contains("Realized / unrealized P&L: 1000.0000 / 0.0000")
                .contains("Gross exposure: 10000.0000")
                .contains("Journal watermark: 2026-11-09");
    }
}
