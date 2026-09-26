package com.sree.swingengine.paper;

/** Stable journal identity. Rejected research variants can never be selected as production. */
public enum StrategyVersion {
    BASELINE_V1(true),
    BREAKOUT_V2_REJECTED(false),
    BREAKOUT_V3_REJECTED(false);

    private final boolean productionEligible;
    StrategyVersion(boolean productionEligible) { this.productionEligible=productionEligible; }
    public boolean productionEligible() { return productionEligible; }
    public static StrategyVersion production() { return BASELINE_V1; }
}
