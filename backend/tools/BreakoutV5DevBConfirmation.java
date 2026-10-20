import com.fasterxml.jackson.databind.JsonNode;
import com.sree.swingengine.analysis.AnalysisService;
import com.sree.swingengine.analysis.momentum.MomentumAnalyzer;
import com.sree.swingengine.analysis.overall.OverallScoreCalculator;
import com.sree.swingengine.analysis.planning.TradePlan;
import com.sree.swingengine.analysis.planning.TradePlanner;
import com.sree.swingengine.analysis.risk.RiskAnalyzer;
import com.sree.swingengine.analysis.strategy.StrategyAnalysisResult;
import com.sree.swingengine.analysis.strategy.StrategyAnalyzer;
import com.sree.swingengine.analysis.trend.TrendAnalyzer;
import com.sree.swingengine.analysis.volume.VolumeAnalyzer;
import com.sree.swingengine.backtest.BacktestConfig;
import com.sree.swingengine.backtest.BacktestEngine;
import com.sree.swingengine.backtest.BacktestMetrics;
import com.sree.swingengine.backtest.BacktestTrade;
import com.sree.swingengine.backtest.HistoricalContextBuilder;
import com.sree.swingengine.backtest.TradeSimulator;
import com.sree.swingengine.backtest.data.FrozenResearchDataset;
import com.sree.swingengine.backtest.redesign.BreakoutMechanicsAudit;
import com.sree.swingengine.backtest.redesign.BreakoutV4Concept;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;

/** Explicitly authorized one-use DEV-B confirmation of the unchanged frozen V5 hypothesis. */
public final class BreakoutV5DevBConfirmation {
    static final String DATASET = "NSE-RESEARCH-2023PREFIX-V1";
    static final String DATASET_PIN = "d47f50a9844f3c65b117a7fd03d58007b6744fb6459813fb77408303ca9ec6c3";
    static final String HYPOTHESIS = "BREAKOUT-V5-CONTINUATION-SAMPLE-LIMITED-V1";
    static final String CURRENT_CALENDAR_EXTENSION_PIN = "c6219c2ba0501dddf918513b8362e62e227d99e98c32dadaaabb8ab83e227123";
    static final LocalDate START = LocalDate.of(2024, 10, 30);
    static final LocalDate END = LocalDate.of(2025, 3, 27);
    static final int EXPECTED_SESSIONS = 103;
    static final Path ROOT = Path.of("research-data", DATASET);
    static final Path OUT = Path.of("docs/experiments/breakout-v5/dev-b-confirmation");
    static final Path CANONICAL_CLAIM = Path.of("docs/experiments/breakout-v5/dev-b-claim.txt");

    private BreakoutV5DevBConfirmation() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 0) throw new IllegalArgumentException("No boundary, rule or gate override is permitted");
        requireFrozenInputs();
        List<LocalDate> sessions = sessions();
        Set<String> eligibility = eligibility();
        List<BacktestEngine.History> histories = FrozenResearchDataset.loadDevelopment(ROOT, DATASET_PIN, null);

        Files.createDirectories(OUT);
        Path detailedClaim = OUT.resolve("claim.json");
        if (Files.exists(CANONICAL_CLAIM) || Files.exists(detailedClaim)
                || Files.exists(OUT.resolve("report.txt"))) {
            throw new IllegalStateException("DEV-B has already been claimed");
        }
        Files.writeString(CANONICAL_CLAIM,
                HYPOTHESIS + "\n" + DATASET_PIN + "\nEXPLICIT_PROJECT_DECISION_ORIGINAL_GATES_UNCHANGED\n",
                StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        writeDetailedClaim(detailedClaim);

        var pipeline = new AnalysisService(null, null, new TrendAnalyzer(), new MomentumAnalyzer(),
                new VolumeAnalyzer(), new RiskAnalyzer(), new OverallScoreCalculator(),
                new StrategyAnalyzer(), new TradePlanner());
        var contexts = new HistoricalContextBuilder();
        var simulator = new TradeSimulator();
        var config = BacktestConfig.defaults(START, END,
                new BacktestConfig.Costs(true, new BigDecimal("5"), new BigDecimal("5"), new BigDecimal("10")));
        var runs = new ArrayList<BreakoutV4Development.StockRun>();
        int evaluations = 0;

        for (var history : histories) {
            String symbol = history.stock().getSymbol();
            var baseline = new ArrayList<BacktestTrade>();
            for (var date : sessions) {
                if (!eligibility.contains(symbol + "@" + date)) continue;
                evaluations++;
                var analysis = pipeline.analyze(contexts.build(history.stock(), history.prices(), history.indicators(),
                        date, config.minimumWarmup()), date, date);
                var plan = analysis.getTradePlan();
                if (plan.getSetup() != StrategyAnalysisResult.Setup.BREAKOUT
                        || plan.getStatus() != TradePlan.Status.ACTIONABLE) continue;
                baseline.add(simulator.simulate(plan, history.prices(), sessions, config));
            }
            var eligibleAtConfirmation = baseline.stream().filter(trade -> {
                int index = sessions.indexOf(trade.plan().getEvaluationDate());
                return index + 1 >= sessions.size()
                        || eligibility.contains(symbol + "@" + sessions.get(index + 1));
            }).toList();
            var continuation = BreakoutV4Concept.run(history, sessions, config, eligibleAtConfirmation,
                    BreakoutV4Concept.Confirmation.CONTINUATION);
            var empty = new BreakoutV4Concept.Run(List.of(), 0, 0, 0, 0, List.of());
            runs.add(new BreakoutV4Development.StockRun(history, List.copyOf(baseline),
                    List.<BreakoutMechanicsAudit.Audit>of(), empty, continuation));
        }

        var baseline = runs.stream().flatMap(run -> run.baseline().stream()).toList();
        var continuationRuns = runs.stream().map(BreakoutV4Development.StockRun::continuation).toList();
        var continuation = continuationRuns.stream().flatMap(run -> run.trades().stream()).toList();
        int continuationSignals = continuationRuns.stream().mapToInt(run -> run.signals().size()).sum();
        int confirmations = continuationRuns.stream().mapToInt(run -> run.confirmations()).sum();
        var baselineMetrics = BacktestMetrics.calculate(baseline);
        var continuationMetrics = BacktestMetrics.calculate(continuation);
        var baselineMechanics = BreakoutV4Development.mechanics(baseline, runs, sessions);
        var continuationMechanics = BreakoutV4Development.mechanics(continuation, runs, sessions);
        var gates = BreakoutV5Confirmation2023.gates(baselineMetrics, continuationMetrics,
                baselineMechanics, continuationMechanics, continuation);
        String classification = !gates.sampleAndBreadthPass() ? "INCONCLUSIVE"
                : gates.performancePass() ? "PASSES_DEV_B" : "REJECTED";

        var report = new ArrayList<String>();
        report.add("RUN=ONE_TIME_DEV_B_CONFIRMATION");
        report.add("PROJECT_DECISION=CONSUME_DEV_B_AFTER_POSITIVE_BUT_FORMALLY_INCONCLUSIVE_2023_39_OF_40");
        report.add("DATASET=" + DATASET + " MANIFEST_SHA256=" + DATASET_PIN);
        report.add("HYPOTHESIS=" + HYPOTHESIS + " FREEZE_SHA256=" + BreakoutV5Confirmation2023.FREEZE_PIN);
        report.add("RULES=" + BreakoutV5Confirmation2023.RULES);
        report.add("WINDOW=" + START + ".." + END + " SESSIONS=" + sessions.size()
                + " ELIGIBLE_EVALUATIONS=" + evaluations);
        report.add("BASELINE_FLOW=signals=" + baseline.size() + " confirmations=NOT_APPLICABLE");
        report.add("BASELINE=" + BreakoutV5Confirmation2023.metrics(baseline, baseline.size(), baselineMechanics));
        report.add("CONTINUATION_FLOW=structural_signals=" + continuationSignals
                + " confirmations=" + confirmations
                + " confirmation_rejected=" + continuationRuns.stream().mapToInt(run -> run.confirmationRejected()).sum()
                + " entry_rejected=" + continuationRuns.stream().mapToInt(run -> run.entryRejected()).sum()
                + " fold_end_expired=" + continuationRuns.stream().mapToInt(run -> run.foldEndExpired()).sum());
        report.add("CONTINUATION=" + BreakoutV5Confirmation2023.metrics(continuation,
                continuationSignals, continuationMechanics));
        report.add("TRADE_REDUCTION=signals=" + BreakoutV5Confirmation2023.reduction(continuationSignals, baseline.size())
                + " fills=" + BreakoutV5Confirmation2023.reduction(continuationMetrics.filledTrades(), baselineMetrics.filledTrades())
                + " completed=" + BreakoutV5Confirmation2023.reduction(continuationMetrics.completedTrades(), baselineMetrics.completedTrades()));
        report.add("BASELINE_BREADTH=" + breadth(baseline));
        report.add("CONTINUATION_BREADTH=" + breadth(continuation));
        report.add("GATES=" + gates.line());
        report.addAll(BreakoutV5Confirmation2023.concentration("BASELINE", baseline));
        report.addAll(BreakoutV5Confirmation2023.concentration("CONTINUATION", continuation));
        report.add("CLASSIFICATION=" + classification);
        report.add("LOCKS=NEW_FORWARD_NOT_OPENED NEW_HISTORICAL_HOLDOUT_NOT_OPENED PAPER_DB_NOT_ACCESSED PRODUCTION_BASELINE_UNCHANGED");
        report.add("MFE_NOTE=never_half_r_rate uses full daily-bar highs and is the definitely-never lower-bound statistic; ambiguous_half_r_and_stop records unresolved intraday ordering.");

        Files.write(OUT.resolve("report.txt"), report, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        BreakoutV4Development.writeTrades(OUT.resolve("baseline-trades.csv"), baseline);
        BreakoutV4Development.writeTrades(OUT.resolve("continuation-trades.csv"), continuation);
        var completion = new TreeMap<String, Object>();
        completion.put("classification", classification);
        completion.put("completed", true);
        completion.put("report_sha256", FrozenResearchDataset.sha256(OUT.resolve("report.txt")));
        completion.put("baseline_trades_sha256", FrozenResearchDataset.sha256(OUT.resolve("baseline-trades.csv")));
        completion.put("continuation_trades_sha256", FrozenResearchDataset.sha256(OUT.resolve("continuation-trades.csv")));
        Files.writeString(OUT.resolve("completion.json"),
                FrozenResearchDataset.mapper().writerWithDefaultPrettyPrinter().writeValueAsString(completion) + "\n",
                StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        report.forEach(System.out::println);
    }

    static String breadth(List<BacktestTrade> trades) {
        var completed = trades.stream().filter(BacktestTrade::completed).toList();
        var counts = completed.stream().collect(Collectors.groupingBy(
                trade -> trade.plan().getSymbol(), Collectors.counting()));
        long months = completed.stream().map(trade -> YearMonth.from(trade.entryDate())).distinct().count();
        double maximum = completed.isEmpty() ? 1.0 : counts.values().stream().mapToLong(Long::longValue)
                .max().orElse(0L) / (double) completed.size();
        return "completed_symbols=" + counts.size() + " entry_months=" + months
                + " max_symbol_share=" + maximum;
    }

    static void requireFrozenInputs() throws Exception {
        verifyRuntimeSourcesWithKnownCalendarExtension();
        BreakoutV5Confirmation2023.requireHash(Path.of("docs/experiments/breakout-v5/continuation-sample-limited.freeze.json"),
                BreakoutV5Confirmation2023.FREEZE_PIN, "hypothesis freeze");
        BreakoutV5Confirmation2023.requireHash(Path.of("src/main/java/com/sree/swingengine/backtest/redesign/BreakoutV4Concept.java"),
                BreakoutV5Confirmation2023.IMPLEMENTATION_PIN, "CONTINUATION implementation");
        BreakoutV5Confirmation2023.requireHash(Path.of("docs/experiments/breakout-v5/protocol.md"),
                BreakoutV5Confirmation2023.PROTOCOL_PIN, "V5 protocol");
        JsonNode freeze = FrozenResearchDataset.mapper().readTree(
                Path.of("docs/experiments/breakout-v5/continuation-sample-limited.freeze.json").toFile());
        if (!HYPOTHESIS.equals(freeze.path("hypothesis_id").asText())
                || !"CONTINUATION".equals(freeze.path("confirmation").asText())
                || !BreakoutV5Confirmation2023.RULES.equals(freeze.path("rules").asText())) {
            throw new IllegalStateException("Frozen hypothesis identity/rules drift");
        }
        if (!"NONE".equals(Files.readString(Path.of("docs/experiments/breakout-v5/selection.txt")).trim())) {
            throw new IllegalStateException("Original DEV-A selection history changed");
        }
    }

    static void verifyRuntimeSourcesWithKnownCalendarExtension() throws Exception {
        JsonNode manifest = FrozenResearchDataset.mapper().readTree(ROOT.resolve("manifest.json").toFile());
        String calendar = "src/main/java/com/sree/swingengine/market/calendar/NseTradingCalendar.java";
        for (var iterator = manifest.path("runtime_sources").fields(); iterator.hasNext();) {
            var entry = iterator.next();
            Path current = Path.of(entry.getKey());
            if (calendar.equals(entry.getKey())) {
                BreakoutV5Confirmation2023.requireHash(current, CURRENT_CALENDAR_EXTENSION_PIN,
                        "known 2022 calendar-extension loader");
                BreakoutV5Confirmation2023.requireHash(ROOT.resolve("sources").resolve(entry.getKey()),
                        entry.getValue().asText(), "archived DEV-B calendar loader");
            } else {
                BreakoutV5Confirmation2023.requireHash(current, entry.getValue().asText(),
                        "runtime source " + entry.getKey());
            }
        }
    }

    static List<LocalDate> sessions() throws Exception {
        try (var lines = Files.lines(ROOT.resolve(
                "sources/src/main/resources/market-data/nse-equity-sessions-2023-2026.csv"))) {
            var all = lines.skip(1).map(line -> LocalDate.parse(line.split(",")[0]))
                    .filter(date -> !date.isBefore(FrozenResearchDataset.START)
                            && !date.isAfter(FrozenResearchDataset.END)).toList();
            if (all.size() != 307 || !all.get(203).equals(LocalDate.of(2024, 10, 29))
                    || !all.get(204).equals(START) || !all.getLast().equals(END)) {
                throw new IllegalStateException("Frozen DEV-A/DEV-B boundary drift");
            }
            var devB = all.subList(204, all.size());
            if (devB.size() != EXPECTED_SESSIONS || !devB.getFirst().equals(START)
                    || !devB.getLast().equals(END)) throw new IllegalStateException("DEV-B session drift");
            return List.copyOf(devB);
        }
    }

    static Set<String> eligibility() throws Exception {
        var result = new HashSet<String>();
        try (var reader = new BufferedReader(new InputStreamReader(new GZIPInputStream(
                Files.newInputStream(ROOT.resolve("development-eligibility.csv.gz"))), StandardCharsets.UTF_8))) {
            String header = reader.readLine();
            if (!"symbol,date,warm,risk_available,gap_free,eligible".equals(header)) {
                throw new IllegalStateException("Eligibility schema drift: " + header);
            }
            String line;
            while ((line = reader.readLine()) != null) {
                String[] values = line.split(",", -1);
                LocalDate date = LocalDate.parse(values[1]);
                if (!date.isBefore(START) && !date.isAfter(END) && "true".equals(values[5])) {
                    result.add(values[0] + "@" + values[1]);
                }
            }
        }
        return Set.copyOf(result);
    }

    static void writeDetailedClaim(Path path) throws Exception {
        var claim = new LinkedHashMap<String, Object>();
        claim.put("dataset", DATASET);
        claim.put("dataset_manifest_sha256", DATASET_PIN);
        claim.put("hypothesis", HYPOTHESIS);
        claim.put("hypothesis_freeze_sha256", BreakoutV5Confirmation2023.FREEZE_PIN);
        claim.put("implementation_sha256", BreakoutV5Confirmation2023.IMPLEMENTATION_PIN);
        claim.put("protocol_sha256", BreakoutV5Confirmation2023.PROTOCOL_PIN);
        claim.put("start", START.toString());
        claim.put("end", END.toString());
        claim.put("sessions", EXPECTED_SESSIONS);
        claim.put("rules", BreakoutV5Confirmation2023.RULES);
        claim.put("project_decision", "Consume DEV-B despite formal 2023 INCONCLUSIVE 39/40; no gate is changed and no prior result is reclassified.");
        claim.put("original_gates", Map.of(
                "minimum_completed", BreakoutV5Confirmation2023.MIN_COMPLETED,
                "minimum_symbols", BreakoutV5Confirmation2023.MIN_SYMBOLS,
                "minimum_entry_months", BreakoutV5Confirmation2023.MIN_MONTHS,
                "maximum_symbol_share", BreakoutV5Confirmation2023.MAX_SYMBOL_SHARE,
                "minimum_profit_factor", BreakoutV5Confirmation2023.MIN_PROFIT_FACTOR.toPlainString(),
                "minimum_expectancy_advantage_r", BreakoutV5Confirmation2023.MIN_EXPECTANCY_ADVANTAGE.toPlainString(),
                "positive_expectancy", true,
                "first_three_session_stop_rate_no_worse_than_baseline", true,
                "positive_after_removing_best_five_trades", true,
                "positive_after_removing_top_two_contributing_symbols", true));
        claim.put("status", "CLAIMED_BEFORE_OUTCOME_CALCULATION");
        Files.writeString(path, FrozenResearchDataset.mapper().writerWithDefaultPrettyPrinter()
                        .writeValueAsString(claim) + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
    }
}
