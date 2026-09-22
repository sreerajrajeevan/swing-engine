package com.sree.swingengine.analysis.sizing;

import java.math.BigDecimal;

/** Explicit per-account inputs. Percentages use percentage points: 1 means 1%. No defaults. */
public record AccountRiskProfile(BigDecimal accountCapital, BigDecimal riskPercentPerTrade,
                                 BigDecimal maxPositionExposurePercent, BigDecimal maxPositionValue) {
    public AccountRiskProfile {
        requirePositive(accountCapital, "accountCapital");
        requirePercent(riskPercentPerTrade, "riskPercentPerTrade");
        requirePercent(maxPositionExposurePercent, "maxPositionExposurePercent");
        if (maxPositionValue != null) requirePositive(maxPositionValue, "maxPositionValue");
    }

    private static void requirePositive(BigDecimal value, String name) {
        if (value == null || value.signum() <= 0)
            throw new IllegalArgumentException(name + " must be positive");
    }

    private static void requirePercent(BigDecimal value, String name) {
        requirePositive(value, name);
        if (value.compareTo(new BigDecimal("100")) > 0)
            throw new IllegalArgumentException(name + " must be <= 100 percentage points");
    }
}
