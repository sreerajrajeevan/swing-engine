package com.sree.swingengine.historical;
import com.sree.swingengine.historical.canonical.*;
import com.sree.swingengine.historical.entity.*;
import com.sree.swingengine.historical.model.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.*;
import java.time.*;
import java.math.BigDecimal;
import static org.assertj.core.api.Assertions.*;
class ActionIdentityGateTest {
 final LocalDate date=LocalDate.of(2015,1,22);
 SourceArtifact source(LocalDate d){return SourceArtifact.create("sample",d,"a".repeat(64),Instant.EPOCH,"V1",SourceType.NSE_CM_BHAVCOPY);}
 SecurityIdentity security(){var s=SecurityIdentity.unknown(Instant.EPOCH);ReflectionTestUtils.setField(s,"securityId",UUID.randomUUID());return s;}
 CanonicalCorporateAction action(){return CanonicalCorporateAction.builder().symbol("TEST").exDate(date).firstObservedSession(date).actionType(CanonicalActionType.SPLIT).build();}
 HistoricalDailyPrice price(SecurityIdentity s,LocalDate d,String series){return new HistoricalDailyPrice(s,source(d),1,d,"TEST",series,"INE000X01001",BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,1,BigDecimal.TEN,1,"raw");}
 @Test void prefersExactSeriesAndRejectsCompetingOrFutureEvidence(){
 var a=action();var s=security();var other=security();
 var bc=CorporateActionObservation.builder().series("EQ").build();
 var p=price(s,date,"EQ");
 assertThat(CausalActionIdentityResolver.resolve(a,List.of(bc),List.of(p,price(other,date,"BE")),List.of(),List.of()).securityId()).isEqualTo(s.getSecurityId());
 assertThat(CausalActionIdentityResolver.resolve(a,List.of(bc),List.of(p,price(other,date,"EQ")),List.of(),List.of()).reason()).isEqualTo(IdentityResolutionReason.MULTIPLE_IDENTITIES);
 assertThat(CausalActionIdentityResolver.resolve(a,List.of(bc),List.of(price(s,date.plusDays(1),"EQ")),List.of(),List.of()).reason()).isEqualTo(IdentityResolutionReason.NO_PRICE_EVIDENCE);
 var conflicting=IdentifierHistory.isinObserved(s,"INE000Y01001",date,source(date));
 assertThat(CausalActionIdentityResolver.resolve(a,List.of(bc),List.of(p),List.of(),List.of(conflicting)).reason()).isEqualTo(IdentityResolutionReason.ISIN_CHANGED_OR_UNKNOWN);
 }
 @Test void thirdPartyPricesCannotResolveOfficialActions(){
 var seed=SourceArtifact.create("store/test.parquet",date,"b".repeat(64),Instant.EPOCH,"NSEDATA4ME",SourceType.THIRD_PARTY_NSEDATA4ME_SEED);
 var s=security();var p=new HistoricalDailyPrice(s,seed,1,date,"TEST","EQ","INE000X01001",BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,1,BigDecimal.TEN,1,"raw");
 assertThat(CausalActionIdentityResolver.resolve(action(),List.of(CorporateActionObservation.builder().series("EQ").build()),List.of(p),List.of(),List.of()).reason()).isEqualTo(IdentityResolutionReason.NO_PRICE_EVIDENCE);
 }
 @Test void gateRejectsUnresolvedPriceEvidenceMissingLinksAndEmptyValidation(){
 var a=action();a.setCanonicalStatus(CanonicalStatus.UNRESOLVED_IDENTITY);a.setAdjustmentEligibility(AdjustmentEligibility.QUARANTINE);a.setSufficientPriceEvidence(true);
 assertThat(AdjustmentAcceptanceGate.evaluate(List.of(a),1).passed()).isFalse();
 assertThat(AdjustmentAcceptanceGate.evaluate(List.of(),0).passed()).isFalse();
 assertThatThrownBy(()->AdjustmentAcceptanceGate.evaluate(List.of(),0).requirePassed()).hasMessageContaining("Phase 3B blocked");
 }
}
