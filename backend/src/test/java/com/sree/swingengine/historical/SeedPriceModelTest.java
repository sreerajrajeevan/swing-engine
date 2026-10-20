package com.sree.swingengine.historical;
import com.sree.swingengine.historical.entity.*;
import com.sree.swingengine.historical.model.SourceType;
import com.sree.swingengine.historical.repository.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.util.ReflectionTestUtils;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.*;
import static org.assertj.core.api.Assertions.*;
@DataJpaTest
class SeedPriceModelTest {
 @Autowired HistoricalDailyPriceRepository prices;
 @Autowired SecurityIdentityRepository identities;
 @Autowired SourceArtifactRepository artifacts;
 @Autowired EntityManager manager;
 @Test void seedRawTextAndUnavailableLastRoundTripWithoutOfficialProvenance(){
  var artifact=artifacts.save(SourceArtifact.create("data/store/current.parquet",LocalDate.of(2026,9,23),"c".repeat(64),Instant.EPOCH,"NSEDATA4ME_RAW_PARQUET_V1",SourceType.THIRD_PARTY_NSEDATA4ME_SEED));
  var identity=identities.save(SecurityIdentity.unknown(Instant.EPOCH));
  var row=new HistoricalDailyPrice(identity,artifact,50,LocalDate.of(2015,1,2),"OLD","EQ","INE000A01001",BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,1,BigDecimal.TEN,1,"unused");
  ReflectionTestUtils.setField(row,"last",null);ReflectionTestUtils.setField(row,"rawSourceValues",null);
  ReflectionTestUtils.setField(row,"seedSourceValues","{\"symbol\":\"OLD\",\"key\":\"CURRENT\"}");ReflectionTestUtils.setField(row,"sourceStorageKey","CURRENT");
  var id=prices.saveAndFlush(row).getId();manager.clear();var restored=prices.findById(id).orElseThrow();
  assertThat(restored.getLast()).isNull();assertThat(restored.getSymbol()).isEqualTo("OLD");assertThat(restored.getSourceStorageKey()).isEqualTo("CURRENT");assertThat(restored.getRawSourceValues()).contains("CURRENT");
  assertThat(restored.getSourceArtifact().getSourceType()).isEqualTo(SourceType.THIRD_PARTY_NSEDATA4ME_SEED);
  assertThat(prices.findBySourceArtifactSourceType(SourceType.NSE_CM_BHAVCOPY)).isEmpty();
 }
}
