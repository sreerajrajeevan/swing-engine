package com.sree.swingengine.ops;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sree.swingengine.backtest.*;
import com.sree.swingengine.backtest.data.FrozenResearchDataset;
import com.sree.swingengine.market.calendar.NseTradingCalendar;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;

@Service
public class ResearchConsoleService {
    private final ResearchCatalogService catalog;
    private final ResearchClaimGuard claims;
    private final OpsResearchProperties properties;
    private final BacktestEngine engine;
    private final NseTradingCalendar calendar;
    private final ObjectMapper mapper;

    public ResearchConsoleService(ResearchCatalogService catalog, ResearchClaimGuard claims,
                                  OpsResearchProperties properties, BacktestEngine engine,
                                  NseTradingCalendar calendar, ObjectMapper mapper) {
        this.catalog = catalog; this.claims = claims; this.properties = properties;
        this.engine = engine; this.calendar = calendar; this.mapper = mapper;
    }

    public String list() { return catalog.format(); }

    public String run() {
        require(properties.getDatasetId(), "ops.research.dataset-id");
        require(properties.getStrategyId(), "ops.research.strategy-id");
        require(properties.getPartition(), "ops.research.partition");
        if (properties.getIntent() == null) throw new IllegalStateException("Explicit ops.research.intent is required");

        var dataset = catalog.dataset(properties.getDatasetId());
        var strategy = catalog.strategy(properties.getStrategyId());
        var partition = catalog.partition(dataset, properties.getPartition());
        var datasetCheck = catalog.verifyDataset(dataset);
        var strategyCheck = catalog.verifyStrategy(strategy);
        if (!datasetCheck.valid()) throw new IllegalStateException("Dataset verification failed: " + datasetCheck.detail());
        if (!strategyCheck.valid()) throw new IllegalStateException("Strategy verification failed: " + strategyCheck.detail());
        var access = ResearchAccessPolicy.authorize(partition.status(), properties.getIntent());
        String runLabel = access.runLabel();
        if (!strategy.executable()) {
            if (access.claimRequired())
                throw new IllegalStateException("Archive-only strategy cannot consume a protected partition claim");
            var archived = strategy.archivedResults().get(dataset.id() + ":" + partition.id());
            if (archived == null)
                throw new IllegalStateException("No frozen archived result exists for this strategy/dataset/partition");
            String report = archivedReport(dataset, strategy, partition, archived);
            persist(report, dataset, strategy, partition);
            return report;
        }
        if (access.claimRequired()) {
            Path claimFile = protectedClaimPath(properties.getClaimFile());
            claims.consume(claimFile, new ResearchClaimGuard.Request(dataset.id(), dataset.manifestSha256(),
                    strategy.id(), strategy.sha256(), partition.id()));
        }

        var histories = load(dataset, partition);
        var sessions = calendar.tradingSessionsBetween(partition.start(), partition.end());
        var costs = new BacktestConfig.Costs(true, new BigDecimal("5"), new BigDecimal("5"),
                new BigDecimal("10"));
        var result = engine.run(histories, sessions, BacktestConfig.defaults(partition.start(), partition.end(), costs));
        String report = format(runLabel, dataset, strategy, partition, result);
        persist(report, dataset, strategy, partition);
        return report;
    }

    private String archivedReport(ResearchCatalogService.DatasetSpec dataset,
                                  ResearchCatalogService.StrategySpec strategy,
                                  ResearchCatalogService.PartitionSpec partition,
                                  ResearchCatalogService.ArchivedResult archived) {
        try {
            Path path = catalog.repositoryRoot().resolve(archived.path()).normalize();
            if (!path.startsWith(catalog.repositoryRoot()) || !Files.isRegularFile(path)
                    || !ResearchCatalogService.sha256(path).equals(archived.sha256()))
                throw new IllegalStateException("Frozen result artifact fingerprint mismatch");
            return "ARCHIVED FROZEN RESULT - NOT RERUN / NOT FRESH EVIDENCE\n"
                    + "Dataset: " + dataset.id() + "\nDataset hash: " + dataset.manifestSha256()
                    + "\nStrategy: " + strategy.id() + "\nStrategy hash: " + strategy.sha256()
                    + "\nPartition: " + partition.id() + " " + partition.start() + ".." + partition.end()
                    + " status=" + partition.status() + "\nArchived result hash: " + archived.sha256()
                    + "\n\n" + Files.readString(path);
        } catch (Exception e) {
            if (e instanceof IllegalStateException state) throw state;
            throw new IllegalStateException("Cannot read frozen archived result", e);
        }
    }

    private List<BacktestEngine.History> load(ResearchCatalogService.DatasetSpec dataset,
                                              ResearchCatalogService.PartitionSpec partition) {
        Path root = catalog.repositoryRoot().resolve("research-data").resolve(dataset.id()).normalize();
        Path file = root.resolve(partition.snapshotFile()).normalize();
        if (!file.startsWith(root) || !Files.isRegularFile(file))
            throw new IllegalStateException("Missing or unsafe partition snapshot");
        var histories = new ArrayList<BacktestEngine.History>();
        var symbols = new HashSet<String>();
        try (var reader = new BufferedReader(new InputStreamReader(
                new GZIPInputStream(Files.newInputStream(file)), StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null;) {
                var row = mapper.readValue(line, FrozenResearchDataset.HistoryRow.class);
                if (row.stock() == null || row.stock().getSymbol() == null || !symbols.add(row.stock().getSymbol()))
                    throw new IllegalStateException("Invalid or duplicate snapshot symbol");
                var priceDates = row.prices().stream().map(p -> p.getTradingDate()).collect(Collectors.toCollection(TreeSet::new));
                var indicatorDates = row.indicators().stream().map(i -> i.getTradingDate()).collect(Collectors.toCollection(TreeSet::new));
                if (priceDates.size() != row.prices().size() || indicatorDates.size() != row.indicators().size()
                        || !priceDates.equals(indicatorDates) || priceDates.stream().anyMatch(d -> d.isAfter(partition.end())))
                    throw new IllegalStateException("Unaligned, duplicate, or future snapshot rows for " + row.stock().getSymbol());
                histories.add(new BacktestEngine.History(row.stock(), List.copyOf(row.prices()), List.copyOf(row.indicators())));
            }
        } catch (Exception e) {
            if (e instanceof IllegalStateException state) throw state;
            throw new IllegalStateException("Cannot load frozen partition", e);
        }
        return List.copyOf(histories);
    }

    private String format(String label, ResearchCatalogService.DatasetSpec dataset,
                          ResearchCatalogService.StrategySpec strategy,
                          ResearchCatalogService.PartitionSpec partition, BacktestResult result) {
        var m = result.combined();
        var completed = result.trades().stream().filter(BacktestTrade::completed).toList();
        int symbols = (int) completed.stream().map(t -> t.plan().getSymbol()).distinct().count();
        var counts = completed.stream().collect(Collectors.groupingBy(t -> t.plan().getSymbol(), Collectors.counting()));
        double maxConcentration = completed.isEmpty() ? 0 : counts.values().stream().mapToLong(Long::longValue).max().orElse(0)
                / (double) completed.size();
        var withoutBestFive = remove(completed, bestFive(completed));
        var topTwo = counts.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed()
                .thenComparing(Map.Entry.comparingByKey())).limit(2).map(Map.Entry::getKey).collect(Collectors.toSet());
        var withoutTopTwo = completed.stream().filter(t -> !topTwo.contains(t.plan().getSymbol())).toList();

        return """
                RESEARCH RUN REPORT
                Run classification: %s
                Dataset: %s
                Dataset hash: %s
                Strategy: %s
                Strategy hash: %s
                Partition: %s %s..%s status=%s
                Signals/fills/completed: %d/%d/%d
                Distinct completed symbols: %d
                Wins/losses/breakeven: %d/%d/%d
                Win rate: %s
                Expectancy R: %s
                Profit factor: %s (%s)
                Average/median R: %s/%s
                Average win/loss R: %s/%s
                Stop/target/timeout rates: %s/%s/%s
                Average holding sessions: %s
                Maximum symbol concentration: %.6f
                Expectancy without best five trades: %s
                Expectancy without top two symbols: %s
                """.formatted(label, dataset.id(), dataset.manifestSha256(), strategy.id(), strategy.sha256(),
                partition.id(), partition.start(), partition.end(), partition.status(), m.signals(), m.filledTrades(),
                m.completedTrades(), symbols, m.wins(), m.losses(), m.breakeven(), m.winRate(), m.expectancyR(),
                m.profitFactor(), m.profitFactorStatus(), m.averageR(), m.medianR(), m.averageWinningR(),
                m.averageLosingR(), m.stopHitRate(), m.targetHitRate(), m.timeoutRate(), m.averageHoldingSessions(),
                maxConcentration, BacktestMetrics.calculate(withoutBestFive).expectancyR(),
                BacktestMetrics.calculate(withoutTopTwo).expectancyR()).strip();
    }

    private static Set<BacktestTrade> bestFive(List<BacktestTrade> trades) {
        return new HashSet<>(trades.stream().sorted(Comparator.comparing(BacktestTrade::realizedR).reversed()
                .thenComparing(t -> t.plan().getSymbol()).thenComparing(t -> t.plan().getEvaluationDate()))
                .limit(5).toList());
    }

    private static List<BacktestTrade> remove(List<BacktestTrade> trades, Set<BacktestTrade> removed) {
        return trades.stream().filter(Predicate.not(removed::contains)).toList();
    }

    private Path protectedClaimPath(String configured) {
        if (configured == null || configured.isBlank())
            throw new IllegalStateException("Protected partition requires ops.research.claim-file");
        Path claimsRoot = catalog.repositoryRoot().resolve("research-claims").normalize();
        Path path = catalog.repositoryRoot().resolve(configured).normalize();
        if (!path.startsWith(claimsRoot) || !Files.isRegularFile(path))
            throw new IllegalStateException("Claim file must already exist under research-claims/");
        return path;
    }

    private void persist(String report, ResearchCatalogService.DatasetSpec dataset,
                         ResearchCatalogService.StrategySpec strategy,
                         ResearchCatalogService.PartitionSpec partition) {
        try {
            Path allowedRoot = catalog.repositoryRoot().resolve("docs/operations-console/results").normalize();
            Path configured = catalog.repositoryRoot().resolve(properties.getResultsDirectory()).normalize();
            if (!configured.startsWith(allowedRoot))
                throw new IllegalStateException("Research results must stay under docs/operations-console/results");
            Files.createDirectories(configured);
            String stamp = DateTimeFormatter.ofPattern("uuuuMMdd-HHmmss-SSS").withZone(ZoneOffset.UTC).format(Instant.now());
            String base = dataset.id() + "-" + strategy.id() + "-" + partition.id() + "-" + stamp;
            Path result = configured.resolve(base + ".txt");
            Files.writeString(result, report + "\n", StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            Files.writeString(configured.resolve(base + ".sha256"), ResearchCatalogService.sha256(result) + "  "
                    + result.getFileName() + "\n", StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        } catch (Exception e) {
            if (e instanceof IllegalStateException state) throw state;
            throw new IllegalStateException("Cannot persist research result artifact", e);
        }
    }

    private static void require(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalStateException("Explicit " + name + " is required");
    }
}
