package com.sree.swingengine.backtest.redesign;

import com.sree.swingengine.analysis.strategy.StrategyAnalysisResult.Setup;

/** Concept B selected solely on DEVELOPMENT. No parameters, mutation, or outcome inputs. */
public final class FrozenBreakoutV2 {
    private FrozenBreakoutV2() {}
    public static final String SPEC = "TRAIN_V2_B_V1|BASELINE_V1_BREAKOUT|EMA20>EMA50>EMA200|ADX>=25|UPPER_WICK/RANGE<=0.25|PULLBACK=DEFERRED|COSTS=5/5/10|EXPIRY=3|HOLD=20";
    public static boolean accepts(Setup setup,StructuralFeatures.Signal signal) {
        return setup==Setup.BREAKOUT && signal.get("ema_alignment")==1d
                && signal.get("adx")>=25d && signal.get("upper_wick_fraction")<=.25d;
    }
}
