package com.sree.swingengine.backtest;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;

/** Explicit friction is mandatory. end is also the outcome observation cutoff. */
public record BacktestConfig(LocalDate start, LocalDate end, int minimumWarmup,
                             int entryExpirySessions, int maxHoldingSessions, Costs costs) {
    public static final int DEFAULT_WARMUP = 250;
    public static final int DEFAULT_ENTRY_EXPIRY = 3;
    public static final int DEFAULT_MAX_HOLDING = 20;
    public BacktestConfig {
        Objects.requireNonNull(start); Objects.requireNonNull(end); Objects.requireNonNull(costs);
        if (end.isBefore(start) || minimumWarmup < 200 || entryExpirySessions < 1
                || maxHoldingSessions < 1 || maxHoldingSessions > 20)
            throw new IllegalArgumentException("Require ordered dates, warmup >= 200, expiry >= 1, holding 1..20");
    }
    public static BacktestConfig defaults(LocalDate start, LocalDate end, Costs costs) {
        return new BacktestConfig(start, end, DEFAULT_WARMUP, DEFAULT_ENTRY_EXPIRY, DEFAULT_MAX_HOLDING, costs);
    }
    public record Costs(boolean enabled, BigDecimal entrySlippageBps, BigDecimal exitSlippageBps,
                        BigDecimal feeBpsPerSide) {
        public Costs {
            for (var n : new BigDecimal[]{entrySlippageBps, exitSlippageBps, feeBpsPerSide}) {
                if (n == null || n.signum() < 0 || n.compareTo(new BigDecimal("10000")) >= 0)
                    throw new IllegalArgumentException("Costs must be in [0,10000) bps");
                if (!enabled && n.signum() != 0) throw new IllegalArgumentException("Disabled costs must be zero");
            }
        }
        public static Costs frictionlessResearch() {
            return new Costs(false, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);
        }
    }
}
