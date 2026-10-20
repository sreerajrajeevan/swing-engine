package com.sree.swingengine.historical.importer;

import com.sree.swingengine.historical.model.BhavcopyFormat;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.springframework.stereotype.Component;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

@Component
public class CmBhavcopyParser {
    private static final Set<String> OLD_HEADERS = Set.of(
            "SYMBOL", "SERIES", "OPEN", "HIGH", "LOW", "CLOSE", "LAST", "PREVCLOSE",
            "TOTTRDQTY", "TOTTRDVAL", "TIMESTAMP", "TOTALTRADES", "ISIN");
    private static final Set<String> UDIF_HEADERS = Set.of(
            "TradDt", "ISIN", "TckrSymb", "SctySrs", "OpnPric", "HghPric", "LwPric",
            "ClsPric", "LastPric", "PrvsClsgPric", "TtlTradgVol", "TtlTrfVal", "TtlNbOfTxsExctd");
    private static final DateTimeFormatter OLD_DATE = new DateTimeFormatterBuilder()
            .parseCaseInsensitive().appendPattern("dd-MMM-uuuu").toFormatter(Locale.ENGLISH);

    public Probe probe(Path path) throws IOException {
        String sha256 = sha256(path);
        try (CSVParser parser = open(path)) {
            BhavcopyFormat format = detect(parser);
            Iterator<CSVRecord> rows = parser.iterator();
            if (!rows.hasNext()) throw new IllegalArgumentException("Bhavcopy has no data rows");
            LocalDate date = parseDate(value(rows.next(), fields(format).date()), format);
            return new Probe(path, date, sha256, format);
        }
    }

    public ParsedFile parse(Probe probe) throws IOException {
        String currentSha = sha256(probe.path());
        if (!currentSha.equals(probe.sha256()))
            throw new IllegalStateException("Source changed after discovery: " + probe.path().getFileName());
        List<ParsedRow> rows = new ArrayList<>();
        LocalDate fileDate = null;
        try (CSVParser parser = open(probe.path())) {
            BhavcopyFormat detected = detect(parser);
            if (detected != probe.format()) throw new IllegalStateException("Source format changed after discovery");
            Fields field = fields(detected);
            for (CSVRecord record : parser) {
                LocalDate rowDate = parseDate(value(record, field.date()), detected);
                if (fileDate == null) fileDate = rowDate;
                else if (!fileDate.equals(rowDate))
                    throw new IllegalArgumentException("trade-date disagreement: " + fileDate + " and " + rowDate
                            + " at source row " + (record.getRecordNumber() + 1));
                rows.add(new ParsedRow(record.getRecordNumber() + 1, rowDate,
                        value(record, field.symbol()), value(record, field.series()), value(record, field.isin()),
                        value(record, field.open()), value(record, field.high()), value(record, field.low()),
                        value(record, field.close()), value(record, field.last()), value(record, field.prevClose()),
                        value(record, field.quantity()), value(record, field.value()), value(record, field.totalTrades()),
                        rawValues(record)));
            }
        }
        if (fileDate == null) throw new IllegalArgumentException("Bhavcopy has no data rows");
        if (!fileDate.equals(probe.tradeDate()))
            throw new IllegalStateException("Source trade date changed after discovery");
        return new ParsedFile(probe.path(), probe.sha256(), fileDate, probe.format(), List.copyOf(rows));
    }

    /** Probe a one-member official NSE CM ZIP while retaining the archive's filename and SHA. */
    public Probe probeArchive(Path archive) throws IOException {
        String archiveSha = sha256(archive);
        Path csv = extractSingleCsv(archive);
        try {
            Probe inner = probe(csv);
            return new Probe(archive, inner.tradeDate(), archiveSha, inner.format());
        } finally {
            Files.deleteIfExists(csv);
        }
    }

    /** Parse a CM ZIP and bind every row to the immutable original archive artifact. */
    public ParsedFile parseArchive(Probe archiveProbe) throws IOException {
        if (!sha256(archiveProbe.path()).equals(archiveProbe.sha256()))
            throw new IllegalStateException("Source archive changed after discovery: " + archiveProbe.path().getFileName());
        Path csv = extractSingleCsv(archiveProbe.path());
        try {
            Probe innerProbe = probe(csv);
            if (!innerProbe.tradeDate().equals(archiveProbe.tradeDate()) || innerProbe.format() != archiveProbe.format())
                throw new IllegalStateException("Source archive content changed after discovery");
            ParsedFile parsed = parse(innerProbe);
            return new ParsedFile(archiveProbe.path(), archiveProbe.sha256(), parsed.tradeDate(), parsed.format(), parsed.rows());
        } finally {
            Files.deleteIfExists(csv);
        }
    }

    private static Path extractSingleCsv(Path archive) throws IOException {
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            List<? extends ZipEntry> csvEntries = Collections.list(zip.entries()).stream()
                    .filter(entry -> !entry.isDirectory() && entry.getName().toLowerCase(Locale.ROOT).endsWith(".csv"))
                    .toList();
            if (csvEntries.size() != 1) throw new IllegalArgumentException("CM archive must contain exactly one CSV member");
            Path temp = Files.createTempFile("nse-cm-", ".csv");
            try (var in = zip.getInputStream(csvEntries.getFirst())) {
                Files.copy(in, temp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException | RuntimeException error) {
                Files.deleteIfExists(temp);
                throw error;
            }
            return temp;
        }
    }

    private static CSVParser open(Path path) throws IOException {
        Reader source = Files.newBufferedReader(path, StandardCharsets.UTF_8);
        PushbackReader reader = new PushbackReader(source, 1);
        int first = reader.read();
        if (first != 0xFEFF && first != -1) reader.unread(first);
        return CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).setAllowMissingColumnNames(true)
                .setIgnoreEmptyLines(true).setIgnoreSurroundingSpaces(true).setTrim(false).build().parse(reader);
    }

    private static BhavcopyFormat detect(CSVParser parser) {
        Set<String> actual = new HashSet<>();
        parser.getHeaderNames().forEach(header -> actual.add(header.trim()));
        if (actual.containsAll(OLD_HEADERS)) return BhavcopyFormat.OLD_CM_BHAVCOPY;
        if (actual.containsAll(UDIF_HEADERS)) return BhavcopyFormat.UDIF_CM_BHAVCOPY;
        Set<String> oldMissing = new TreeSet<>(OLD_HEADERS); oldMissing.removeAll(actual);
        Set<String> udifMissing = new TreeSet<>(UDIF_HEADERS); udifMissing.removeAll(actual);
        throw new IllegalArgumentException("Unsupported CM bhavcopy headers; old missing=" + oldMissing
                + ", UDiFF missing=" + udifMissing);
    }

    private static Fields fields(BhavcopyFormat format) {
        return switch (format) {
            case OLD_CM_BHAVCOPY -> new Fields("TIMESTAMP", "SYMBOL", "SERIES", "ISIN", "OPEN", "HIGH",
                    "LOW", "CLOSE", "LAST", "PREVCLOSE", "TOTTRDQTY", "TOTTRDVAL", "TOTALTRADES");
            case UDIF_CM_BHAVCOPY -> new Fields("TradDt", "TckrSymb", "SctySrs", "ISIN", "OpnPric", "HghPric",
                    "LwPric", "ClsPric", "LastPric", "PrvsClsgPric", "TtlTradgVol", "TtlTrfVal",
                    "TtlNbOfTxsExctd");
        };
    }

    private static String value(CSVRecord record, String name) { return record.get(name).trim(); }

    private static LocalDate parseDate(String value, BhavcopyFormat format) {
        try {
            return switch (format) {
                case OLD_CM_BHAVCOPY -> LocalDate.parse(value, OLD_DATE);
                case UDIF_CM_BHAVCOPY -> LocalDate.parse(value, DateTimeFormatter.ISO_LOCAL_DATE);
            };
        } catch (RuntimeException error) {
            throw new IllegalArgumentException("Invalid trade date: " + value, error);
        }
    }

    private static String rawValues(CSVRecord record) {
        try {
            StringWriter output = new StringWriter();
            try (CSVPrinter printer = new CSVPrinter(output, CSVFormat.DEFAULT)) {
                printer.printRecord(record);
            }
            return output.toString().stripTrailing();
        } catch (IOException impossible) {
            throw new UncheckedIOException(impossible);
        }
    }

    private static String sha256(Path path) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = Files.newInputStream(path)) {
                byte[] buffer = new byte[64 * 1024]; int read;
                while ((read = input.read(buffer)) >= 0) if (read > 0) digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    record Fields(String date, String symbol, String series, String isin, String open, String high, String low,
                  String close, String last, String prevClose, String quantity, String value, String totalTrades) {}

    public record Probe(Path path, LocalDate tradeDate, String sha256, BhavcopyFormat format) {}
    public record ParsedFile(Path path, String sha256, LocalDate tradeDate, BhavcopyFormat format,
                             List<ParsedRow> rows) {}
    public record ParsedRow(long sourceRowNumber, LocalDate tradeDate, String symbol, String series, String isin,
                            String open, String high, String low, String close, String last, String prevClose,
                            String tradedQuantity, String tradedValue, String totalTrades, String rawValues) {}
}
