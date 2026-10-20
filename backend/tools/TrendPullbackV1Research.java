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
import com.sree.swingengine.backtest.BacktestResult;
import com.sree.swingengine.backtest.BacktestTrade;
import com.sree.swingengine.backtest.HistoricalContextBuilder;
import com.sree.swingengine.backtest.TradeSimulator;
import com.sree.swingengine.backtest.data.FrozenResearchDataset;
import com.sree.swingengine.backtest.diagnostics.DiagnosticFeatureExtractor;
import com.sree.swingengine.backtest.diagnostics.DiagnosticTrade;
import com.sree.swingengine.backtest.redesign.BreakoutV4Concept;
import com.sree.swingengine.backtest.redesign.TrendPullbackV1Concept;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.math.MathContext;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;

/** Two-phase, snapshot-only TREND_PULLBACK_V1 research. */
public final class TrendPullbackV1Research {
    static final Path ROOT = Path.of("research-data/NSE-RESEARCH-2023PREFIX-V1");
    static final Path OUT = Path.of("docs/experiments/trend-pullback-v1");
    static final String PIN = "d47f50a9844f3c65b117a7fd03d58007b6744fb6459813fb77408303ca9ec6c3";
    static final LocalDate DESIGN_START = LocalDate.of(2024, 1, 4);
    static final LocalDate DESIGN_END = LocalDate.of(2024, 10, 29);
    static final LocalDate CONFIRM_START = LocalDate.of(2024, 10, 30);
    static final LocalDate CONFIRM_END = LocalDate.of(2025, 3, 27);

    record StudyRun(BacktestEngine.History history, List<BacktestTrade> reference,
                    List<DiagnosticTrade> diagnostics,
                    Map<TrendPullbackV1Concept.Concept, TrendPullbackV1Concept.Run> concepts) {}

    record GateResult(int completed, int symbols, int months, double maxShare,
                      double firstThreeRate, double trimmedExpectancy, double withoutTopSymbols,
                      boolean completedPass, boolean symbolsPass, boolean monthsPass, boolean sharePass,
                      boolean positivePass, boolean profitFactorPass, boolean referencePass,
                      boolean firstThreePass, boolean trimmedPass, boolean topSymbolsPass,
                      boolean samplePass, boolean performancePass) {
        String line(boolean confirm) {
            return "completed=" + completed + ">=" + (confirm ? 15 : 30) + ":" + completedPass
                    + " symbols=" + symbols + ">=" + (confirm ? 10 : 20) + ":" + symbolsPass
                    + " months=" + months + ">=" + (confirm ? 3 : 6) + ":" + monthsPass
                    + " max_share=" + maxShare + "<=" + (confirm ? .20 : .15) + ":" + sharePass
                    + " positive_expectancy:" + positivePass
                    + " pf_at_least_" + (confirm ? "1.10" : "1.15") + ":" + profitFactorPass
                    + " reference_expectancy_gate:" + referencePass
                    + " first3_stop_at_most_0.40=" + firstThreeRate + ":" + firstThreePass
                    + " expectancy_without_best" + (confirm ? 3 : 5) + "=" + trimmedExpectancy + ":" + trimmedPass
                    + " expectancy_without_top2_symbols=" + withoutTopSymbols + ":" + topSymbolsPass;
        }
    }

    private TrendPullbackV1Research() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 1 || !Set.of("design", "confirm").contains(args[0]))
            throw new IllegalArgumentException("design|confirm only");
        boolean confirm = args[0].equals("confirm");
        BreakoutV5DevBConfirmation.verifyRuntimeSourcesWithKnownCalendarExtension();
        var histories = FrozenResearchDataset.loadDevelopment(ROOT, PIN, null);
        var allSessions = sessions();
        var dates = confirm ? allSessions.subList(204, 307) : allSessions.subList(0, 204);
        if (!dates.getFirst().equals(confirm ? CONFIRM_START : DESIGN_START)
                || !dates.getLast().equals(confirm ? CONFIRM_END : DESIGN_END))
            throw new IllegalStateException("Partition boundary drift");
        var eligible = eligibility();
        Files.createDirectories(OUT);
        String sourceLock = sourceLock();
        Path lock = OUT.resolve("pre-outcome-source-lock.txt");
        if (confirm) {
            if (!Files.exists(lock) || !Files.readString(lock).equals(sourceLock))
                throw new IllegalStateException("Frozen candidate source/protocol drift");
        } else if (Files.exists(lock)) {
            if (!Files.readString(lock).equals(sourceLock)) throw new IllegalStateException("Pre-outcome source drift");
            if (Files.exists(OUT.resolve("design-report.txt"))) throw new IllegalStateException("DESIGN already executed");
        } else {
            Files.writeString(lock, sourceLock, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        }

        TrendPullbackV1Concept.Concept selected = null;
        if (confirm) {
            var freeze = FrozenResearchDataset.mapper().readTree(OUT.resolve("candidate.freeze.json").toFile());
            if ("NONE".equals(freeze.path("selected").asText()))
                throw new IllegalStateException("No DESIGN-selected candidate; confirmation remains locked");
            selected = TrendPullbackV1Concept.Concept.valueOf(freeze.path("selected").asText());
            Path claim = OUT.resolve("confirmation.claim.json");
            if (Files.exists(claim) || Files.exists(OUT.resolve("confirmation-report.txt")))
                throw new IllegalStateException("INTERNAL_CONFIRMATION already claimed");
            var claimData = new LinkedHashMap<String, Object>();
            claimData.put("dataset", FrozenResearchDataset.VERSION); claimData.put("manifest_sha256", PIN);
            claimData.put("selected", selected.name()); claimData.put("rules", TrendPullbackV1Concept.RULES);
            claimData.put("candidate_freeze_sha256", FrozenResearchDataset.sha256(OUT.resolve("candidate.freeze.json")));
            claimData.put("start", CONFIRM_START.toString()); claimData.put("end", CONFIRM_END.toString());
            claimData.put("status", "CLAIMED_BEFORE_OUTCOME_CALCULATION");
            Files.writeString(claim, FrozenResearchDataset.mapper().writerWithDefaultPrettyPrinter()
                    .writeValueAsString(claimData) + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        }

        var pipeline = new AnalysisService(null, null, new TrendAnalyzer(), new MomentumAnalyzer(),
                new VolumeAnalyzer(), new RiskAnalyzer(), new OverallScoreCalculator(),
                new StrategyAnalyzer(), new TradePlanner());
        var contexts = new HistoricalContextBuilder(); var simulator = new TradeSimulator();
        var extractor = new DiagnosticFeatureExtractor();
        var config = BacktestConfig.defaults(dates.getFirst(), dates.getLast(),
                new BacktestConfig.Costs(true, new BigDecimal("5"), new BigDecimal("5"), new BigDecimal("10")));
        var studies = new ArrayList<StudyRun>(); int evaluations = 0;
        for (var history : histories) {
            var reference = new ArrayList<BacktestTrade>(); var diagnostics = new ArrayList<DiagnosticTrade>();
            for (var date : dates) {
                if (!eligible.contains(history.stock().getSymbol() + "@" + date)) continue;
                evaluations++;
                var analysis = pipeline.analyze(contexts.build(history.stock(), history.prices(), history.indicators(),
                        date, config.minimumWarmup()), date, date);
                var plan = analysis.getTradePlan();
                if (plan.getSetup() != StrategyAnalysisResult.Setup.PULLBACK
                        || plan.getStatus() != TradePlan.Status.ACTIONABLE) continue;
                var trade = simulator.simulate(plan, history.prices(), dates, config); reference.add(trade);
                if (!confirm && trade.completed()) diagnostics.add(extractor.extract(trade,
                        new BacktestResult.Evaluation(history.stock().getSymbol(), date, "SIGNAL", "", analysis),
                        history, dates));
            }
            var concepts = new LinkedHashMap<TrendPullbackV1Concept.Concept, TrendPullbackV1Concept.Run>();
            for (var concept : TrendPullbackV1Concept.Concept.values()) {
                if (confirm && concept != selected) continue;
                concepts.put(concept, TrendPullbackV1Concept.run(history, dates, config, eligible, concept));
            }
            studies.add(new StudyRun(history, List.copyOf(reference), List.copyOf(diagnostics), Map.copyOf(concepts)));
        }
        write(confirm, dates, evaluations, studies, selected);
    }

    static void write(boolean confirm, List<LocalDate> dates, int evaluations,
                      List<StudyRun> studies, TrendPullbackV1Concept.Concept selected) throws Exception {
        var reference = studies.stream().flatMap(run -> run.reference().stream()).toList();
        var mechanicsRuns = studies.stream().map(run -> new BreakoutV4Development.StockRun(run.history(),
                run.reference(), List.of(), empty(), empty())).toList();
        var referenceMetrics = BacktestMetrics.calculate(reference);
        var referenceMechanics = BreakoutV4Development.mechanics(reference, mechanicsRuns, dates);
        var report = new ArrayList<String>();
        report.add("PHASE=" + (confirm ? "INTERNAL_CONFIRMATION" : "DESIGN"));
        report.add("DATASET=" + FrozenResearchDataset.VERSION + " MANIFEST_SHA256=" + PIN);
        report.add("WINDOW=" + dates.getFirst() + ".." + dates.getLast() + " SESSIONS=" + dates.size()
                + " ELIGIBLE_EVALUATIONS=" + evaluations);
        report.add("RULES=" + TrendPullbackV1Concept.RULES);
        report.add("REFERENCE_BASELINE_PULLBACK=" + BreakoutV5Confirmation2023.metrics(reference,
                reference.size(), referenceMechanics));
        report.add("REFERENCE_BREADTH=" + breadth(reference));
        report.addAll(BreakoutV5Confirmation2023.concentration("REFERENCE", reference));
        if (!confirm) report.add("REFERENCE_DIAGNOSIS=" + diagnosis(studies));

        var passing = new ArrayList<Map.Entry<TrendPullbackV1Concept.Concept, GateResult>>();
        boolean anySample = false;
        for (var concept : TrendPullbackV1Concept.Concept.values()) {
            if (confirm && concept != selected) continue;
            var conceptRuns = studies.stream().map(run -> run.concepts().get(concept)).toList();
            var trades = conceptRuns.stream().flatMap(run -> run.trades().stream()).toList();
            int signals = conceptRuns.stream().mapToInt(run -> run.signals().size()).sum();
            var mechanics = BreakoutV4Development.mechanics(trades, mechanicsRuns, dates);
            var gate = gates(trades, referenceMetrics, mechanics, confirm); anySample |= gate.samplePass();
            report.add(concept + "=" + BreakoutV5Confirmation2023.metrics(trades, signals, mechanics));
            report.add(concept + "_FLOW=signals=" + signals
                    + " entry_rejected=" + conceptRuns.stream().mapToInt(run -> run.entryRejected()).sum()
                    + " fold_end_expired=" + conceptRuns.stream().mapToInt(run -> run.foldEndExpired()).sum());
            report.add(concept + "_BREADTH=" + breadth(trades));
            report.add(concept + "_GATES=" + gate.line(confirm));
            report.addAll(BreakoutV5Confirmation2023.concentration(concept.name(), trades));
            report.add(concept + "_TRADE_REDUCTION=signals=" + BreakoutV5Confirmation2023.reduction(signals, reference.size())
                    + " fills=" + BreakoutV5Confirmation2023.reduction(BacktestMetrics.calculate(trades).filledTrades(), referenceMetrics.filledTrades())
                    + " completed=" + BreakoutV5Confirmation2023.reduction(BacktestMetrics.calculate(trades).completedTrades(), referenceMetrics.completedTrades()));
            BreakoutV4Development.writeTrades(OUT.resolve((confirm ? "confirmation-" : "design-")
                    + concept.name().toLowerCase() + "-trades.csv"), trades);
            if (gate.samplePass() && gate.performancePass()) passing.add(Map.entry(concept, gate));
        }
        BreakoutV4Development.writeTrades(OUT.resolve(confirm ? "confirmation-reference-trades.csv"
                : "design-reference-trades.csv"), reference);

        String classification;
        if (!confirm) {
            var choice = passing.stream().sorted(Comparator
                    .<Map.Entry<TrendPullbackV1Concept.Concept, GateResult>>comparingDouble(e -> e.getValue().trimmedExpectancy())
                    .reversed().thenComparing(e -> e.getKey() == TrendPullbackV1Concept.Concept.EMA20_CONTROLLED_RECOVERY ? 0 : 1))
                    .map(Map.Entry::getKey).findFirst().orElse(null);
            classification = choice != null ? "SELECTED_FOR_INTERNAL_CONFIRMATION" : anySample ? "REJECTED" : "INCONCLUSIVE";
            report.add("SELECTED=" + (choice == null ? "NONE" : choice)); report.add("CLASSIFICATION=" + classification);
            var freeze = new LinkedHashMap<String, Object>();
            freeze.put("family", "TREND_PULLBACK_V1"); freeze.put("selected", choice == null ? "NONE" : choice.name());
            freeze.put("rules", TrendPullbackV1Concept.RULES); freeze.put("dataset", FrozenResearchDataset.VERSION);
            freeze.put("manifest_sha256", PIN); freeze.put("design_start", DESIGN_START.toString());
            freeze.put("design_end", DESIGN_END.toString()); freeze.put("confirmation_start", CONFIRM_START.toString());
            freeze.put("confirmation_end", CONFIRM_END.toString());
            freeze.put("source_lock_sha256", FrozenResearchDataset.sha256(OUT.resolve("pre-outcome-source-lock.txt")));
            freeze.put("classification", classification); freeze.put("frozen_before_confirmation", true);
            Files.writeString(OUT.resolve("candidate.freeze.json"), FrozenResearchDataset.mapper()
                    .writerWithDefaultPrettyPrinter().writeValueAsString(freeze) + "\n",
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        } else {
            var only = studies.stream().flatMap(run -> run.concepts().get(selected).trades().stream()).toList();
            var mechanics = BreakoutV4Development.mechanics(only, mechanicsRuns, dates);
            var gate = gates(only, referenceMetrics, mechanics, true);
            classification = !gate.samplePass() ? "INCONCLUSIVE"
                    : gate.performancePass() ? "READY_FOR_NEW_FORWARD" : "REJECTED";
            report.add("CLASSIFICATION=" + classification);
        }
        report.add("LOCKS=NEW_FORWARD_NOT_OPENED NEW_HISTORICAL_HOLDOUT_NOT_OPENED PAPER_DB_NOT_ACCESSED PRODUCTION_BASELINE_UNCHANGED V5_UNCHANGED");
        Path reportPath = OUT.resolve(confirm ? "confirmation-report.txt" : "design-report.txt");
        Files.write(reportPath, report, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        report.forEach(System.out::println);
    }

    static GateResult gates(List<BacktestTrade> trades, BacktestMetrics reference,
                            BreakoutV4Development.Mechanics mechanics, boolean confirm) {
        var completed = trades.stream().filter(BacktestTrade::completed).toList();
        var counts = completed.stream().collect(Collectors.groupingBy(t -> t.plan().getSymbol(), Collectors.counting()));
        int months = (int) completed.stream().map(t -> YearMonth.from(t.entryDate())).distinct().count();
        double share = completed.isEmpty() ? 1 : counts.values().stream().mapToLong(Long::longValue)
                .max().orElse(0) / (double) completed.size();
        var metrics = BacktestMetrics.calculate(trades); int trimmedCount = confirm ? 3 : 5;
        double firstThree = mechanics.completed() == 0 ? Double.NaN
                : mechanics.stoppedWithinThree() / (double) mechanics.completed();
        double trimmed = BreakoutV5Confirmation2023.trimmed(trades, trimmedCount);
        double withoutTop = BreakoutV5Confirmation2023.withoutTopSymbols(trades, 2);
        boolean completedPass = completed.size() >= (confirm ? 15 : 30);
        boolean symbolsPass = counts.size() >= (confirm ? 10 : 20);
        boolean monthsPass = months >= (confirm ? 3 : 6);
        boolean sharePass = share <= (confirm ? .20 : .15);
        boolean positive = metrics.expectancyR() != null && metrics.expectancyR().signum() > 0;
        BigDecimal pfFloor = new BigDecimal(confirm ? "1.10" : "1.15");
        boolean pf = metrics.profitFactor() != null && metrics.profitFactor().compareTo(pfFloor) >= 0;
        boolean referencePass = metrics.expectancyR() != null && reference.expectancyR() != null
                && metrics.expectancyR().compareTo(confirm ? reference.expectancyR()
                : reference.expectancyR().add(new BigDecimal("0.10"))) > (confirm ? 0 : -1);
        boolean firstThreePass = Double.isFinite(firstThree) && firstThree <= .40;
        boolean trimmedPass = Double.isFinite(trimmed) && trimmed > 0;
        boolean topPass = Double.isFinite(withoutTop) && withoutTop > 0;
        boolean sample = completedPass && symbolsPass && monthsPass && sharePass;
        boolean performance = positive && pf && referencePass && firstThreePass && trimmedPass && topPass;
        return new GateResult(completed.size(), counts.size(), months, share, firstThree, trimmed, withoutTop,
                completedPass, symbolsPass, monthsPass, sharePass, positive, pf, referencePass,
                firstThreePass, trimmedPass, topPass, sample, performance);
    }

    static String diagnosis(List<StudyRun> studies) {
        var rows = studies.stream().flatMap(run -> run.diagnostics().stream()).toList();
        return "completed=" + rows.size() + " winners=" + summarize(rows.stream()
                .filter(row -> row.identity().realizedR() > 0).toList()) + " losers=" + summarize(rows.stream()
                .filter(row -> row.identity().realizedR() < 0).toList());
    }

    static String summarize(List<DiagnosticTrade> rows) {
        return "n=" + rows.size() + ",depth_atr=" + average(rows, r -> r.signal().pullbackDepthAtr())
                + ",bars=" + average(rows, r -> r.signal().pullbackBars() == null ? null : r.signal().pullbackBars().doubleValue())
                + ",pullback_volume_sma=" + average(rows, r -> r.signal().pullbackVolumeToSma20())
                + ",recovery_close_location=" + average(rows, r -> r.signal().recoveryCloseLocation())
                + ",stop_atr=" + average(rows, r -> r.signal().stopDistanceAtr())
                + ",never_half_r=" + rate(rows.stream().filter(r -> !r.outcome().achievedHalfR()).count(), rows.size());
    }

    interface Value { Double get(DiagnosticTrade row); }
    static Double average(List<DiagnosticTrade> rows, Value value) {
        return rows.stream().map(value::get).filter(java.util.Objects::nonNull).mapToDouble(Double::doubleValue)
                .average().stream().boxed().findFirst().orElse(null);
    }
    static Double rate(long numerator, long denominator) { return denominator == 0 ? null : numerator / (double) denominator; }

    static String breadth(List<BacktestTrade> trades) {
        var completed = trades.stream().filter(BacktestTrade::completed).toList();
        var counts = completed.stream().collect(Collectors.groupingBy(t -> t.plan().getSymbol(), Collectors.counting()));
        long months = completed.stream().map(t -> YearMonth.from(t.entryDate())).distinct().count();
        double share = completed.isEmpty() ? 1 : counts.values().stream().mapToLong(Long::longValue)
                .max().orElse(0) / (double) completed.size();
        return "completed_symbols=" + counts.size() + " entry_months=" + months + " max_symbol_share=" + share;
    }

    static BreakoutV4Concept.Run empty() { return new BreakoutV4Concept.Run(List.of(), 0, 0, 0, 0, List.of()); }

    static List<LocalDate> sessions() throws Exception {
        try (var lines = Files.lines(ROOT.resolve("sources/src/main/resources/market-data/nse-equity-sessions-2023-2026.csv"))) {
            var sessions = lines.skip(1).map(line -> LocalDate.parse(line.split(",")[0]))
                    .filter(date -> !date.isBefore(DESIGN_START) && !date.isAfter(CONFIRM_END)).toList();
            if (sessions.size() != 307 || !sessions.get(203).equals(DESIGN_END)
                    || !sessions.get(204).equals(CONFIRM_START) || !sessions.getLast().equals(CONFIRM_END))
                throw new IllegalStateException("Development partition drift");
            return sessions;
        }
    }

    static Set<String> eligibility() throws Exception {
        var eligible = new HashSet<String>();
        try (var reader = new BufferedReader(new InputStreamReader(new GZIPInputStream(
                Files.newInputStream(ROOT.resolve("development-eligibility.csv.gz"))), StandardCharsets.UTF_8))) {
            if (!"symbol,date,warm,risk_available,gap_free,eligible".equals(reader.readLine()))
                throw new IllegalStateException("Eligibility schema drift");
            String line; while ((line = reader.readLine()) != null) {
                String[] values = line.split(",", -1);
                if ("true".equals(values[5])) eligible.add(values[0] + "@" + values[1]);
            }
        }
        return Set.copyOf(eligible);
    }

    static String sourceLock() throws Exception {
        var paths = List.of(Path.of("docs/experiments/trend-pullback-v1/protocol.md"),
                Path.of("src/main/java/com/sree/swingengine/backtest/redesign/TrendPullbackV1Concept.java"),
                Path.of("tools/TrendPullbackV1Research.java"), Path.of("tools/BreakoutV4Development.java"),
                Path.of("tools/BreakoutV5Confirmation2023.java"));
        var text = new StringBuilder();
        for (var path : paths) text.append(path).append('=').append(FrozenResearchDataset.sha256(path)).append('\n');
        return text.toString();
    }
}
