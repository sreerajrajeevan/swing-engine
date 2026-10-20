package com.sree.swingengine.historical.importer;

import com.sree.swingengine.historical.entity.*;
import com.sree.swingengine.historical.model.SourceType;
import com.sree.swingengine.historical.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class HistoricalImportFileService {
    private static final String EQ = "EQ";
    private final SourceArtifactRepository artifacts;
    private final SecurityIdentityRepository identities;
    private final SymbolHistoryRepository symbols;
    private final IdentifierHistoryRepository identifiers;
    private final HistoricalDailyPriceRepository prices;
    private final HistoricalImportQuarantineRepository quarantines;

    public HistoricalImportFileService(SourceArtifactRepository artifacts,
                                       SecurityIdentityRepository identities,
                                       SymbolHistoryRepository symbols,
                                       IdentifierHistoryRepository identifiers,
                                       HistoricalDailyPriceRepository prices,
                                       HistoricalImportQuarantineRepository quarantines) {
        this.artifacts = artifacts;
        this.identities = identities;
        this.symbols = symbols;
        this.identifiers = identifiers;
        this.prices = prices;
        this.quarantines = quarantines;
    }

    @Transactional(readOnly = true)
    public boolean isImported(String sha256) { return artifacts.existsBySha256(sha256); }

    @Transactional
    public FileImportResult importFile(CmBhavcopyParser.ParsedFile file) {
        if (artifacts.existsBySha256(file.sha256())) return FileImportResult.skipped(file.tradeDate());

        SourceArtifact artifact = artifacts.save(SourceArtifact.create(file.path().getFileName().toString(),
                file.tradeDate(), file.sha256(), Instant.now(), file.format().name(),
                SourceType.NSE_CM_BHAVCOPY));
        IdentityIndex index = identityIndex();
        List<HistoricalImportQuarantine> rejected = new ArrayList<>();
        List<HistoricalDailyPrice> accepted = new ArrayList<>();
        Set<String> dateSymbols = prices.findByTradeDateAndSeries(file.tradeDate(), EQ).stream()
                .map(HistoricalDailyPrice::getSymbol).collect(Collectors.toCollection(HashSet::new));
        Set<String> dateIsins = prices.findByTradeDateAndSeries(file.tradeDate(), EQ).stream()
                .map(HistoricalDailyPrice::getIsin).collect(Collectors.toCollection(HashSet::new));
        Set<String> uniqueSymbols = new HashSet<>(), uniqueIsins = new HashSet<>();
        Map<String, Long> reasons = new TreeMap<>();
        long eqRows = 0, mappingChanges = 0, identitiesCreated = 0;

        for (CmBhavcopyParser.ParsedRow row : file.rows()) {
            if (!EQ.equals(row.series())) continue;
            eqRows++;
            if (!row.symbol().isBlank()) uniqueSymbols.add(row.symbol());
            if (!row.isin().isBlank()) uniqueIsins.add(row.isin());
            List<String> issues = validate(row);
            if (!row.symbol().isBlank() && !dateSymbols.add(row.symbol())) issues.add("DUPLICATE_SYMBOL_DATE");
            if (!row.isin().isBlank() && !dateIsins.add(row.isin())) issues.add("DUPLICATE_ISIN_DATE");
            if (!issues.isEmpty()) {
                quarantine(artifact, row, issues, rejected, reasons);
                continue;
            }

            Resolution resolution = index.resolve(row.symbol(), row.isin(), row.tradeDate());
            if (resolution.conflict()) {
                quarantine(artifact, row, List.of("CONFLICTING_SYMBOL_ISIN_MAPPING"), rejected, reasons);
                continue;
            }
            if (resolution.mappingChange()) mappingChanges++;
            SecurityIdentity security = resolution.security();
            if (security == null) {
                security = identities.save(SecurityIdentity.unknown(Instant.now()));
                identitiesCreated++;
                SymbolHistory symbol = symbols.save(SymbolHistory.observed(
                        security, row.symbol(), row.tradeDate(), artifact));
                IdentifierHistory identifier = identifiers.save(IdentifierHistory.isinObserved(
                        security, row.isin(), row.tradeDate(), artifact));
                index.add(symbol, identifier);
            }
            NumericRow numeric = numeric(row);
            accepted.add(new HistoricalDailyPrice(security, artifact, row.sourceRowNumber(), row.tradeDate(),
                    row.symbol(), row.series(), row.isin(), numeric.open(), numeric.high(), numeric.low(),
                    numeric.close(), numeric.last(), numeric.prevClose(), numeric.quantity(), numeric.value(),
                    numeric.totalTrades(), row.rawValues()));
        }
        prices.saveAll(accepted);
        quarantines.saveAll(rejected);
        return new FileImportResult(file.tradeDate(), file.rows().size(), eqRows, accepted.size(),
                Set.copyOf(uniqueSymbols), Set.copyOf(uniqueIsins), mappingChanges, rejected.size(),
                identitiesCreated, Map.copyOf(reasons), false);
    }

    private IdentityIndex identityIndex() {
        return new IdentityIndex(symbols.findAll(), identifiers.findAll());
    }

    private static List<String> validate(CmBhavcopyParser.ParsedRow row) {
        List<String> issues = new ArrayList<>();
        if (row.symbol().isBlank()) issues.add("MISSING_SYMBOL");
        if (row.isin().isBlank()) issues.add("MISSING_ISIN");
        try {
            NumericRow n = numeric(row);
            if (!validDecimal(n.open()) || !validDecimal(n.high()) || !validDecimal(n.low())
                    || !validDecimal(n.close()) || !validDecimal(n.last()) || !validDecimal(n.prevClose())
                    || n.open().signum() <= 0 || n.high().signum() <= 0 || n.low().signum() <= 0
                    || n.close().signum() <= 0 || n.last().signum() <= 0 || n.prevClose().signum() <= 0
                    || n.high().compareTo(n.low()) < 0 || n.open().compareTo(n.low()) < 0
                    || n.open().compareTo(n.high()) > 0 || n.close().compareTo(n.low()) < 0
                    || n.close().compareTo(n.high()) > 0 || n.last().compareTo(n.low()) < 0
                    || n.last().compareTo(n.high()) > 0) issues.add("INVALID_PRICES");
            if (n.quantity() < 0) issues.add("NEGATIVE_TRADED_QUANTITY");
            if (!validDecimal(n.value())) issues.add("INVALID_TRADED_VALUE");
            else if (n.value().signum() < 0) issues.add("NEGATIVE_TRADED_VALUE");
            if (n.totalTrades() < 0) issues.add("INVALID_TOTAL_TRADES");
        } catch (NumberFormatException error) {
            issues.add("INVALID_NUMERIC_VALUE");
        }
        return issues;
    }

    private static boolean validDecimal(BigDecimal value) {
        return value.precision() <= 38 && Math.max(value.scale(), 0) <= 12;
    }

    private static NumericRow numeric(CmBhavcopyParser.ParsedRow row) {
        return new NumericRow(new BigDecimal(row.open()), new BigDecimal(row.high()), new BigDecimal(row.low()),
                new BigDecimal(row.close()), new BigDecimal(row.last()), new BigDecimal(row.prevClose()),
                Long.parseLong(row.tradedQuantity()), new BigDecimal(row.tradedValue()),
                Long.parseLong(row.totalTrades()));
    }

    private static void quarantine(SourceArtifact artifact, CmBhavcopyParser.ParsedRow row, List<String> issues,
                                   List<HistoricalImportQuarantine> output, Map<String, Long> reasons) {
        List<String> distinct = issues.stream().distinct().sorted().toList();
        distinct.forEach(issue -> reasons.merge(issue, 1L, Long::sum));
        output.add(new HistoricalImportQuarantine(artifact, row.sourceRowNumber(), row.tradeDate(),
                String.join("|", distinct), row.rawValues()));
    }

    record NumericRow(BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close, BigDecimal last,
                      BigDecimal prevClose, long quantity, BigDecimal value, long totalTrades) {}

    record Resolution(SecurityIdentity security, boolean mappingChange, boolean conflict) {}

    static final class IdentityIndex {
        private final Map<Pair, SecurityIdentity> exact = new HashMap<>();
        private final Map<String, NavigableMap<LocalDate, SecurityIdentity>> bySymbol = new HashMap<>();
        private final Map<String, NavigableMap<LocalDate, SecurityIdentity>> byIsin = new HashMap<>();

        IdentityIndex(List<SymbolHistory> symbolRows, List<IdentifierHistory> identifierRows) {
            Map<UUID, List<SymbolHistory>> symbolsBySecurity = symbolRows.stream()
                    .collect(Collectors.groupingBy(row -> row.getSecurity().getSecurityId()));
            Map<UUID, List<IdentifierHistory>> idsBySecurity = identifierRows.stream()
                    .filter(row -> IdentifierHistory.ISIN.equals(row.getIdentifierType()))
                    .collect(Collectors.groupingBy(row -> row.getSecurity().getSecurityId()));
            symbolRows.forEach(row -> put(bySymbol, row.getSymbol(), row.getObservedOn(), row.getSecurity()));
            identifierRows.stream().filter(row -> IdentifierHistory.ISIN.equals(row.getIdentifierType()))
                    .forEach(row -> put(byIsin, row.getIdentifierValue(), row.getObservedOn(), row.getSecurity()));
            symbolsBySecurity.forEach((securityId, symbolHistory) -> {
                List<IdentifierHistory> idHistory = idsBySecurity.getOrDefault(securityId, List.of());
                for (SymbolHistory symbol : symbolHistory) for (IdentifierHistory identifier : idHistory)
                    if (symbol.getObservedOn().equals(identifier.getObservedOn()))
                        exact.put(new Pair(symbol.getSymbol(), identifier.getIdentifierValue()), symbol.getSecurity());
            });
        }

        Resolution resolve(String symbol, String isin, LocalDate date) {
            SecurityIdentity known = exact.get(new Pair(symbol, isin));
            if (known != null) return new Resolution(known, false, false);
            SecurityIdentity symbolIdentity = prior(bySymbol.get(symbol), date);
            SecurityIdentity isinIdentity = prior(byIsin.get(isin), date);
            if (symbolIdentity != null && isinIdentity != null
                    && !symbolIdentity.getSecurityId().equals(isinIdentity.getSecurityId()))
                return new Resolution(null, false, true);
            if (symbolIdentity != null && isinIdentity != null)
                return new Resolution(symbolIdentity, true, false);
            return new Resolution(null, symbolIdentity != null || isinIdentity != null, false);
        }

        void add(SymbolHistory symbol, IdentifierHistory identifier) {
            exact.put(new Pair(symbol.getSymbol(), identifier.getIdentifierValue()), symbol.getSecurity());
            put(bySymbol, symbol.getSymbol(), symbol.getObservedOn(), symbol.getSecurity());
            put(byIsin, identifier.getIdentifierValue(), identifier.getObservedOn(), identifier.getSecurity());
        }

        private static SecurityIdentity prior(NavigableMap<LocalDate, SecurityIdentity> rows, LocalDate date) {
            if (rows == null) return null;
            Map.Entry<LocalDate, SecurityIdentity> entry = rows.floorEntry(date);
            return entry == null ? null : entry.getValue();
        }

        private static void put(Map<String, NavigableMap<LocalDate, SecurityIdentity>> target,
                                String key, LocalDate date, SecurityIdentity security) {
            target.computeIfAbsent(key, ignored -> new TreeMap<>()).put(date, security);
        }
    }

    record Pair(String symbol, String isin) {}

    public record FileImportResult(LocalDate date, long rows, long eqRows, long importedRows,
                                   Set<String> symbols, Set<String> isins, long mappingChanges,
                                   long quarantinedRows, long identitiesCreated,
                                   Map<String, Long> quarantineReasons, boolean skipped) {
        static FileImportResult skipped(LocalDate date) {
            return new FileImportResult(date, 0, 0, 0, Set.of(), Set.of(), 0, 0, 0, Map.of(), true);
        }
    }
}
