package com.sree.swingengine.historical;
import com.sree.swingengine.historical.canonical.*;
import com.sree.swingengine.historical.entity.*;
import com.sree.swingengine.historical.model.*;
import com.sree.swingengine.historical.repository.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import java.time.*;
import java.math.BigDecimal;
import static org.assertj.core.api.Assertions.*;
@DataJpaTest @Import(CorporateActionCanonicalizer.class)
class CorporateActionCanonicalizerTest {
 @Autowired CorporateActionCanonicalizer service;
 @Autowired SourceArtifactRepository sources;
 @Autowired CorporateActionObservationRepository observations;
 @Autowired CanonicalCorporateActionRepository actions;
 @Autowired SecurityIdentityRepository securities;
 @Autowired HistoricalDailyPriceRepository prices;
 SourceArtifact source(int day){return sources.save(SourceArtifact.create("PR"+day+".zip",LocalDate.of(2015,1,day),String.format("%064d",day),Instant.EPOCH,"NSE_PR_ZIP_V2",SourceType.PR_ZIP));}
 void row(SourceArtifact s,long n,String symbol,String series,String purpose){observations.save(CorporateActionObservation.builder().sourceArtifact(s).actionKey(symbol+series+n+s.getId()).symbol(symbol).series(series).purposeRaw(purpose).sourceRowNumber(n).exDate(LocalDate.of(2015,1,22)).recordDate(LocalDate.of(2015,1,23)).build());}
 @Test void fixtureStatisticsRatiosCausalityAndRerunRemainDeterministic(){
 var first=source(2);var later=source(5);
 String[] purposes={"FV SPLT FRM RS 10 TO RS 2","BONUS 1 : 2","DIVIDEND RS 5","RIGHTS 1:2","MERGER","DEMERGER","BONUS AND DIVIDEND","FV SPLT FRM RS 2 TO RS 10","SPLIT DETAILS PENDING"};
 for(int i=0;i<purposes.length;i++)row(first,i+1,"TEST"+i,"EQ",purposes[i]);
 row(first,20,"TEST0","BE",purposes[0]);row(later,1,"TEST0","EQ",purposes[0]);
 var security=securities.save(SecurityIdentity.unknown(Instant.EPOCH));
 var priceSource=sources.save(SourceArtifact.create("cm02JAN2015.csv",first.getTradeDate(),"f".repeat(64),Instant.EPOCH,"OLD_CM_BHAVCOPY",SourceType.NSE_CM_BHAVCOPY));
 prices.save(new HistoricalDailyPrice(security,priceSource,99,first.getTradeDate(),"TEST0","EQ","INE000X01001",BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,1,BigDecimal.TEN,1,"raw"));
 var stats=service.canonicalize();
 assertThat(stats).isEqualTo(new CorporateActionCanonicalizer.Statistics(11,9,1,1,1,2,6,3,1,8));
 var split=actions.findAll().stream().filter(a->a.getSymbol().equals("TEST0")).findFirst().orElseThrow();
 assertThat(split.getObservations()).hasSize(3);assertThat(split.getSourceObservationCount()).isEqualTo(3);
 assertThat(split.getOldFaceValue()).isEqualByComparingTo("10");assertThat(split.getNewFaceValue()).isEqualByComparingTo("2");
 assertThat(split.getFirstObservedSession()).isEqualTo(LocalDate.of(2015,1,2));assertThat(split.getLastObservedSession()).isEqualTo(LocalDate.of(2015,1,5));
 assertThat(split.effectEligibleAt(LocalDate.of(2015,1,21))).isFalse();assertThat(split.effectEligibleAt(LocalDate.of(2015,1,22))).isTrue();
 var id=split.getActionId();assertThat(service.canonicalize()).isEqualTo(stats);assertThat(actions.count()).isEqualTo(9);
 assertThat(actions.findById(id)).isPresent();assertThat(observations.count()).isEqualTo(11);assertThat(prices.count()).isEqualTo(1);
 System.out.println("CANONICAL SAMPLE: "+stats);
 }
 @Test void classificationIsConservative(){
 assertThat(CanonicalActionType.classify("MERGER AND DEMERGER")).isEqualTo(CanonicalActionType.UNKNOWN);
 assertThat(CanonicalActionType.classify("DEMERGER")).isEqualTo(CanonicalActionType.DEMERGER);
 assertThat(CanonicalActionType.classify("NAME CHANGE")).isEqualTo(CanonicalActionType.NAME_OR_SYMBOL_CHANGE);
 assertThat(CanonicalActionType.classify("CAPITAL REDUCTION")).isEqualTo(CanonicalActionType.CAPITAL_REDUCTION);
 }
}
