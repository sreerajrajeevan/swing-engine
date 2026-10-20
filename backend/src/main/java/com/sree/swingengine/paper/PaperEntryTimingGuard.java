package com.sree.swingengine.paper;

import com.sree.swingengine.market.calendar.NseTradingCalendar;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/** Fail-closed gate for simulated fills inferred from completed daily bars. */
@Component
public final class PaperEntryTimingGuard {
    private static final ZoneId NSE_ZONE = ZoneId.of("Asia/Kolkata");
    private static final LocalTime NORMAL_SESSION_OPEN = LocalTime.of(9,15);
    private static final DateTimeFormatter LOCAL_TS = DateTimeFormatter.ISO_OFFSET_DATE_TIME;
    private final NseTradingCalendar calendar;

    public PaperEntryTimingGuard(NseTradingCalendar calendar) { this.calendar = calendar; }

    /** Null means timing is valid so far; a non-null value is persisted as the immutable execution rejection reason. */
    public String rejectionReason(PaperSignal signal, java.time.LocalDate throughSession,
                                  java.time.LocalDate lastProcessedSession,int entryExpirySessions) {
        if (signal == null || throughSession == null) return "INVALID_TIMING_CONTEXT: signal/session missing";
        try {
            if (!calendar.isTradingSession(throughSession))
                return "INVALID_PROCESSING_SESSION: outcome date is not a canonical NSE session";
        } catch (RuntimeException outsideCoverage) {
            return "INVALID_PROCESSING_SESSION: outcome date is outside canonical NSE calendar coverage";
        }
        var evaluation = signal.getEvaluationDate();
        if (evaluation == null)
            return "INVALID_EVALUATION_SESSION: evaluation date is not a canonical NSE session";
        try {
            if (!calendar.isTradingSession(evaluation))
                return "INVALID_EVALUATION_SESSION: evaluation date is not a canonical NSE session";
        } catch (RuntimeException outsideCoverage) {
            return "INVALID_EVALUATION_SESSION: evaluation date is outside canonical NSE calendar coverage";
        }
        if (!evaluation.equals(signal.getTradingDate()) || !evaluation.equals(signal.getSourceLatestPriceDate()))
            return "EVALUATION_DATA_NOT_FINAL: evaluation, trading, and latest source-price dates must align";
        if (!Boolean.TRUE.equals(signal.getEvaluationDataFinal()))
            return "EVALUATION_DATA_NOT_FINAL: no completed-session attestation was frozen with the signal";

        final java.time.LocalDate firstEntry;
        try { firstEntry = calendar.nextTradingSession(evaluation); }
        catch (RuntimeException outsideCoverage) {
            return "UNKNOWN_NEXT_NSE_SESSION: calendar coverage does not establish the first execution session";
        }
        var firstOpenRejection=timingRejection(signal,firstEntry,"MISSED_NEXT_OPEN");
        if(firstOpenRejection!=null)return firstOpenRejection;
        if (firstEntry.isAfter(throughSession)) return null;

        if (entryExpirySessions < 1) return "INVALID_ENTRY_WINDOW: expiry sessions must be positive";
        if (lastProcessedSession != null) {
            try {
                if (lastProcessedSession.isBefore(throughSession)
                        && calendar.sessionDistance(lastProcessedSession, throughSession) > 1) {
                    var expiryEnd=firstEntry;
                    for(int i=1;i<entryExpirySessions;i++)expiryEnd=calendar.nextTradingSession(expiryEnd);
                    var firstUnprocessed=calendar.nextTradingSession(lastProcessedSession);
                    if (!firstUnprocessed.isAfter(throughSession) && !firstUnprocessed.isAfter(expiryEnd))
                        return "MISSED_JOURNAL_GAP: entry window " + firstEntry + " through " + expiryEnd
                                + " overlaps unprocessed session " + firstUnprocessed + " after watermark "
                                + lastProcessedSession + "; no historical fill is allowed";
                }
            } catch (RuntimeException outsideCoverage) {
                return "UNKNOWN_JOURNAL_GAP: calendar coverage cannot establish missed sessions";
            }
        }

        return null;
    }

    /** Rechecks the exact simulated fill date, including special sessions whose open time is not frozen. */
    public String proposedEntryRejection(PaperSignal signal, java.time.LocalDate entrySession) {
        if (signal == null || entrySession == null) return "INVALID_TIMING_CONTEXT: proposed entry missing";
        return timingRejection(signal, entrySession, "MISSED_EXECUTION_OPEN");
    }

    private String timingRejection(PaperSignal signal, java.time.LocalDate session, String code) {
        final Instant open;
        try { open = officialOpen(session); }
        catch (RuntimeException unknownOpen) {
            return "UNKNOWN_OFFICIAL_OPEN: cannot certify NSE opening time for " + session;
        }
        var created = signal.getSignalCreatedAt();
        if (created == null) return "MISSING_SIGNAL_TIMESTAMP: creation time is required for " + session;
        if (!created.isBefore(open))
            return code + ": signal created " + LOCAL_TS.format(created.atZone(NSE_ZONE))
                    + "; NSE opened " + LOCAL_TS.format(open.atZone(NSE_ZONE)) + " on " + session;
        return null;
    }

    private Instant officialOpen(java.time.LocalDate sessionDate){
        var session=calendar.sessions().stream().filter(s->s.date().equals(sessionDate)).findFirst()
                .orElseThrow(()->new IllegalArgumentException("Not a canonical NSE session: "+sessionDate));
        if(session.type()!=NseTradingCalendar.SessionType.NORMAL)
            throw new IllegalStateException("Official opening time is unavailable for special session "+sessionDate);
        return ZonedDateTime.of(sessionDate,NORMAL_SESSION_OPEN,NSE_ZONE).toInstant();
    }
}
