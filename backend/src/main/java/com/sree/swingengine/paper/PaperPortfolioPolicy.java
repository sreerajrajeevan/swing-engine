package com.sree.swingengine.paper;

import com.sree.swingengine.analysis.sizing.AccountRiskProfile;
import java.math.BigDecimal;

/** Frozen risk controls for one prospective paper portfolio. Percentages are percentage points. */
public record PaperPortfolioPolicy(BigDecimal startingCapital, BigDecimal riskPercentPerTrade,
        BigDecimal maxPositionAllocationPercent, int maxConcurrentPositions,
        BigDecimal maxGrossExposurePercent, BigDecimal maxPositionValue) {
    public PaperPortfolioPolicy {
        positive(startingCapital, "startingCapital");
        percent(riskPercentPerTrade, "riskPercentPerTrade");
        percent(maxPositionAllocationPercent, "maxPositionAllocationPercent");
        percent(maxGrossExposurePercent, "maxGrossExposurePercent");
        if (maxConcurrentPositions < 1) throw new IllegalArgumentException("maxConcurrentPositions must be positive");
        if (maxPositionValue != null) positive(maxPositionValue, "maxPositionValue");
    }
    private static void positive(BigDecimal n,String label){if(n==null||n.signum()<=0)throw new IllegalArgumentException(label+" must be positive");}
    private static void percent(BigDecimal n,String label){positive(n,label);if(n.compareTo(new BigDecimal("100"))>0)throw new IllegalArgumentException(label+" must be <= 100");}
    public AccountRiskProfile accountRiskProfile(){return new AccountRiskProfile(startingCapital,riskPercentPerTrade,maxPositionAllocationPercent,maxPositionValue);}
}
