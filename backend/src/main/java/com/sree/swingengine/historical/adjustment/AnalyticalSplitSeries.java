package com.sree.swingengine.historical.adjustment;
import com.sree.swingengine.historical.entity.CanonicalCorporateAction;
import com.sree.swingengine.historical.canonical.*;
import java.util.*;
import java.time.LocalDate;
import java.math.*;
/** Immutable analytical projections. Never persists or mutates raw prices. */
public final class AnalyticalSplitSeries {
 private AnalyticalSplitSeries(){}
 public enum Mode { RAW, ANALYTICAL_ADJUSTED }
 public record Price(UUID securityId,LocalDate date,BigDecimal open,BigDecimal high,BigDecimal low,BigDecimal close,BigDecimal prevClose){}
 public record Factor(UUID actionId,UUID securityId,LocalDate exDate,LocalDate firstObservedSession,
 ExactRatio exactPriceFactor){
 public BigDecimal shareMultiplier(){return exactPriceFactor.reciprocal().decimal();}
 public BigDecimal priceFactor(){return exactPriceFactor.decimal();}
 }
 public static Optional<Factor> factor(CanonicalCorporateAction a,LocalDate asOf){
 if(a.getCanonicalStatus()!=CanonicalStatus.CONFIRMED||a.getSecurityId()==null||a.getActionId()==null
 ||a.getExDate()==null||a.getFirstObservedSession()==null||asOf.isBefore(a.getExDate())||asOf.isBefore(a.getFirstObservedSession())
 ||a.getAdjustmentEligibility()!=AdjustmentEligibility.MECHANICAL_ADJUSTABLE
 ||!MechanicalPurposeParser.mechanical(a.getActionType()))return Optional.empty();
 var components=MechanicalPurposeParser.parse(a.getPurposeRawRepresentative());
 if(components.isEmpty())return Optional.empty();
 if(components.size()==1){var c=components.getFirst();var n=c.getComponentType()==CanonicalActionType.BONUS?a.getBonusNewShares():a.getOldFaceValue();var d=c.getComponentType()==CanonicalActionType.BONUS?a.getBonusExistingShares():a.getNewFaceValue();
 if(n==null||d==null||n.compareTo(c.getOperandA())!=0||d.compareTo(c.getOperandB())!=0)return Optional.empty();}

 ExactRatio factor=ExactRatio.of(BigDecimal.ONE,BigDecimal.ONE);for(var component:components)factor=factor.multiply(component.exactPriceFactor());
 return Optional.of(new Factor(a.getActionId(),a.getSecurityId(),a.getExDate(),a.getFirstObservedSession(),factor));
 }
 public static List<Price> construct(List<Price> raw,List<CanonicalCorporateAction> actions,LocalDate asOf,Mode mode){
 var factors=mode==Mode.RAW?List.<Factor>of():actions.stream().map(a->factor(a,asOf)).flatMap(Optional::stream).toList();
 if(factors.stream().map(Factor::actionId).distinct().count()!=factors.size())throw new IllegalArgumentException("Duplicate action IDs");
 return raw.stream().filter(p->!p.date().isAfter(asOf)).sorted(Comparator.comparing(Price::date)).map(p->{
 ExactRatio f=ExactRatio.of(BigDecimal.ONE,BigDecimal.ONE);for(var action:factors)if(action.securityId().equals(p.securityId())&&p.date().isBefore(action.exDate()))f=f.multiply(action.exactPriceFactor());
 return new Price(p.securityId(),p.date(),f.apply(p.open()),f.apply(p.high()),f.apply(p.low()),f.apply(p.close()),p.prevClose()==null?null:f.apply(p.prevClose()));
 }).toList();
 }
}
