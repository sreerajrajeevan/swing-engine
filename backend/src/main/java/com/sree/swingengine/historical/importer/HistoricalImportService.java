package com.sree.swingengine.historical.importer;

import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Stream;

@Service
public class HistoricalImportService {
    private final PrZipImportService prImporter;
    private final CmBhavcopyParser parser;
    private final HistoricalImportFileService fileImporter;

    public HistoricalImportService(CmBhavcopyParser parser, HistoricalImportFileService fileImporter, PrZipImportService prImporter) {
        this.prImporter = prImporter;
        this.parser = parser;
        this.fileImporter = fileImporter;
    }

    public HistoricalImportSummary importPath(Path input) {
        List<Path> files = discover(input);
        List<String> errors = new ArrayList<>();
        List<PrZipImportService.Report> prReports = new ArrayList<>();
        List<CmBhavcopyParser.Probe> probes = new ArrayList<>();
        int failed = 0;
        for (Path file : files) {
            try {
                String name = file.getFileName().toString();
                if (name.matches("(?i)PR[0-9]{6}\\.zip")) prReports.add(prImporter.importZip(file));
                else if (name.matches("(?i)cm[0-9]{2}[A-Z]{3}[0-9]{4}bhav\\.csv\\.zip")) probes.add(parser.probeArchive(file));
                else if (!file.toString().toLowerCase(Locale.ROOT).endsWith(".zip")) probes.add(parser.probe(file));
                else throw new IllegalArgumentException("Unsupported ZIP filename; expected PRddmmyy.zip or CM bhavcopy archive");
            }
            catch (Exception error) {
                failed++;
                errors.add(file.getFileName() + ": " + rootMessage(error));
            }
        }
        probes.sort(Comparator.comparing(CmBhavcopyParser.Probe::tradeDate)
                .thenComparing(probe -> probe.path().getFileName().toString()));

        int imported = 0, skipped = 0;
        long rows = 0, eqRows = 0, importedRows = 0, identitiesCreated = 0;
        long mappingChanges = 0, quarantinedRows = 0;
        Set<LocalDate> dates = new TreeSet<>();
        Set<String> symbols = new HashSet<>(), isins = new HashSet<>();
        Map<String, Long> reasons = new TreeMap<>();
        for (CmBhavcopyParser.Probe probe : probes) {
            try {
                if (fileImporter.isImported(probe.sha256())) {
                    skipped++;
                    dates.add(probe.tradeDate());
                    continue;
                }
                var parsed = probe.path().getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip")
                        ? parser.parseArchive(probe) : parser.parse(probe);
                var result = fileImporter.importFile(parsed);
                if (result.skipped()) skipped++;
                else imported++;
                dates.add(result.date());
                rows += result.rows();
                eqRows += result.eqRows();
                importedRows += result.importedRows();
                identitiesCreated += result.identitiesCreated();
                mappingChanges += result.mappingChanges();
                quarantinedRows += result.quarantinedRows();
                symbols.addAll(result.symbols());
                isins.addAll(result.isins());
                result.quarantineReasons().forEach((reason, count) -> reasons.merge(reason, count, Long::sum));
            } catch (Exception error) {
                failed++;
                errors.add(probe.path().getFileName() + ": " + rootMessage(error));
            }
        }
        return new HistoricalImportSummary(files.size(), imported, skipped, failed, List.copyOf(dates),
                rows, eqRows, importedRows, identitiesCreated, symbols.size(), isins.size(), mappingChanges,
                quarantinedRows, Map.copyOf(reasons), List.copyOf(errors), List.copyOf(prReports));
    }

    private static List<Path> discover(Path input) {
        if (input == null) throw new IllegalArgumentException("--path is required");
        Path normalized = input.toAbsolutePath().normalize();
        if (Files.isRegularFile(normalized)) return List.of(normalized);
        if (!Files.isDirectory(normalized)) throw new IllegalArgumentException("Import path does not exist: " + normalized);
        try (Stream<Path> entries = Files.list(normalized)) {
            List<Path> files = entries.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).matches(".*\\.(csv|zip)"))
                    .sorted(Comparator.comparing(path -> path.getFileName().toString())).toList();
            if (files.isEmpty()) throw new IllegalArgumentException("No CSV files found in " + normalized);
            return files;
        } catch (IOException error) {
            throw new IllegalStateException("Cannot list import directory " + normalized, error);
        }
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null) current = current.getCause();
        return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
    }
}
