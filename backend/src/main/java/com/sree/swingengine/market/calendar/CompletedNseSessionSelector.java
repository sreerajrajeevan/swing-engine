package com.sree.swingengine.market.calendar;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import java.time.*;
import java.util.function.Predicate;

/** Time eligibility is not proof of provider finality. Unknown special-session hours fail closed. */
@Component
public final class CompletedNseSessionSelector {
    public static final ZoneId NSE_ZONE = ZoneId.of("Asia/Kolkata");
    // Normal close is 15:30 IST; allow a conservative 30-minute publication buffer.
    private static final LocalTime SAFE_NORMAL_TIME = LocalTime.of(16, 0);
    private final NseTradingCalendar calendar;
    private final Clock clock;

    @Autowired
    public CompletedNseSessionSelector(NseTradingCalendar calendar) {
        this(calendar, Clock.systemUTC());
    }
    public CompletedNseSessionSelector(NseTradingCalendar calendar, Clock clock) {
        this.calendar = calendar;
        this.clock = clock;
    }
    public LocalDate select(Predicate<LocalDate> sourceConfirmsFinalCandle) {
        var now = ZonedDateTime.now(clock).withZoneSameInstant(NSE_ZONE);
        var today = now.toLocalDate();
        var latest = calendar.latestSessionOnOrBefore(today);
        if (!latest.equals(today)) return latest;
        var previous = calendar.previousTradingSession(today);
        var session = calendar.sessions().stream().filter(s -> s.date().equals(today)).findFirst().orElseThrow();
        // The calendar currently records dates/types, not special-session closing times.
        if (session.type() != NseTradingCalendar.SessionType.NORMAL
                || now.toLocalTime().isBefore(SAFE_NORMAL_TIME)) return previous;
        try {
            return sourceConfirmsFinalCandle.test(today) ? today : previous;
        } catch (RuntimeException unavailable) {
            return previous;
        }
    }
}
