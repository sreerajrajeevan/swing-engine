package com.sree.swingengine.paper;

import java.math.*;
import org.springframework.stereotype.Component;

/** Whole-share sizing against the locked, current portfolio snapshot; no leverage is allowed. */
@Component
public class PaperPortfolioSizer {
    public record Sizing(long quantity,String rejection,BigDecimal riskBudget,BigDecimal riskPerShare,
                         BigDecimal cashQuantity,BigDecimal allocationQuantity,BigDecimal exposureQuantity) {
        public boolean accepted(){return quantity>0&&rejection==null;}
    }
    public Sizing size(PaperPortfolio portfolio,PaperPortfolioPolicy policy,BigDecimal entry,BigDecimal stop,
                       BigDecimal entryFeeBps,BigDecimal exitSlippageBps){
        if(entry==null||stop==null||entry.signum()<=0||stop.signum()<=0||stop.compareTo(entry)>=0)
            return reject("INVALID_FILL_OR_STOP");
        var entryFeeRate=entryFeeBps.movePointLeft(4);var exitSlipRate=exitSlippageBps.movePointLeft(4);
        var stopFill=stop.multiply(BigDecimal.ONE.subtract(exitSlipRate));
        var riskPerShare=entry.subtract(stopFill).add(entry.multiply(entryFeeRate)).add(stopFill.multiply(entryFeeRate));
        if(riskPerShare.signum()<=0)return reject("INVALID_STOP_RISK");
        if(portfolio.getCash().signum()<=0)return reject("NO_AVAILABLE_CASH");
        var budget=portfolio.getEquity().multiply(policy.riskPercentPerTrade()).movePointLeft(2);
        var cashQty=floor(portfolio.getCash(),entry.multiply(BigDecimal.ONE.add(entryFeeRate)));
        var allocBudget=portfolio.getEquity().multiply(policy.maxPositionAllocationPercent()).movePointLeft(2);
        if(policy.maxPositionValue()!=null)allocBudget=allocBudget.min(policy.maxPositionValue());
        var allocationQty=floor(allocBudget,entry);
        var grossCap=portfolio.getEquity().multiply(policy.maxGrossExposurePercent()).movePointLeft(2);
        var exposureLeft=grossCap.subtract(portfolio.getGrossExposure()).max(BigDecimal.ZERO);
        var exposureQty=floor(exposureLeft,entry);
        var riskQty=floor(budget,riskPerShare);
        long quantity=java.util.stream.Stream.of(riskQty,cashQty,allocationQty,exposureQty)
                .map(BigDecimal::longValueExact).min(Long::compareTo).orElse(0L);
        if(quantity<=0)return new Sizing(0,"ZERO_QUANTITY: risk/cash/allocation/exposure limits cannot fund one whole share",budget,riskPerShare,cashQty,allocationQty,exposureQty);
        return new Sizing(quantity,null,budget,riskPerShare,cashQty,allocationQty,exposureQty);
    }
    private static BigDecimal floor(BigDecimal amount,BigDecimal price){return amount.divide(price,0,RoundingMode.FLOOR);}
    private static Sizing reject(String reason){return new Sizing(0,reason,BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO);}
}
