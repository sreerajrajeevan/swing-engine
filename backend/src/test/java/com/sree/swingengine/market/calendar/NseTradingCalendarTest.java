package com.sree.swingengine.market.calendar;

import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static org.assertj.core.api.Assertions.*;

class NseTradingCalendarTest {
    final NseTradingCalendar calendar=NseTradingCalendar.loadDefault();

    @Test void recognizesWeekendsHolidaysAndOfficialSpecialWeekendSession() {
        assertThat(calendar.coverageStart()).isEqualTo(LocalDate.of(2022,1,3));
        assertThat(calendar.tradingSessionsBetween(LocalDate.of(2024,1,1),LocalDate.of(2024,12,31))).hasSize(249);
        assertThat(calendar.tradingSessionsBetween(LocalDate.of(2024,1,1),LocalDate.of(2024,7,9))).hasSize(130);
        assertThat(calendar.isTradingSession(LocalDate.of(2024,1,20))).isTrue();
        assertThat(calendar.isTradingSession(LocalDate.of(2024,3,2))).isTrue();
        assertThat(calendar.isTradingSession(LocalDate.of(2024,5,18))).isTrue();
        assertThat(calendar.isTradingSession(LocalDate.of(2024,5,20))).isFalse();
        assertThat(calendar.isTradingSession(LocalDate.of(2024,11,1))).isTrue();
        assertThat(calendar.isTradingSession(LocalDate.of(2024,1,22))).isFalse();
        assertThat(calendar.isTradingSession(LocalDate.of(2024,11,20))).isFalse();
        assertThat(calendar.isTradingSession(LocalDate.of(2025,7,12))).isFalse();
        assertThat(calendar.isTradingSession(LocalDate.of(2025,8,15))).isFalse();
        assertThat(calendar.isTradingSession(LocalDate.of(2026,2,1))).isTrue();
        assertThat(calendar.previousTradingSession(LocalDate.of(2025,8,18))).isEqualTo(LocalDate.of(2025,8,14));
        assertThat(calendar.nextTradingSession(LocalDate.of(2025,8,15))).isEqualTo(LocalDate.of(2025,8,18));
    }

    @Test void includesAuthoritative2022HolidaysAndMuhurat() {
        assertThat(calendar.tradingSessionsBetween(LocalDate.of(2022,1,3),LocalDate.of(2022,12,30))).hasSize(248);
        assertThat(calendar.isTradingSession(LocalDate.of(2022,1,26))).isFalse();
        assertThat(calendar.isTradingSession(LocalDate.of(2022,3,18))).isFalse();
        assertThat(calendar.isTradingSession(LocalDate.of(2022,10,24))).isTrue();
        assertThat(calendar.sessions().stream().filter(s -> s.date().equals(LocalDate.of(2022,10,24))).findFirst().orElseThrow().type())
                .isEqualTo(NseTradingCalendar.SessionType.SPECIAL);
        assertThat(calendar.isTradingSession(LocalDate.of(2022,10,26))).isFalse();
    }

    @Test void includesAuthoritative2023HolidayAmendmentAndMuhurat() {
        assertThat(calendar.tradingSessionsBetween(LocalDate.of(2023,1,2),LocalDate.of(2023,12,29))).hasSize(246);
        assertThat(calendar.isTradingSession(LocalDate.of(2023,6,28))).isTrue();
        assertThat(calendar.isTradingSession(LocalDate.of(2023,6,29))).isFalse();
        assertThat(calendar.isTradingSession(LocalDate.of(2023,11,12))).isTrue();
        assertThat(calendar.isTradingSession(LocalDate.of(2023,11,14))).isFalse();
    }

    @Test void longCalendarGapWithNoMissedSessionIsFresh() {
        var first=LocalDate.of(2026,1,1);var next=first.plusDays(10);
        var custom=new NseTradingCalendar(List.of(session(first),session(next)));
        assertThat(custom.isLatestExpectedSession(first,next.minusDays(1))).isTrue();
        assertThat(custom.sessionDistance(first,next.minusDays(1))).isZero();
        assertThat(custom.isLatestExpectedSession(first,next)).isFalse();
    }

    @Test void auditDetectsStoredNonSessionAndPerSymbolMissingSessions() {
        var first=LocalDate.of(2026,1,1);var second=LocalDate.of(2026,1,5);var third=LocalDate.of(2026,1,6);
        var custom=new NseTradingCalendar(List.of(session(first),session(second),session(third)));
        var weekend=LocalDate.of(2026,1,3);
        var audit=TradingCalendarAudit.audit(custom,first,third,Set.of(first,second,third,weekend),
                Map.of("FULL",Set.of(first,second,third),"MISSING",Set.of(first,third)));
        assertThat(audit.extraUnion()).containsExactly(weekend);
        assertThat(audit.missingUnion()).isEmpty();
        assertThat(audit.bySymbol().get("MISSING").internalMissing()).isEqualTo(1);
    }

    @Test void defaultImportIsIdempotentAndRejectsDuplicateRows() {
        assertThat(NseTradingCalendar.loadDefault().sessions()).isEqualTo(NseTradingCalendar.loadDefault().sessions());
        assertThatThrownBy(() -> new NseTradingCalendar(List.of(session(LocalDate.of(2026,1,1)),
                session(LocalDate.of(2026,1,1))))).isInstanceOf(IllegalArgumentException.class);
    }

    private NseTradingCalendar.Session session(LocalDate date) {
        return new NseTradingCalendar.Session(date,NseTradingCalendar.SessionType.NORMAL,"official-test-source");
    }
}
