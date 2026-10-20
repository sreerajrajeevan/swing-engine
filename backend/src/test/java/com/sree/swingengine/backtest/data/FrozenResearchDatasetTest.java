package com.sree.swingengine.backtest.data;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.sree.swingengine.entity.*;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
class FrozenResearchDatasetTest {
 @TempDir Path temp;
 String manifest(Map<String,String> files)throws Exception {
  var m=new TreeMap<String,Object>();m.put("dataset_id",FrozenResearchDataset.VERSION);m.put("development_start","2024-01-04");m.put("development_end","2025-03-27");m.put("snapshot_files",files);m.put("runtime_sources",Map.of());
  FrozenResearchDataset.mapper().writeValue(temp.resolve("manifest.json").toFile(),m);return FrozenResearchDataset.sha256(temp.resolve("manifest.json"));
 }
 @Test void pinnedManifestAndPayloadMustBothMatch()throws Exception {
  var p=temp.resolve("data");Files.writeString(p,"frozen");var hash=manifest(Map.of("data",FrozenResearchDataset.sha256(p)));
  FrozenResearchDataset.verify(temp,hash,null);
  Files.writeString(p,"changed");assertThatThrownBy(()->FrozenResearchDataset.verify(temp,hash,null)).hasMessageContaining("Snapshot drift");
  Files.writeString(temp.resolve("manifest.json"),"{}");assertThatThrownBy(()->FrozenResearchDataset.verify(temp,hash,null)).hasMessageContaining("Pinned");
 }
 @Test void invalidPinCannotSilentlyAcceptLatestManifest()throws Exception {
  manifest(Map.of());assertThatThrownBy(()->FrozenResearchDataset.verify(temp,null,null)).hasMessageContaining("Pinned");
 }
 @Test void developmentReaderRejectsFutureAndUnalignedData(){
  var stock=Stock.builder().symbol("TEST").build();var date=FrozenResearchDataset.END;
  var p=DailyPrice.builder().tradingDate(date).build();var i=DailyIndicator.builder().tradingDate(date).build();
  FrozenResearchDataset.requireDevelopment(new FrozenResearchDataset.HistoryRow(stock,List.of(p),List.of(i)));
  i.setTradingDate(date.plusDays(1));assertThatThrownBy(()->FrozenResearchDataset.requireDevelopment(new FrozenResearchDataset.HistoryRow(stock,List.of(p),List.of(i)))).hasMessageContaining("Future");
  assertThatThrownBy(()->FrozenResearchDataset.requireDevelopment(new FrozenResearchDataset.HistoryRow(stock,List.of(p),List.of()))).hasMessageContaining("Unaligned");
 }
 @Test void repeatedVerificationDoesNotMutateFiles()throws Exception {
  var hash=manifest(Map.of());FrozenResearchDataset.verify(temp,hash,null);FrozenResearchDataset.verify(temp,hash,null);
  assertThat(FrozenResearchDataset.sha256(temp.resolve("manifest.json"))).isEqualTo(hash);
 }
}
