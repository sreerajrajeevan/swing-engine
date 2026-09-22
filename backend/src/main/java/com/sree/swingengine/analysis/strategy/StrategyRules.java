package com.sree.swingengine.analysis.strategy;

/** V1 heuristic thresholds, not optimized or validated for profitability. */
public final class StrategyRules {
    private StrategyRules() {}
    public static final int MAX_SESSION_AGE_DAYS = 7;
    public static final int RESISTANCE_SESSIONS = 20, PULLBACK_SESSIONS = 5;
    public static final int TREND_MIN = 70, MOMENTUM_MIN = 50;
    public static final double BREAK_MIN_ATR = 0.10, BREAK_MAX_ATR = 1.50;
    public static final double BREAK_VOLUME_MIN = 1.20, BREAK_VOLUME_STRONG = 1.50;
    public static final double CLOSE_LOCATION_MIN = 0.65, CLOSE_LOCATION_STRONG = 0.80;
    public static final double SUPPORT_TOLERANCE_ATR = 0.50, PULLBACK_MIN_ATR = 1.0;
    public static final double PULLBACK_MAX_ATR = 3.0, RECOVERY_MAX_ATR = 1.50;
    public static final double PULLBACK_VOLUME_MIN = 0.80, PULLBACK_VOLUME_STRONG = 1.0;
    public static final int STRUCTURE_POINTS = 60, CANDLE_POINTS = 10, VOLUME_POINTS = 10;
    public static final int CANDLE_BONUS = 10, VOLUME_BONUS = 10, VERY_STRONG_MIN = 90;
}
