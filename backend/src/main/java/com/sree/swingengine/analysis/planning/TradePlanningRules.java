package com.sree.swingengine.analysis.planning;

import java.math.BigDecimal;

/** Uncalibrated long-only daily swing heuristics; see docs/trade-planning.md. */
public final class TradePlanningRules {
    private TradePlanningRules() {}
    public static final int OVERHEAD_SESSIONS = 60;
    public static final BigDecimal ENTRY_BUFFER_ATR = new BigDecimal("0.10");
    public static final BigDecimal STOP_BUFFER_ATR = new BigDecimal("0.25");
    public static final BigDecimal MIN_STOP_ATR = new BigDecimal("1.00");
    public static final BigDecimal MAX_STOP_ATR = new BigDecimal("3.00");
    public static final BigDecimal TARGET_ONE_R = new BigDecimal("2.00");
    public static final BigDecimal TARGET_TWO_R = new BigDecimal("3.00");
    public static final BigDecimal MIN_REWARD_RISK = new BigDecimal("1.50");
}
