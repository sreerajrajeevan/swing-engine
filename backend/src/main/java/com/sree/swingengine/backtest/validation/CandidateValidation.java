package com.sree.swingengine.backtest.validation;

import com.sree.swingengine.backtest.*;
import com.sree.swingengine.backtest.diagnostics.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

/** No unlock flag and no configurable dates. SQL callers must also cap reads at END. */
public final class CandidateValidation {
    private CandidateValidation() {}
    public static final LocalDate START = LocalDate.of(2026, 3, 24);
    public static final LocalDate END = LocalDate.of(2026, 6, 24);
    public static BacktestConfig config() {
        return BacktestConfig.defaults(START, END, new BacktestConfig.Costs(true,
                new BigDecimal("5"), new BigDecimal("5"), new BigDecimal("10")));
    }
    public static List<LocalDate> sessions() {
        var partition = DiagnosticSplit.predeclared().validation();
        if (!partition.start().equals(START) || !partition.end().equals(END))
            throw new IllegalStateException("Frozen validation boundaries changed");
        return partition.sessions();
    }
    public static void requireValidationDate(LocalDate date) {
        if (date == null || date.isBefore(START) || date.isAfter(END))
            throw new IllegalArgumentException("Only frozen VALIDATION dates are accessible");
    }
    public static Map<FrozenCandidate, List<BacktestTrade>> run(BacktestEngine engine, BacktestEngine.History history) {
        // Reject rather than merely hiding future outcomes after computing them.
        if (history.prices().stream().anyMatch(p -> p.getTradingDate().isAfter(END))
                || history.indicators().stream().anyMatch(i -> i.getTradingDate().isAfter(END)))
            throw new IllegalArgumentException("Post-VALIDATION history is forbidden; HOLDOUT stays locked");
        var baseline = engine.run(List.of(history), sessions(), config());
        var result = new EnumMap<FrozenCandidate, List<BacktestTrade>>(FrozenCandidate.class);
        for (var candidate : FrozenCandidate.values()) result.put(candidate, new ArrayList<>());
        // Baseline has independent per-signal simulations: no cash/position limit or
        // interactions between trades. A signal-time subset is exactly the same replay
        // as gating before simulation, including expired and cutoff-censored signals.
        for (var trade : baseline.trades()) {
            requireValidationDate(trade.plan().getEvaluationDate());
            if (trade.entryDate() != null) requireValidationDate(trade.entryDate());
            if (trade.exitDate() != null) requireValidationDate(trade.exitDate());
            var features = FrozenCandidate.features(trade.plan(), history);
            for (var candidate : FrozenCandidate.values())
                if (candidate.accepts(trade.plan().getSetup(), features)) result.get(candidate).add(trade);
        }
        result.replaceAll((key, value) -> List.copyOf(value));
        return Collections.unmodifiableMap(result);
    }
}
