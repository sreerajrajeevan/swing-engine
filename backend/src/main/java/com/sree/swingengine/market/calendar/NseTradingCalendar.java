package com.sree.swingengine.market.calendar;

import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.TreeMap;

/** Versioned NSE capital-market sessions. Dates outside coverage fail closed. */
@Component
public class NseTradingCalendar {
    public static final String RESOURCE = "/market-data/nse-equity-sessions-2022-2026.csv";

    public enum SessionType { NORMAL, SPECIAL }
    public record Session(LocalDate date, SessionType type, String sourceReference) {}

    private final NavigableMap<LocalDate, Session> sessions;

    public NseTradingCalendar() {
        this(loadResource(RESOURCE));
    }

    public NseTradingCalendar(List<Session> sessions) {
        if (sessions == null || sessions.isEmpty()) throw new IllegalArgumentException("Calendar sessions required");
        var byDate = new TreeMap<LocalDate, Session>();
        for (var session : sessions) {
            Objects.requireNonNull(session);
            if (session.date() == null || session.type() == null || session.sourceReference() == null
                    || session.sourceReference().isBlank() || byDate.putIfAbsent(session.date(), session) != null)
                throw new IllegalArgumentException("Unique, fully sourced sessions required");
        }
        this.sessions = Collections.unmodifiableNavigableMap(byDate);
    }

    public static NseTradingCalendar loadDefault() {
        return new NseTradingCalendar(loadResource(RESOURCE));
    }

    public LocalDate coverageStart() { return sessions.firstKey(); }
    public LocalDate coverageEnd() { return sessions.lastKey(); }

    public boolean isTradingSession(LocalDate date) {
        requireCovered(date);
        return sessions.containsKey(date);
    }

    public LocalDate previousTradingSession(LocalDate date) {
        requireSearchBoundary(date);
        var previous = sessions.lowerKey(date);
        if (previous == null) throw new IllegalArgumentException("No previous session in calendar coverage");
        return previous;
    }

    public LocalDate nextTradingSession(LocalDate date) {
        requireSearchBoundary(date);
        var next = sessions.higherKey(date);
        if (next == null) throw new IllegalArgumentException("No next session in calendar coverage");
        return next;
    }

    public LocalDate latestSessionOnOrBefore(LocalDate date) {
        requireCovered(date);
        var latest = sessions.floorKey(date);
        if (latest == null) throw new IllegalArgumentException("No session in calendar coverage");
        return latest;
    }

    public List<LocalDate> tradingSessionsBetween(LocalDate startInclusive, LocalDate endInclusive) {
        requireCovered(startInclusive); requireCovered(endInclusive);
        if (endInclusive.isBefore(startInclusive)) throw new IllegalArgumentException("End precedes start");
        return List.copyOf(sessions.subMap(startInclusive, true, endInclusive, true).keySet());
    }

    /** Number of exchange sessions strictly after the earlier date and on/before the later date. */
    public int sessionDistance(LocalDate earlier, LocalDate later) {
        requireCovered(earlier); requireCovered(later);
        if (later.isBefore(earlier)) throw new IllegalArgumentException("Later date precedes earlier date");
        return sessions.subMap(earlier, false, later, true).size();
    }

    public boolean isLatestExpectedSession(LocalDate storedSession, LocalDate asOf) {
        if (storedSession == null || asOf == null || storedSession.isAfter(asOf)) return false;
        return latestSessionOnOrBefore(asOf).equals(storedSession);
    }

    public List<Session> sessions() { return List.copyOf(sessions.values()); }

    private void requireCovered(LocalDate date) {
        Objects.requireNonNull(date, "Date required");
        if (date.isBefore(coverageStart()) || date.isAfter(coverageEnd()))
            throw new IllegalArgumentException("Date outside NSE calendar coverage: " + date);
    }

    private void requireSearchBoundary(LocalDate date) {
        Objects.requireNonNull(date, "Date required");
        if (date.isBefore(coverageStart()) || date.isAfter(coverageEnd()))
            throw new IllegalArgumentException("Date outside NSE calendar coverage: " + date);
    }

    private static List<Session> loadResource(String resource) {
        try (InputStream input = NseTradingCalendar.class.getResourceAsStream(resource)) {
            if (input == null) throw new IllegalStateException("Missing calendar resource " + resource);
            var rows = new ArrayList<Session>();
            try (var reader = new BufferedReader(new InputStreamReader(input))) {
                String line = reader.readLine();
                if (!"trading_date,session_type,source_reference".equals(line))
                    throw new IllegalStateException("Unexpected calendar header");
                while ((line = reader.readLine()) != null) {
                    if (line.isBlank()) continue;
                    var fields = line.split(",", 3);
                    if (fields.length != 3) throw new IllegalStateException("Malformed calendar row: " + line);
                    rows.add(new Session(LocalDate.parse(fields[0]), SessionType.valueOf(fields[1]), fields[2]));
                }
            }
            return rows;
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load NSE calendar", e);
        }
    }
}
