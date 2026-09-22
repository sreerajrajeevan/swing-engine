package com.sree.swingengine.analysis.sizing;

import com.sree.swingengine.analysis.strategy.StrategyAnalysisResult;
import lombok.Builder;
import lombok.Value;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@Value
@Builder
public class PositionSizingResult {
    public enum Status { SIZED, NOT_ACTIONABLE, UNAVAILABLE }
    public enum Constraint { RISK_LIMIT, EXPOSURE_LIMIT, ABSOLUTE_CAP }
    String symbol;
    LocalDate evaluationDate;
    LocalDate tradingDate;
    StrategyAnalysisResult.Setup setup;
    Status status;
    BigInteger quantity;
    BigDecimal entryPrice;
    BigDecimal stopLoss;
    BigDecimal riskPerShare;
    AccountRiskProfile profile;
    BigDecimal configuredRiskPercent;
    BigDecimal maxAllowedRiskAmount;
    BigDecimal exposureCap;
    BigDecimal actualPlannedRiskAmount;
    BigDecimal positionValue;
    BigDecimal positionExposurePercent;
    List<Constraint> limitingConstraints;
    List<String> reasons;
    Map<String, BigDecimal> calculationBreakdown;
}
