package com.sree.swingengine.historical;
import com.sree.swingengine.historical.adjustment.AnalyticalSplitSeries;
import com.sree.swingengine.historical.entity.CanonicalCorporateAction;
import com.sree.swingengine.historical.canonical.*;
import org.junit.jupiter.api.Test;
import java.time.*;import java.util.*;import java.math.*;
import static org.assertj.core.api.Assertions.*;
class AnalyticalSplitSeriesTest {
 final UUID security=UUID.randomUUID();final LocalDate ex=LocalDate.of(2015,1,6);
 CanonicalCorporateAction action(){return CanonicalCorporateAction.builder().actionId(UUID.randomUUID()).securityId(security).actionType(CanonicalActionType.SPLIT).canonicalStatus(CanonicalStatus.CONFIRMED).adjustmentEligibility(AdjustmentEligibility.MECHANICAL_ADJUSTABLE).purposeRawRepresentative("FV SPLT FRM RS 10 TO RS 2").oldFaceValue(new BigDecimal("10")).newFaceValue(new BigDecimal("2")).exDate(ex).firstObservedSession(ex.minusDays(4)).build();}
 AnalyticalSplitSeries.Price price(LocalDate date,String close){BigDecimal v=new BigDecimal(close);return new AnalyticalSplitSeries.Price(security,date,v,v,v,v,v);}
 @Test void preExHasNoLookaheadAndOnlyEarlierRowsAdjustAfterEx(){
 var a=action();var raw=List.of(price(ex.minusDays(1),"100"),price(ex,"20"),price(ex.plusDays(1),"21"));
 assertThat(AnalyticalSplitSeries.construct(raw,List.of(a),ex.minusDays(1),AnalyticalSplitSeries.Mode.ANALYTICAL_ADJUSTED)).isEqualTo(List.of(raw.getFirst()));
 var on=AnalyticalSplitSeries.construct(raw,List.of(a),ex,AnalyticalSplitSeries.Mode.ANALYTICAL_ADJUSTED);
 assertThat(on.getFirst().close()).isEqualByComparingTo("20");assertThat(on.getLast()).isEqualTo(raw.get(1));
 var after=AnalyticalSplitSeries.construct(raw,List.of(a),ex.plusDays(1),AnalyticalSplitSeries.Mode.ANALYTICAL_ADJUSTED);
 assertThat(after.subList(1,3)).isEqualTo(raw.subList(1,3));assertThat(raw.getFirst().close()).isEqualByComparingTo("100");
 var factor=AnalyticalSplitSeries.factor(a,ex).orElseThrow();assertThat(factor.priceFactor()).isEqualByComparingTo("0.2");assertThat(factor.shareMultiplier()).isEqualByComparingTo("5");
 }
 @Test void quarantinedUnresolvedLateEvidenceAndMissingOperandsNeverAdjust(){
 var a=action();a.setCanonicalStatus(CanonicalStatus.AMBIGUOUS);assertThat(AnalyticalSplitSeries.factor(a,ex)).isEmpty();
 a=action();a.setSecurityId(null);assertThat(AnalyticalSplitSeries.factor(a,ex)).isEmpty();
 a=action();a.setFirstObservedSession(ex.plusDays(1));assertThat(AnalyticalSplitSeries.factor(a,ex)).isEmpty();
 a=action();a.setNewFaceValue(null);assertThat(AnalyticalSplitSeries.factor(a,ex)).isEmpty();
 a=action();a.setAdjustmentEligibility(AdjustmentEligibility.QUARANTINE);assertThat(AnalyticalSplitSeries.factor(a,ex)).isEmpty();
 }
 @Test void differentSecurityAndDuplicateActionProtection(){
 var a=action();var p=new AnalyticalSplitSeries.Price(UUID.randomUUID(),ex.minusDays(1),BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN);
 assertThat(AnalyticalSplitSeries.construct(List.of(p),List.of(a),ex,AnalyticalSplitSeries.Mode.ANALYTICAL_ADJUSTED)).containsExactly(p);
 assertThatThrownBy(()->AnalyticalSplitSeries.construct(List.of(p),List.of(a,a),ex,AnalyticalSplitSeries.Mode.ANALYTICAL_ADJUSTED)).hasMessageContaining("Duplicate action");
 }
}
