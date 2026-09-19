package com.sree.swingengine.analysis.risk;

import lombok.Builder;
import lombok.Value;
import java.util.List;
import java.util.Map;

@Value
@Builder
public class RiskAnalysisResult {
    /** Null when required data is unavailable; zero is a valid assessed score. */
    Integer score;
    RiskStrength strength;
    Double atrPercent;
    Double rangeExpansionRatio;
    Double maximumGapPercent;
    Map<String, Integer> scoreBreakdown;
    List<String> reasons;
}
