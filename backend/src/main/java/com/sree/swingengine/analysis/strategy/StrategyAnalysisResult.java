package com.sree.swingengine.analysis.strategy;

import lombok.Builder;
import lombok.Value;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@Value
@Builder
public class StrategyAnalysisResult {
    public enum Status { DETECTED, NONE, NOT_ELIGIBLE }
    public enum Setup { BREAKOUT, PULLBACK, NONE }
    public enum Strength { STRONG, VERY_STRONG }
    Status status;
    Setup setup;
    Integer score;
    Strength strength;
    LocalDate evaluationDate;
    LocalDate tradingDate;
    List<String> reasons;
    Map<String, Integer> scoreBreakdown;
}
