package com.sree.swingengine.paper;

import com.sree.swingengine.analysis.planning.TradePlan;
import com.sree.swingengine.market.calendar.NseTradingCalendar;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneId;
import static com.sree.swingengine.paper.PaperTestFixtures.*;
import static org.assertj.core.api.Assertions.*;

class PaperEntryTimingGuardTest {
    private final NseTradingCalendar calendar=NseTradingCalendar.loadDefault();
    private final PaperEntryTimingGuard guard=new PaperEntryTimingGuard(calendar);

    @Test void mondayEveningSignalCanUseTuesdayOpen(){
        var monday=LocalDate.of(2026,10,5);var tuesday=calendar.nextTradingSession(monday);
        var signal=signal(monday,TradePlan.EntryMethod.RECOVERY_HIGH_STOP,
                monday.atTime(18,0).atZone(ZoneId.of("Asia/Kolkata")).toInstant(),true);
        assertThat(tuesday).isEqualTo(LocalDate.of(2026,10,6));
        assertThat(guard.rejectionReason(signal,tuesday,monday,3)).isNull();
        assertThat(guard.proposedEntryRejection(signal,tuesday)).isNull();
    }

    @Test void tuesdaySignalCreatedAfterOpenCannotUseTuesdayHistoricalOpen(){
        var monday=LocalDate.of(2026,10,5);var tuesday=calendar.nextTradingSession(monday);
        var afterOpen=signal(monday,TradePlan.EntryMethod.RECOVERY_HIGH_STOP,
                tuesday.atTime(9,16).atZone(ZoneId.of("Asia/Kolkata")).toInstant(),true);
        var exactlyAtOpen=signal(monday,TradePlan.EntryMethod.RECOVERY_HIGH_STOP,
                tuesday.atTime(9,15).atZone(ZoneId.of("Asia/Kolkata")).toInstant(),true);
        assertThat(guard.rejectionReason(afterOpen,tuesday,monday,3)).contains("MISSED_NEXT_OPEN");
        assertThat(guard.rejectionReason(afterOpen,monday,monday,3)).contains("MISSED_NEXT_OPEN");
        assertThat(guard.rejectionReason(exactlyAtOpen,tuesday,monday,3)).contains("MISSED_NEXT_OPEN");
    }

    @Test void tuesdayPreopenSignalRequiresValidCompletedEvaluationSession(){
        var monday=LocalDate.of(2026,10,5);var tuesday=calendar.nextTradingSession(monday);
        var beforeOpen=tuesday.atTime(9,14,59).atZone(ZoneId.of("Asia/Kolkata")).toInstant();
        var valid=signal(monday,TradePlan.EntryMethod.RECOVERY_HIGH_STOP,beforeOpen,true);
        assertThat(guard.rejectionReason(valid,tuesday,monday,3)).isNull();
        var unconfirmed=signal(monday,TradePlan.EntryMethod.RECOVERY_HIGH_STOP,beforeOpen,false);
        assertThat(guard.rejectionReason(unconfirmed,tuesday,monday,3)).contains("EVALUATION_DATA_NOT_FINAL");
        var weekendDate=LocalDate.of(2026,10,4);
        var invalidSession=signal(weekendDate,TradePlan.EntryMethod.RECOVERY_HIGH_STOP,beforeOpen,true);
        assertThat(guard.rejectionReason(invalidSession,tuesday,monday,3)).contains("INVALID_EVALUATION_SESSION");
    }

    @Test void holidayAndWeekendUseNextCanonicalSessionNotCalendarDay(){
        var thursday=LocalDate.of(2026,10,1);var monday=calendar.nextTradingSession(thursday);
        var signal=signal(thursday,TradePlan.EntryMethod.RESISTANCE_RETEST_LIMIT,
                thursday.atTime(18,0).atZone(ZoneId.of("Asia/Kolkata")).toInstant(),true);
        assertThat(monday).isEqualTo(LocalDate.of(2026,10,5));
        assertThat(calendar.isTradingSession(LocalDate.of(2026,10,2))).isFalse();
        assertThat(guard.rejectionReason(signal,monday,thursday,3)).isNull();
        assertThat(guard.rejectionReason(signal,LocalDate.of(2026,10,2),thursday,3))
                .contains("INVALID_PROCESSING_SESSION");
    }

    @Test void unknownSpecialSessionOpenFailsClosed(){
        var friday=LocalDate.of(2024,10,31);var special=calendar.nextTradingSession(friday);
        var signal=signal(friday,TradePlan.EntryMethod.RECOVERY_HIGH_STOP,
                friday.atTime(18,0).atZone(ZoneId.of("Asia/Kolkata")).toInstant(),true);
        assertThat(special).isEqualTo(LocalDate.of(2024,11,1));
        assertThat(guard.rejectionReason(signal,special,friday,3)).contains("UNKNOWN_OFFICIAL_OPEN");
    }
}
