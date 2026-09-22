package com.sree.swingengine.analysis.planning;

import com.sree.swingengine.analysis.strategy.StrategyAnalysisResult;
import lombok.Builder;
import lombok.Value;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@Value
@Builder
public class TradePlan {
    public enum Status { ACTIONABLE, NOT_ACTIONABLE, UNAVAILABLE }
    public enum EntryMethod { RESISTANCE_RETEST_LIMIT, RECOVERY_HIGH_STOP }
    String symbol;
    LocalDate evaluationDate;
    LocalDate tradingDate;
    StrategyAnalysisResult.Setup setup;
    Integer setupScore;
    Status status;
    EntryMethod entryMethod;
    BigDecimal entryPrice;
    BigDecimal stopLoss;
    BigDecimal target1;
    BigDecimal target2;
    BigDecimal riskPerShare;
    BigDecimal reward1;
    BigDecimal reward2;
    BigDecimal rewardRisk1;
    BigDecimal rewardRisk2;
    List<String> reasons;
    Map<String, BigDecimal> calculationBreakdown;
    String invalidationReason;
}
