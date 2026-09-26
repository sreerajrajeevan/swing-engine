package com.sree.swingengine.backtest.diagnostics;

import com.sree.swingengine.market.calendar.NseTradingCalendar;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;

/** Frozen chronological partition used for diagnosis and later controlled validation. */
public record DiagnosticSplit(Partition train, Partition validation, Partition holdout) {
    public enum Name { TRAIN, VALIDATION, HOLDOUT }
    public record Partition(Name name, List<LocalDate> sessions) {
        public Partition {
            sessions = List.copyOf(sessions);
            if (sessions.isEmpty()) throw new IllegalArgumentException("Partition sessions required");
        }
        public LocalDate start() { return sessions.getFirst(); }
        public LocalDate end() { return sessions.getLast(); }
    }

    public static DiagnosticSplit predeclared() {
        var sessions=NseTradingCalendar.loadDefault().tradingSessionsBetween(
                LocalDate.parse("2025-07-01"),LocalDate.parse("2026-09-18"));
        var split=of(sessions);
        if (sessions.size()!=303 || !split.train.end().equals(LocalDate.parse("2026-03-23"))
                || !split.validation.start().equals(LocalDate.parse("2026-03-24"))
                || !split.validation.end().equals(LocalDate.parse("2026-06-24"))
                || !split.holdout.start().equals(LocalDate.parse("2026-06-25")))
            throw new IllegalStateException("Predeclared diagnostic session boundaries changed");
        return split;
    }

    public static DiagnosticSplit of(List<LocalDate> source) {
        if (source==null || source.size()<5 || source.stream().anyMatch(java.util.Objects::isNull)
                || source.stream().distinct().count()!=source.size())
            throw new IllegalArgumentException("Unique chronological sessions required");
        var sessions=source.stream().sorted().toList();
        int train=(int)Math.round(sessions.size()*.60);
        int validation=(int)Math.round(sessions.size()*.20);
        var result=new DiagnosticSplit(
                new Partition(Name.TRAIN,sessions.subList(0,train)),
                new Partition(Name.VALIDATION,sessions.subList(train,train+validation)),
                new Partition(Name.HOLDOUT,sessions.subList(train+validation,sessions.size())));
        result.validate();return result;
    }

    private void validate() {
        if (!train.end().isBefore(validation.start()) || !validation.end().isBefore(holdout.start()))
            throw new IllegalArgumentException("Partitions must be strictly chronological");
        var all=new HashSet<LocalDate>();
        for(var partition:List.of(train,validation,holdout))
            if(!all.addAll(partition.sessions()))throw new IllegalArgumentException("Partitions overlap");
    }
}
