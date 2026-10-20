package com.sree.swingengine.historical.importer;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

public record HistoricalImportSummary(
        int files, int filesImported, int filesSkipped, int filesFailed,
        List<LocalDate> dates, long rows, long eqRows, long importedRows,
        long identitiesCreated, int uniqueSymbols, int uniqueIsins, long mappingChanges,
        long quarantinedRows, Map<String, Long> quarantineReasons, List<String> errors, List<PrZipImportService.Report> prReports) {

    public String format() {
        String range = dates.isEmpty() ? "none" : dates.getFirst() + ".." + dates.getLast();
        return """
                HISTORICAL IMPORT
                  files: discovered=%d imported=%d skipped_sha=%d failed=%d
                  dates: count=%d range=%s
                  rows: source=%d eq=%d imported=%d quarantined=%d
                  universe: symbols=%d isins=%d identities_created=%d mapping_changes=%d
                  quarantine_reasons: %s
                  errors: %s
                """.formatted(files, filesImported, filesSkipped, filesFailed, dates.size(), range,
                rows, eqRows, importedRows, quarantinedRows, uniqueSymbols, uniqueIsins,
                identitiesCreated, mappingChanges, quarantineReasons, errors.isEmpty() ? "none" : errors) + "PR ZIP reports: " + prReports;
    }
}
