import com.fasterxml.jackson.databind.ObjectMapper;
import com.sree.swingengine.backtest.data.FrozenResearchDataset;
import com.sree.swingengine.market.calendar.NseTradingCalendar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import java.nio.file.*;
import java.time.LocalDate;
import static org.assertj.core.api.Assertions.*;

class Historical2022FreezeTest {
 static final String PIN="70858ecbde60a1c876d446414dfb469c426976f0bb918b77f6d76dd304ffffe4";

 @Test void frozenManifestPayloadSourcesAndBoundariesVerify() throws Exception {
  Assumptions.assumeTrue(Files.exists(FreezeResearchDataset2022.ROOT.resolve("manifest.json")),
          "Frozen historical snapshots are intentionally kept outside the public source repository");
  FreezeResearchDataset2022.verify(FreezeResearchDataset2022.ROOT,PIN,Path.of("."));
  var manifest=new ObjectMapper().readTree(FreezeResearchDataset2022.ROOT.resolve("manifest.json").toFile());
  assertThat(manifest.path("confirmation_start").asText()).isEqualTo("2023-01-03");
  assertThat(manifest.path("confirmation_end").asText()).isEqualTo("2023-12-29");
  assertThat(manifest.path("confirmation_sessions").asInt()).isEqualTo(245);
  assertThat(manifest.path("snapshot_files").fieldNames()).toIterable().noneMatch(n->n.contains("trade")||n.contains("outcome")||n.contains("performance"));
 }

 @Test void confirmationPartitionPrecedesEveryPreviouslyProtectedFold() {
  assertThat(FreezeResearchDataset2022.CONFIRMATION_END).isBefore(LocalDate.of(2024,1,4));
  assertThat(NseTradingCalendar.loadDefault().tradingSessionsBetween(
          FreezeResearchDataset2022.CONFIRMATION_START,FreezeResearchDataset2022.CONFIRMATION_END)).hasSize(245);
 }

 @Test void sampleLimitedContinuationSourceIsExactlyPinned() throws Exception {
  var freeze=new ObjectMapper().readTree(Path.of("docs/experiments/breakout-v5/continuation-sample-limited.freeze.json").toFile());
  assertThat(freeze.path("status").asText()).isEqualTo("SAMPLE_LIMITED_NOT_SELECTED");
  assertThat(freeze.path("confirmation").asText()).isEqualTo("CONTINUATION");
  assertThat(freeze.path("frozen_before_2023_strategy_outcomes").asBoolean()).isTrue();
  assertThat(FrozenResearchDataset.sha256(Path.of("src/main/java/com/sree/swingengine/backtest/redesign/BreakoutV4Concept.java")))
          .isEqualTo(freeze.path("implementation_sha256").asText());
  assertThat(FrozenResearchDataset.sha256(Path.of("docs/experiments/breakout-v5/protocol.md")))
          .isEqualTo(freeze.path("protocol_sha256").asText());
 }

 @Test void everyDetected2022DiscontinuityRemainsConservativelyClassified() throws Exception {
  var rows=Files.readAllLines(Path.of("src/main/resources/market-data/discontinuity-classifications-2022.csv"));
  assertThat(rows).hasSize(41);
  assertThat(rows.subList(1,rows.size())).allMatch(row->row.contains(",UNVERIFIED,"));
 }
}
