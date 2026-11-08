package com.sree.swingengine.paper;

import com.sree.swingengine.market.calendar.NseTradingCalendar;
import com.sree.swingengine.ops.OpsStatusService;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatCode;

class PaperAutomationGuardTest {
    private static final LocalDate TUESDAY = LocalDate.of(2026, 10, 20);
    private static final LocalDate PREVIOUS = LocalDate.of(2026, 10, 19);

    @Test void allowsOnlyBefore0915OnCanonicalNseSession() {
        var guard = guard("2026-10-20T03:44:59Z"); // 09:14:59 Asia/Kolkata
        assertThatCode(guard::requirePreOpenTradingSession).doesNotThrowAnyException();
    }

    @Test void rejectsAtTheStrict0915Cutoff() {
        var guard = guard("2026-10-20T03:45:00Z"); // exactly 09:15 Asia/Kolkata
        assertThatThrownBy(guard::requirePreOpenTradingSession).hasMessageContaining("PAPER_CUTOFF");
    }

    @Test void rejectsNseHolidayOrWeekend() {
        var holidayGuard = guard("2026-10-21T02:00:00Z"); // within calendar range, absent session
        assertThatThrownBy(holidayGuard::requirePreOpenTradingSession).hasMessageContaining("NSE_NON_TRADING_DAY");
        var weekendGuard = guard("2026-10-24T02:00:00Z");
        assertThatThrownBy(weekendGuard::requirePreOpenTradingSession).hasMessageContaining("NSE_NON_TRADING_DAY");
    }

    @Test void rejectsSpecialSessionWithoutFrozenOpenTime() {
        var calendar = new NseTradingCalendar(List.of(
                new NseTradingCalendar.Session(PREVIOUS, NseTradingCalendar.SessionType.NORMAL, "test"),
                new NseTradingCalendar.Session(TUESDAY, NseTradingCalendar.SessionType.SPECIAL, "test")
        ));
        var guard = new PaperAutomationGuard(calendar, Clock.fixed(Instant.parse("2026-10-20T03:00:00Z"), ZoneOffset.UTC));
        assertThatThrownBy(guard::requirePreOpenTradingSession).hasMessageContaining("NSE_SPECIAL_SESSION_UNSUPPORTED");
    }

    @Test void blocksMorningAfterUnsupportedMuhuratButAllowsNextNormalSession() {
        var sessions = List.of(
                new NseTradingCalendar.Session(LocalDate.of(2026, 11, 6), NseTradingCalendar.SessionType.NORMAL, "test"),
                new NseTradingCalendar.Session(LocalDate.of(2026, 11, 8), NseTradingCalendar.SessionType.SPECIAL, "test"),
                new NseTradingCalendar.Session(LocalDate.of(2026, 11, 9), NseTradingCalendar.SessionType.NORMAL, "test"),
                new NseTradingCalendar.Session(LocalDate.of(2026, 11, 11), NseTradingCalendar.SessionType.NORMAL, "test")
        );
        var monday = new PaperAutomationGuard(sessionsCalendar(sessions),
                Clock.fixed(Instant.parse("2026-11-09T03:00:00Z"), ZoneOffset.UTC));
        assertThatThrownBy(monday::requirePreOpenTradingSession)
                .hasMessageContaining("NSE_PREVIOUS_SPECIAL_SESSION_UNSUPPORTED");

        var wednesday = new PaperAutomationGuard(sessionsCalendar(sessions),
                Clock.fixed(Instant.parse("2026-11-11T03:00:00Z"), ZoneOffset.UTC));
        assertThatCode(wednesday::requirePreOpenTradingSession).doesNotThrowAnyException();
    }

    @Test void requiresPriceIndicatorAndSessionWatermarksToMatchWithNoWarnings() {
        var guard = guard("2026-10-20T03:00:00Z");
        assertThatCode(() -> guard.requireFreshCompletedSession(PREVIOUS, snapshot(PREVIOUS, PREVIOUS, PREVIOUS, List.of(), List.of())))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> guard.requireFreshCompletedSession(PREVIOUS, snapshot(PREVIOUS, PREVIOUS.minusDays(1), PREVIOUS,
                List.of(), List.of()))).hasMessageContaining("PAPER_DATA_STALE");
        assertThatThrownBy(() -> guard.requireFreshCompletedSession(PREVIOUS, snapshot(PREVIOUS, PREVIOUS, PREVIOUS,
                List.of(new OpsStatusService.StaleSymbol("JBCHEPHARM", PREVIOUS.minusDays(1), 1)), List.of())))
                .hasMessageContaining("PAPER_DATA_INTEGRITY");
    }

    private static NseTradingCalendar sessionsCalendar(List<NseTradingCalendar.Session> sessions) {
        return new NseTradingCalendar(sessions);
    }

    private static PaperAutomationGuard guard(String instant) {
        var calendar = new NseTradingCalendar(List.of(
                new NseTradingCalendar.Session(LocalDate.of(2026, 10, 19), NseTradingCalendar.SessionType.NORMAL, "test"),
                new NseTradingCalendar.Session(TUESDAY, NseTradingCalendar.SessionType.NORMAL, "test"),
                new NseTradingCalendar.Session(LocalDate.of(2026, 10, 22), NseTradingCalendar.SessionType.NORMAL, "test"),
                new NseTradingCalendar.Session(LocalDate.of(2026, 10, 23), NseTradingCalendar.SessionType.NORMAL, "test"),
                new NseTradingCalendar.Session(LocalDate.of(2026, 10, 26), NseTradingCalendar.SessionType.NORMAL, "test")
        ));
        return new PaperAutomationGuard(calendar, Clock.fixed(Instant.parse(instant), ZoneOffset.UTC));
    }

    private static OpsStatusService.Snapshot snapshot(LocalDate safe, LocalDate price, LocalDate indicator,
                                                       List<OpsStatusService.StaleSymbol> stale, List<String> warnings) {
        return new OpsStatusService.Snapshot(price, indicator, safe, null, null, false,
                0, 0, 0, 0, 0, 0, 0, LocalDate.of(2022, 1, 1), LocalDate.of(2026, 12, 31), stale, List.of(), warnings);
    }
}
