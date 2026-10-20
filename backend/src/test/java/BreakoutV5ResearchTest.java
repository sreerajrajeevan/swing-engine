import com.sree.swingengine.backtest.BacktestEngine;
import com.sree.swingengine.backtest.data.FrozenResearchDataset;
import com.sree.swingengine.entity.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import java.time.LocalDate;
import java.util.*;
import java.nio.file.*;
import static org.assertj.core.api.Assertions.*;

class BreakoutV5ResearchTest {
 @Test void canonicalSplitIsCompleteChronologicalAndDisjoint() throws Exception {
  var s=com.sree.swingengine.market.calendar.NseTradingCalendar.loadDefault()
          .tradingSessionsBetween(FrozenResearchDataset.START,FrozenResearchDataset.END);var a=s.subList(0,204);var b=s.subList(204,307);
  assertThat(a).hasSize(204).doesNotContainAnyElementsOf(b);assertThat(b).hasSize(103);
  assertThat(a.getFirst()).isEqualTo(LocalDate.parse("2024-01-04"));assertThat(a.getLast()).isEqualTo(LocalDate.parse("2024-10-29"));
  assertThat(b.getFirst()).isEqualTo(LocalDate.parse("2024-10-30"));assertThat(b.getLast()).isEqualTo(FrozenResearchDataset.END);
 }
 @Test void boundedHistoryCannotExposeDevBToDiagnosis(){
  var cut=LocalDate.parse("2024-10-29");var future=cut.plusDays(1);
  var h=new BacktestEngine.History(Stock.builder().symbol("TEST").build(),List.of(DailyPrice.builder().tradingDate(cut).build(),DailyPrice.builder().tradingDate(future).build()),List.of(DailyIndicator.builder().tradingDate(cut).build(),DailyIndicator.builder().tradingDate(future).build()));
  var bounded=BreakoutV5Research.bounded(h,cut);
  assertThat(bounded.prices()).extracting(DailyPrice::getTradingDate).containsExactly(cut);
  assertThat(bounded.indicators()).extracting(DailyIndicator::getTradingDate).containsExactly(cut);
  assertThat(h.prices()).hasSize(2);
 }
 @Test void noCandidateAndUnknownConceptCannotUnlockConfirmation(){
  assertThatThrownBy(()->BreakoutV5Research.requireSelection("NONE")).hasMessageContaining("locked");
  assertThatThrownBy(()->BreakoutV5Research.requireSelection("TUNED")).hasMessageContaining("locked");
  assertThatCode(()->BreakoutV5Research.requireSelection("HOLD")).doesNotThrowAnyException();
 }
 @Test void pinnedDataMatchesAndStoppedV5SeesOnlyTheNewFamilyAsSourceDrift() throws Exception {
  // V1 remains reproducible against its archived calculation sources after the canonical calendar is versioned forward.
  if(Files.exists(BreakoutV5Research.ROOT.resolve("manifest.json")))
   FrozenResearchDataset.verify(BreakoutV5Research.ROOT,BreakoutV5Research.PIN,
           BreakoutV5Research.ROOT.resolve("sources"));
  var locked=Files.readString(BreakoutV5Research.OUT.resolve("pre-outcome-source-lock.txt"));
  var added=new StringBuilder();
  for(var newFamily:List.of(
          Path.of("src/main/java/com/sree/swingengine/backtest/redesign/MeanReversionV1Concept.java"),
          Path.of("src/main/java/com/sree/swingengine/backtest/redesign/MomentumContinuationV1Concept.java"),
          Path.of("src/main/java/com/sree/swingengine/backtest/redesign/TrendPullbackV1Concept.java")))
   added.append(newFamily).append('=').append(FrozenResearchDataset.sha256(newFamily)).append('\n');
  var current=BreakoutV5Research.codePin();
  assertThat(current).isNotEqualTo(locked);
  for(var line:added.toString().lines().toList())current=current.replace(line+"\n","");
  assertThat(current).isEqualTo(locked);
 }
 @Test void frozenEligibilityIsDeterministic() throws Exception {
  Assumptions.assumeTrue(Files.exists(BreakoutV5Research.ROOT.resolve("development-eligibility.csv.gz")),
          "Frozen research snapshots are intentionally kept outside the public source repository");
  var first=BreakoutV5Research.eligibility();assertThat(first).hasSize(86040).isEqualTo(BreakoutV5Research.eligibility());
  assertThat(first).allMatch(s->!LocalDate.parse(s.substring(s.lastIndexOf('@')+1)).isAfter(FrozenResearchDataset.END));
 }
}
