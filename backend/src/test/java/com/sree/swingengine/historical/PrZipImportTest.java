package com.sree.swingengine.historical;
import com.sree.swingengine.historical.importer.*;
import com.sree.swingengine.historical.model.*;
import com.sree.swingengine.historical.repository.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import java.nio.file.*;
import java.util.zip.*;
import static org.assertj.core.api.Assertions.*;
@DataJpaTest @Import(PrZipImportService.class)
class PrZipImportTest {
 @Autowired PrZipImportService service;
 @Autowired CorporateActionObservationRepository actions;
 @Autowired InstrumentClassificationObservationRepository instruments;
 @Autowired SourceArtifactRepository sources;
 @TempDir Path temp;
 Path fixture(String date) throws Exception {
 Path p=temp.resolve("PR"+date+".zip");
 try(ZipOutputStream zip=new ZipOutputStream(Files.newOutputStream(p))){
 add(zip,"Bc"+date+".csv","SERIES,SYMBOL,SECURITY,RECORD_DT,BC_STRT_DT,BC_END_DT,EX_DT,ND_STRT_DT,ND_END_DT,PURPOSE\nEQ,BANK,Bank,23/01/2015, , ,22/01/2015, , ,FV SPLT FRM RS 10 TO RS 2   \n");
 add(zip,"etf"+date+".csv","MARKET,SERIES,SYMBOL,SECURITY,PREVIOUS CLOSE PRICE,OPEN PRICE,HIGH PRICE,LOW PRICE,CLOSE PRICE,NET TRADED VALUE,NET TRADED QTY,TRADES,52 WEEK HIGH,52 WEEK LOW,UNDERLYING\nN,EQ,GOLD,Gold ETF,,,,,,,,,,,\n");
 add(zip,"sme"+date+".csv","MARKET,SERIES,SYMBOL,SECURITY,PREV_CL_PR,OPEN_PRICE,HIGH_PRICE,LOW_PRICE,CLOSE_PRICE,NET_TRDVAL,NET_TRDQTY,CORP_IND,HI_52_WK,LO_52_WK\nN,SM,MOMAI,Momai,,,,,,,,,,\n");
 add(zip,"An"+date+".txt","ignored announcements");
 }return p;
 }
 void add(ZipOutputStream zip,String name,String content)throws Exception{zip.putNextEntry(new ZipEntry(name));zip.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();}
 @Test void preservesObservationsGroupsActionsAndSkipsIdenticalZip()throws Exception{
 Path first=fixture("020115");var r=service.importZip(first);
 assertThat(r.bcObservations()).isEqualTo(1);assertThat(r.uniqueActions()).isEqualTo(1);
 assertThat(r.missing()).containsExactly("GOLD");assertThat(r.etfObservations()).isEqualTo(1);assertThat(r.smeObservations()).isEqualTo(1);
 assertThat(actions.findAll().getFirst().getPurposeRaw()).endsWith("   ");
 assertThat(actions.findAll().getFirst().getClassification()).isEqualTo(ActionClassification.SPLIT);
 assertThat(service.importZip(first).skipped()).isEqualTo(1);
 assertThat(service.importZip(fixture("050115")).duplicateObservations()).isEqualTo(1);
 assertThat(actions.count()).isEqualTo(2);assertThat(sources.count()).isEqualTo(2);assertThat(instruments.count()).isEqualTo(4);
 }
 @Test void verifiedReducedSchemasImportWithoutDateErrors() throws Exception {
 for(String filename:java.util.List.of("PR230320.zip","PR150724.zip","PR011026.zip")) {
 Path file=Path.of(getClass().getResource("/historical/pr/"+filename).toURI());
 var report=service.importZip(file);
 assertThat(report.errors()).isEmpty();assertThat(report.bcObservations()).isPositive();
 assertThat(report.schemas()).hasSize(3);assertThat(report.formatVersion()).isEqualTo(PrZipImportService.FORMAT_VERSION);
 }
 assertThat(actions.findAll()).allSatisfy(a->assertThat(a.getArchiveSessionDate()).isEqualTo(a.getSourceArtifact().getTradeDate()));
 }
 @Test void crossSeriesObservationsRemainSeparateAndUnknownDatesAreQuarantined() throws Exception {
 Path file=temp.resolve("PR011026.zip");
 try(ZipOutputStream zip=new ZipOutputStream(Files.newOutputStream(file))) {
 add(zip,"BC01102026.CSV","SERIES,SYMBOL,SECURITY,RECORD_DT,BC_STRT_DT,BC_END_DT,EX_DT,ND_STRT_DT,ND_END_DT,PURPOSE\nEQ,TEST,Test,2026-10-05,,,2026-10-02,,,BONUS 1:1\nBE,TEST,Test,05/10/2026,,,02/10/2026,,,BONUS 1:1\nEQ,BAD,Bad,Oct 5 2026,,,2026-10-02,,,BONUS\n");
 }
 var report=service.importZip(file);
 assertThat(report.bcObservations()).isEqualTo(2);
 assertThat(report.probableCrossSeriesDuplicates()).isEqualTo(1);
 assertThat(report.errors()).hasSize(1);
 assertThat(actions.count()).isEqualTo(2);
 assertThat(actions.findAll()).allSatisfy(a->assertThat(a.getExDate()).isEqualTo(java.time.LocalDate.of(2026,10,2)));
 }
 @Test void unknownInstrumentSchemaFailsExplicitly() throws Exception {
 Path file=temp.resolve("PR011026.zip");
 try(ZipOutputStream zip=new ZipOutputStream(Files.newOutputStream(file))) {
 add(zip,"ETF01102026.CSV","SERIES,SYMBOL,SECURITY,NEW_FIELD\nEQ,X,X,1\n");
 }
 assertThatThrownBy(()->service.importZip(file)).hasMessageContaining("Unknown schema");
 }
 @Test void ambiguousPurposeRemainsUnknown(){
 assertThat(ActionClassification.classify("BONUS AND DIVIDEND")).isEqualTo(ActionClassification.UNKNOWN);
 assertThat(ActionClassification.classify("Annual General Meeting")).isEqualTo(ActionClassification.AGM);
 assertThat(ActionClassification.classify("unrecognized")).isEqualTo(ActionClassification.UNKNOWN);
 }
}
