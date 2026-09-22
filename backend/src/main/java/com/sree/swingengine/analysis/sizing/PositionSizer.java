package com.sree.swingengine.analysis.sizing;

import com.sree.swingengine.analysis.planning.TradePlan;
import org.springframework.stereotype.Component;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.*;
import static com.sree.swingengine.analysis.sizing.PositionSizingResult.Status.*;
import static com.sree.swingengine.analysis.sizing.PositionSizingResult.Constraint.*;

/** Account-specific, stateless sizing; deliberately independent of analysis and persistence. */
@Component
public class PositionSizer {
    public PositionSizingResult size(TradePlan plan, AccountRiskProfile profile) {
        if (profile == null) throw new IllegalArgumentException("Explicit account risk profile required");
        var maxRisk = profile.accountCapital().multiply(profile.riskPercentPerTrade()).movePointLeft(2);
        var exposure = profile.accountCapital().multiply(profile.maxPositionExposurePercent()).movePointLeft(2);
        var out = PositionSizingResult.builder().profile(profile)
                .configuredRiskPercent(profile.riskPercentPerTrade()).maxAllowedRiskAmount(maxRisk)
                .exposureCap(exposure).limitingConstraints(List.of()).calculationBreakdown(Map.of());
        if (plan == null) return reject(out, UNAVAILABLE, "Trade plan missing");
        out.symbol(plan.getSymbol()).evaluationDate(plan.getEvaluationDate()).tradingDate(plan.getTradingDate())
                .setup(plan.getSetup()).entryPrice(plan.getEntryPrice()).stopLoss(plan.getStopLoss());
        if (plan.getStatus() == null || plan.getStatus() == TradePlan.Status.UNAVAILABLE)
            return reject(out, UNAVAILABLE, "Trade plan unavailable");
        if (plan.getStatus() != TradePlan.Status.ACTIONABLE)
            return reject(out, NOT_ACTIONABLE, "Trade plan is not actionable");
        var entry = plan.getEntryPrice();
        var stop = plan.getStopLoss();
        if (entry == null || stop == null || entry.signum() <= 0 || stop.signum() <= 0 || stop.compareTo(entry) >= 0)
            return reject(out, UNAVAILABLE, "Require positive long prices with stop below entry");
        var risk = entry.subtract(stop);
        if (plan.getRiskPerShare() != null && plan.getRiskPerShare().compareTo(risk) != 0)
            return reject(out, UNAVAILABLE, "Trade plan risk per share differs from entry minus stop");
        var quantities = new LinkedHashMap<PositionSizingResult.Constraint, BigInteger>();
        quantities.put(RISK_LIMIT, floor(maxRisk, risk));
        quantities.put(EXPOSURE_LIMIT, floor(exposure, entry));
        if (profile.maxPositionValue() != null)
            quantities.put(ABSOLUTE_CAP, floor(profile.maxPositionValue(), entry));
        var quantity = Collections.min(quantities.values());
        var limits = quantities.entrySet().stream().filter(e -> e.getValue().equals(quantity)).map(Map.Entry::getKey).toList();
        var details = new LinkedHashMap<String, BigDecimal>();
        quantities.forEach((key, value) -> details.put(key.name() + "_QUANTITY", new BigDecimal(value)));
        var amount = new BigDecimal(quantity);
        var actualRisk = amount.multiply(risk);
        var value = amount.multiply(entry);
        return out.status(quantity.signum() == 0 ? NOT_ACTIONABLE : SIZED).quantity(quantity).riskPerShare(risk)
                .actualPlannedRiskAmount(actualRisk).positionValue(value)
                .positionExposurePercent(value.multiply(new BigDecimal("100")).divide(profile.accountCapital(), 12, RoundingMode.HALF_UP))
                .limitingConstraints(limits).calculationBreakdown(Collections.unmodifiableMap(details))
                .reasons(List.of(quantity.signum() == 0 ? "Budget cannot fund one whole share; no position"
                        : "Whole shares limited by " + limits + "; amounts assume exact planned entry and stop"))
                .build();
    }

    private static BigInteger floor(BigDecimal budget, BigDecimal perShare) {
        return budget.divide(perShare, 0, RoundingMode.FLOOR).toBigIntegerExact();
    }

    private PositionSizingResult reject(PositionSizingResult.PositionSizingResultBuilder out,
                                         PositionSizingResult.Status status, String reason) {
        return out.status(status).reasons(List.of(reason)).build();
    }
}
