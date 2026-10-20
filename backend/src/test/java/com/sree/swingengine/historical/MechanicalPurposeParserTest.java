package com.sree.swingengine.historical;
import com.sree.swingengine.historical.canonical.*;
import com.sree.swingengine.historical.entity.*;
import com.sree.swingengine.historical.adjustment.AnalyticalSplitSeries;
import org.junit.jupiter.api.Test;
import java.math.*;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class MechanicalPurposeParserTest {
 @Test void exactBonusAndSplit(){
 assertEquals(new ExactRatio(BigInteger.ONE,BigInteger.TWO),MechanicalPurposeParser.parse("BONUS 1:1").getFirst().exactPriceFactor());
 var ratio=MechanicalPurposeParser.parse("BONUS 1:2").getFirst().exactPriceFactor();assertEquals(new ExactRatio(BigInteger.TWO,BigInteger.valueOf(3)),ratio);assertEquals(0,ratio.reciprocal().decimal().compareTo(new BigDecimal("1.5")));
 assertEquals(0,MechanicalPurposeParser.parse("FV SPLT FRM RS 2 TO RE 1").getFirst().componentPriceFactor().compareTo(new BigDecimal("0.5")));
 assertTrue(MechanicalPurposeParser.parse("FV SPLT FRM RS 2 TO RE 2").isEmpty());
 }
 @Test void combinedAllOrNothing(){
 var components=MechanicalPurposeParser.parse("BONUS 1:1/FV SPL 10 TO 2");assertEquals(2,components.size());
 var factor=components.get(0).exactPriceFactor().multiply(components.get(1).exactPriceFactor());assertEquals(0,factor.decimal().compareTo(new BigDecimal("0.1")));assertEquals(0,factor.reciprocal().decimal().compareTo(BigDecimal.TEN));
 assertTrue(MechanicalPurposeParser.parse("BONUS 1:1/FV SPL UNKNOWN").isEmpty());assertTrue(MechanicalPurposeParser.parse("BONUS 1:1/DIVIDEND 2").isEmpty());
 }
 private CanonicalCorporateAction action(String purpose){return CanonicalCorporateAction.builder().actionId(UUID.randomUUID()).securityId(new UUID(0,1)).exDate(LocalDate.of(2015,1,6)).firstObservedSession(LocalDate.of(2015,1,2)).purposeRawRepresentative(purpose).actionType(CanonicalActionType.COMBINED_MECHANICAL).canonicalStatus(CanonicalStatus.CONFIRMED).adjustmentEligibility(AdjustmentEligibility.MECHANICAL_ADJUSTABLE).build();}
 @Test void causalCombinedAndQuarantine(){var a=action("BONUS 1:1/FV SPL 10 TO 2");assertTrue(AnalyticalSplitSeries.factor(a,LocalDate.of(2015,1,5)).isEmpty());assertEquals(0,AnalyticalSplitSeries.factor(a,a.getExDate()).orElseThrow().priceFactor().compareTo(new BigDecimal("0.1")));a.setCanonicalStatus(CanonicalStatus.AMBIGUOUS);assertTrue(AnalyticalSplitSeries.factor(a,a.getExDate()).isEmpty());assertTrue(AnalyticalSplitSeries.factor(action("BONUS 1:1/UNKNOWN"),a.getExDate()).isEmpty());}
 @Test void unrelatedSameDateRetainSeparateActionIds(){var a=action("BONUS 1:1");a.setBonusNewShares(BigDecimal.ONE);a.setBonusExistingShares(BigDecimal.ONE);var b=action("FV SPLT FRM RS 10 TO RS 2");b.setOldFaceValue(BigDecimal.TEN);b.setNewFaceValue(new BigDecimal("2"));assertNotEquals(a.getActionId(),b.getActionId());assertEquals(1,MechanicalPurposeParser.parse(a.getPurposeRawRepresentative()).size());assertEquals(1,MechanicalPurposeParser.parse(b.getPurposeRawRepresentative()).size());assertNotEquals(AnalyticalSplitSeries.factor(a,a.getExDate()).orElseThrow().actionId(),AnalyticalSplitSeries.factor(b,b.getExDate()).orElseThrow().actionId());}
}
