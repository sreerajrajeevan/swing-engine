package com.sree.swingengine.market.calendar;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

public final class TradingCalendarAudit {
    private TradingCalendarAudit() {}
    public record SymbolCoverage(int expected, int stored, int missing, int leadingMissing,
                                 int internalMissing, int trailingMissing) {}
    public record Result(List<LocalDate> expected, Set<LocalDate> missingUnion, Set<LocalDate> extraUnion,
                         Map<String, SymbolCoverage> bySymbol) {}

    public static Result audit(NseTradingCalendar calendar, LocalDate start, LocalDate end,
                               Set<LocalDate> storedUnion, Map<String, Set<LocalDate>> symbolDates) {
        var expected = calendar.tradingSessionsBetween(start, end);
        var expectedSet = new TreeSet<>(expected);
        var missingUnion = new TreeSet<>(expectedSet); missingUnion.removeAll(storedUnion);
        var extraUnion = new TreeSet<>(storedUnion); extraUnion.removeAll(expectedSet);
        var coverage = new TreeMap<String, SymbolCoverage>();
        for (var entry : symbolDates.entrySet()) {
            var stored = entry.getValue().stream().filter(d -> !d.isBefore(start) && !d.isAfter(end))
                    .collect(java.util.stream.Collectors.toCollection(TreeSet::new));
            if (stored.isEmpty()) {
                coverage.put(entry.getKey(), new SymbolCoverage(expected.size(),0,expected.size(),
                        expected.size(),0,0)); continue;
            }
            int leading=0,internal=0,trailing=0;var first=stored.getFirst();var last=stored.getLast();
            for (var date : expected) if (!stored.contains(date)) {
                if (date.isBefore(first)) leading++; else if (date.isAfter(last)) trailing++; else internal++;
            }
            coverage.put(entry.getKey(),new SymbolCoverage(expected.size(),stored.size(),
                    leading+internal+trailing,leading,internal,trailing));
        }
        return new Result(List.copyOf(expected),Set.copyOf(missingUnion),Set.copyOf(extraUnion),Map.copyOf(coverage));
    }
}
