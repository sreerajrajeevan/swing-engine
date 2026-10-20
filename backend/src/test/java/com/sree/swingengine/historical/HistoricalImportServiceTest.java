package com.sree.swingengine.historical;

import com.sree.swingengine.historical.importer.*;
import com.sree.swingengine.historical.model.InstrumentClassification;
import com.sree.swingengine.historical.model.BhavcopyFormat;
import com.sree.swingengine.historical.model.SourceType;
import com.sree.swingengine.historical.repository.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;

import java.math.BigDecimal;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.*;

@DataJpaTest
@Import({PrZipImportService.class, CmBhavcopyParser.class, HistoricalImportFileService.class, HistoricalImportService.class})
class HistoricalImportServiceTest {
    @Autowired HistoricalImportService service;
    @Autowired CmBhavcopyParser parser;
    @Autowired SourceArtifactRepository artifacts;
    @Autowired SecurityIdentityRepository identities;
    @Autowired HistoricalDailyPriceRepository prices;
    @Autowired HistoricalImportQuarantineRepository quarantines;
    @TempDir Path temp;

    @Test void importsDirectoryInTradeDateOrderAndReportsDataQualityWithoutGuessingIdentity() throws Exception {
        Files.copy(resource("cm05NOV2018bhav.csv"), temp.resolve("a-later.csv"));
        Files.copy(resource("cm03JUN2015bhav.csv"), temp.resolve("z-earlier.csv"));

        HistoricalImportSummary result = service.importPath(temp);

        assertThat(result.files()).isEqualTo(2);
        assertThat(result.filesImported()).isEqualTo(2);
        assertThat(result.filesFailed()).isZero();
        assertThat(result.dates()).containsExactly(LocalDate.of(2015, 6, 3), LocalDate.of(2018, 11, 5));
        assertThat(result.rows()).isEqualTo(16);
        assertThat(result.eqRows()).isEqualTo(14);
        assertThat(result.importedRows()).isEqualTo(7);
        assertThat(result.identitiesCreated()).isEqualTo(7);
        assertThat(result.mappingChanges()).isEqualTo(2);
        assertThat(result.quarantinedRows()).isEqualTo(7);
        assertThat(result.quarantineReasons()).containsKeys("MISSING_ISIN", "INVALID_PRICES",
                "NEGATIVE_TRADED_QUANTITY", "NEGATIVE_TRADED_VALUE", "DUPLICATE_SYMBOL_DATE",
                "DUPLICATE_ISIN_DATE", "CONFLICTING_SYMBOL_ISIN_MAPPING");
        assertThat(prices.count()).isEqualTo(7);
        assertThat(quarantines.count()).isEqualTo(7);
        assertThat(identities.findAll()).allSatisfy(identity ->
                assertThat(identity.getInstrumentClassification()).isEqualTo(InstrumentClassification.UNKNOWN));

        var alpha = prices.findTopBySymbolAndIsinAndSeriesOrderByTradeDateDesc(
                "ALPHA", "INE000A01001", "EQ").orElseThrow();
        assertThat(alpha.getOpen()).isEqualByComparingTo(new BigDecimal("100.10"));
        assertThat(alpha.getTradedValue()).isEqualByComparingTo(new BigDecimal("1275000.55"));
        assertThat(alpha.getSourceArtifact().getSourceType()).isEqualTo(SourceType.NSE_CM_BHAVCOPY);
        assertThat(alpha.getSourceArtifact().getFormatVersion())
                .isEqualTo(BhavcopyFormat.OLD_CM_BHAVCOPY.name());
        assertThat(alpha.getRawSourceValues()).contains("ALPHA,EQ,100.10");
        assertThat(alpha.getSecurity().getSecurityId()).isNotNull();
    }

    @Test void sameSourceShaIsIdempotent() throws Exception {
        Path file = resource("cm03JUN2015bhav.csv");
        assertThat(service.importPath(file).importedRows()).isEqualTo(3);

        HistoricalImportSummary rerun = service.importPath(file);

        assertThat(rerun.filesSkipped()).isEqualTo(1);
        assertThat(rerun.importedRows()).isZero();
        assertThat(rerun.identitiesCreated()).isZero();
        assertThat(artifacts.count()).isEqualTo(1);
        assertThat(prices.count()).isEqualTo(3);
        assertThat(identities.count()).isEqualTo(3);
    }

    @Test void importsOfficialCmZipWithArchiveShaAndFilenameAndIsIdempotent() throws Exception {
        Path csv = resource("cm03JUN2015bhav.csv");
        Path zip = temp.resolve("cm03JUN2015bhav.csv.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            out.putNextEntry(new ZipEntry("cm03JUN2015bhav.csv"));
            Files.copy(csv, out);
            out.closeEntry();
        }
        String archiveSha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(zip)));

        HistoricalImportSummary imported = service.importPath(zip);
        assertThat(imported.filesImported()).isEqualTo(1);
        assertThat(imported.filesFailed()).isZero();
        assertThat(imported.importedRows()).isEqualTo(3);
        var artifact = artifacts.findAll().getFirst();
        assertThat(artifact.getSourceFilename()).isEqualTo("cm03JUN2015bhav.csv.zip");
        assertThat(artifact.getSha256()).isEqualTo(archiveSha);
        assertThat(artifact.getSourceType()).isEqualTo(SourceType.NSE_CM_BHAVCOPY);

        HistoricalImportSummary rerun = service.importPath(zip);
        assertThat(rerun.filesSkipped()).isEqualTo(1);
        assertThat(rerun.importedRows()).isZero();
        assertThat(artifacts.count()).isEqualTo(1);
        assertThat(prices.count()).isEqualTo(3);
    }

    @Test void rejectsAFileWhoseRowsDisagreeOnTradeDateBeforePersistingAnything() throws Exception {
        HistoricalImportSummary result = service.importPath(resource("cm-mixed-dates.csv"));

        assertThat(result.filesFailed()).isEqualTo(1);
        assertThat(result.errors()).singleElement().asString().contains("trade-date disagreement");
        assertThat(artifacts.count()).isZero();
        assertThat(prices.count()).isZero();
    }

    @Test void parserRequiresTheVerifiedOldFormatHeaders() throws Exception {
        Path invalid = temp.resolve("invalid.csv");
        Files.writeString(invalid, "SYMBOL,SERIES,TIMESTAMP\nABC,EQ,03-JUN-2015\n");
        assertThatThrownBy(() -> parser.probe(invalid)).hasMessageContaining("Unsupported CM bhavcopy headers");
    }

    @Test void autoDetectsUdiffAndMapsItToTheSameCanonicalRawPriceModel() throws Exception {
        Path file = resource("BhavCopy_NSE_CM_0_0_0_20240708_F_0000.csv");
        assertThat(parser.probe(file).format()).isEqualTo(BhavcopyFormat.UDIF_CM_BHAVCOPY);

        HistoricalImportSummary result = service.importPath(file);

        assertThat(result.rows()).isEqualTo(3);
        assertThat(result.eqRows()).isEqualTo(2);
        assertThat(result.importedRows()).isEqualTo(2);
        assertThat(result.identitiesCreated()).isEqualTo(2);
        assertThat(result.quarantinedRows()).isZero();
        var beta = prices.findTopBySymbolAndIsinAndSeriesOrderByTradeDateDesc(
                "UDIFFB", "INE000U01002", "EQ").orElseThrow();
        assertThat(beta.getTradeDate()).isEqualTo(LocalDate.of(2024, 7, 8));
        assertThat(beta.getOpen()).isEqualByComparingTo("50.00");
        assertThat(beta.getHigh()).isEqualByComparingTo("51.75");
        assertThat(beta.getLow()).isEqualByComparingTo("49.25");
        assertThat(beta.getClose()).isEqualByComparingTo("51.20");
        assertThat(beta.getLast()).isEqualByComparingTo("51.10");
        assertThat(beta.getPrevClose()).isEqualByComparingTo("49.90");
        assertThat(beta.getTradedQuantity()).isEqualTo(4567);
        assertThat(beta.getTradedValue()).isEqualByComparingTo("231456.70");
        assertThat(beta.getTotalTrades()).isEqualTo(321);
        assertThat(beta.getRawSourceValues()).contains("\"UDiFF Beta, Limited\"");
        assertThat(beta.getSourceArtifact().getFormatVersion())
                .isEqualTo(BhavcopyFormat.UDIF_CM_BHAVCOPY.name());
        assertThat(beta.getSecurity().getInstrumentClassification())
                .isEqualTo(InstrumentClassification.UNKNOWN);
    }

    private Path resource(String name) throws URISyntaxException {
        return Path.of(requireNonNull(getClass().getResource("/historical/" + name)).toURI());
    }

    private static <T> T requireNonNull(T value) {
        if (value == null) throw new IllegalStateException("Missing test resource");
        return value;
    }
}
