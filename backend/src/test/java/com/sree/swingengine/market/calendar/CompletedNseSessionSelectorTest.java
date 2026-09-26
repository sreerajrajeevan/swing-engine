package com.sree.swingengine.market.calendar;

import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.function.Predicate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class CompletedNseSessionSelectorTest {
    final NseTradingCalendar calendar = NseTradingCalendar.loadDefault();
    CompletedNseSessionSelector at(String instant, ZoneId zone) {
        return new CompletedNseSessionSelector(calendar, Clock.fixed(Instant.parse(instant),zone));
    }
    CompletedNseSessionSelector at(String instant) { return at(instant, ZoneOffset.UTC); }
    @Test void weekdayBeforeCloseDoesNotAskSource() {
        Predicate<LocalDate> source=mock(Predicate.class);
        assertThat(at("2026-09-24T09:00:00Z").select(source)).isEqualTo("2026-09-23");
        verifyNoInteractions(source);
    }
    @Test void publicationBufferStillRequiresPreviousSession() {
        assertThat(at("2026-09-24T10:29:59Z").select(d->true)).isEqualTo("2026-09-23");
    }
    @Test void afterBufferRequiresSourceFinalityAndAvailability() {
        var selector=at("2026-09-24T10:30:00Z");
        assertThat(selector.select(d->false)).isEqualTo("2026-09-23");
        assertThat(selector.select(d->{throw new IllegalStateException("source unavailable");})).isEqualTo("2026-09-23");
        assertThat(selector.select(d->d.equals(LocalDate.parse("2026-09-24")))).isEqualTo("2026-09-24");
    }
    @Test void holidayUsesCanonicalPreviousSession() {
        assertThat(at("2025-08-15T15:00:00Z").select(d->{throw new AssertionError();})).isEqualTo("2025-08-14");
    }
    @Test void ordinaryWeekendUsesFriday() {
        assertThat(at("2026-09-26T15:00:00Z").select(d->{throw new AssertionError();})).isEqualTo("2026-09-25");
    }
    @Test void specialSundayIsNotTreatedAsOrdinaryWeekendAndUnknownHoursFailClosed() {
        assertThat(calendar.isTradingSession(LocalDate.parse("2026-02-01"))).isTrue();
        assertThat(at("2026-02-01T15:00:00Z").select(d->{throw new AssertionError();})).isEqualTo("2026-01-30");
        // Monday before close must select the official Sunday session, not Friday.
        assertThat(at("2026-02-02T04:00:00Z").select(d->false)).isEqualTo("2026-02-01");
    }
    @Test void sameInstantHasSameResultRegardlessOfClockZoneAndNeverSelectsFuture() {
        var instant="2026-09-24T18:45:00Z"; // September 25, 00:15 IST
        assertThat(at(instant,ZoneId.of("America/New_York")).select(d->true))
                .isEqualTo(at(instant,ZoneId.of("Asia/Kolkata")).select(d->true)).isEqualTo("2026-09-24");
    }
    @Test void datesOutsideCanonicalCoverageFailClosed() {
        assertThatThrownBy(()->at("2027-01-04T15:00:00Z").select(d->true)).isInstanceOf(IllegalArgumentException.class);
    }
}
