package com.sree.swingengine.paper;

import com.sree.swingengine.market.calendar.NseTradingCalendar;
import com.sree.swingengine.ops.OpsStatusService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/** Last fail-closed operational gate before a prospective paper cycle can mutate its journal. */
@Component
public final class PaperAutomationGuard {
    private static final ZoneId NSE_ZONE = ZoneId.of("Asia/Kolkata");
    private static final LocalTime STRICT_OPEN_CUTOFF = LocalTime.of(9, 15);
    private final NseTradingCalendar calendar;
    private final Clock clock;

    @Autowired
    public PaperAutomationGuard(NseTradingCalendar calendar) {
        this(calendar, Clock.systemUTC());
    }

    PaperAutomationGuard(NseTradingCalendar calendar, Clock clock) {
        this.calendar = calendar;
        this.clock = clock;
    }

    public void requirePreOpenTradingSession() {
        var now = ZonedDateTime.now(clock).withZoneSameInstant(NSE_ZONE);
        if (!now.toLocalTime().isBefore(STRICT_OPEN_CUTOFF)) {
            throw new IllegalStateException("PAPER_CUTOFF: current Asia/Kolkata time is not strictly before 09:15");
        }
        try {
            var sessionDate = now.toLocalDate();
            if (!calendar.isTradingSession(sessionDate)) {
                throw new IllegalStateException("NSE_NON_TRADING_DAY: paper cycle is only allowed before an NSE session open");
            }
            var session = calendar.sessions().stream().filter(s -> s.date().equals(sessionDate)).findFirst().orElseThrow();
            if (session.type() != NseTradingCalendar.SessionType.NORMAL) {
                throw new IllegalStateException("NSE_SPECIAL_SESSION_UNSUPPORTED: official open time is not frozen for this session");
            }
            var previousDate = calendar.previousTradingSession(sessionDate);
            var previousSession = calendar.sessions().stream().filter(s -> s.date().equals(previousDate)).findFirst()
                    .orElseThrow(() -> new IllegalStateException("Previous NSE session is missing from the canonical calendar"));
            if (previousSession.type() != NseTradingCalendar.SessionType.NORMAL) {
                throw new IllegalStateException("NSE_PREVIOUS_SPECIAL_SESSION_UNSUPPORTED: the previous session has no frozen open-time policy");
            }
        } catch (IllegalArgumentException outsideCoverage) {
            throw new IllegalStateException("NSE_CALENDAR_UNAVAILABLE: current date is outside canonical calendar coverage", outsideCoverage);
        }
    }

    public void requireFreshCompletedSession(java.time.LocalDate target, OpsStatusService.Snapshot status) {
        if (target == null || status == null || !target.equals(status.latestSafeSession())
                || !target.equals(status.latestPrice()) || !target.equals(status.latestIndicator())) {
            throw new IllegalStateException("PAPER_DATA_STALE: price, indicator, and safe-session watermarks must all equal the selected completed session");
        }
        if (!status.staleSymbols().isEmpty() || !status.warnings().isEmpty()
                || status.duplicatePrices() != 0 || status.duplicateIndicators() != 0
                || status.futurePrices() != 0 || status.futureIndicators() != 0) {
            throw new IllegalStateException("PAPER_DATA_INTEGRITY: stale symbols, integrity warnings, duplicates, or future rows prevent paper execution");
        }
    }
}
