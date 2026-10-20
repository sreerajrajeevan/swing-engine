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
import com.sree.swingengine.backtest.redesign.MomentumContinuationV1Concept;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Two-phase, snapshot-only MOMENTUM_CONTINUATION_V1 research. */
public final class MomentumContinuationV1Research {
    static final Path ROOT = Path.of("research-data/NSE-RESEARCH-2023PREFIX-V1");
    static final Path OUT = Path.of("docs/experiments/momentum-continuation-v1");
    static final String PIN = "d47f50a9844f3c65b117a7fd03d58007b6744fb6459813fb77408303ca9ec6c3";

    record StudyRun(BacktestEngine.History history, List<BacktestTrade> reference,
                    List<DiagnosticTrade> diagnostics,
                    Map<MomentumContinuationV1Concept.Concept, MomentumContinuationV1Concept.Run> concepts) {}

    private MomentumContinuationV1Research() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 1 || !Set.of("design", "confirm").contains(args[0]))
            throw new IllegalArgumentException("design|confirm only");
        boolean confirm = args[0].equals("confirm");
        BreakoutV5DevBConfirmation.verifyRuntimeSourcesWithKnownCalendarExtension();
        var histories = FrozenResearchDataset.loadDevelopment(ROOT, PIN, null);
        var all = TrendPullbackV1Research.sessions();
        var dates = confirm ? all.subList(204, 307) : all.subList(0, 204);
        var eligible = TrendPullbackV1Research.eligibility();
        Files.createDirectories(OUT);
        String sourceLock = sourceLock(); Path lock = OUT.resolve("pre-outcome-source-lock.txt");
        if (confirm) {
            if (!Files.exists(lock) || !Files.readString(lock).equals(sourceLock))
                throw new IllegalStateException("Frozen candidate source/protocol drift");
        } else if (Files.exists(lock)) {
            if (!Files.readString(lock).equals(sourceLock)) throw new IllegalStateException("Pre-outcome source drift");
            if (Files.exists(OUT.resolve("design-report.txt"))) throw new IllegalStateException("DESIGN already executed");
        } else Files.writeString(lock, sourceLock, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);

        MomentumContinuationV1Concept.Concept selected = null;
        if (confirm) {
            var freeze = FrozenResearchDataset.mapper().readTree(OUT.resolve("candidate.freeze.json").toFile());
            if ("NONE".equals(freeze.path("selected").asText()))
                throw new IllegalStateException("No DESIGN-selected candidate; confirmation remains locked");
            selected = MomentumContinuationV1Concept.Concept.valueOf(freeze.path("selected").asText());
            Path claim = OUT.resolve("confirmation.claim.json");
            if (Files.exists(claim) || Files.exists(OUT.resolve("confirmation-report.txt")))
                throw new IllegalStateException("INTERNAL_CONFIRMATION already claimed");
            var data = new LinkedHashMap<String, Object>();
            data.put("dataset", FrozenResearchDataset.VERSION); data.put("manifest_sha256", PIN);
            data.put("selected", selected.name()); data.put("rules", MomentumContinuationV1Concept.RULES);
            data.put("candidate_freeze_sha256", FrozenResearchDataset.sha256(OUT.resolve("candidate.freeze.json")));
            data.put("start", TrendPullbackV1Research.CONFIRM_START.toString());
            data.put("end", TrendPullbackV1Research.CONFIRM_END.toString());
            data.put("status", "CLAIMED_BEFORE_OUTCOME_CALCULATION");
            Files.writeString(claim, FrozenResearchDataset.mapper().writerWithDefaultPrettyPrinter()
                    .writeValueAsString(data) + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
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
                if (plan.getSetup() != StrategyAnalysisResult.Setup.BREAKOUT
                        || plan.getStatus() != TradePlan.Status.ACTIONABLE) continue;
                var trade = simulator.simulate(plan, history.prices(), dates, config); reference.add(trade);
                if (!confirm && trade.completed()) diagnostics.add(extractor.extract(trade,
                        new BacktestResult.Evaluation(history.stock().getSymbol(), date, "SIGNAL", "", analysis),
                        history, dates));
            }
            var concepts = new LinkedHashMap<MomentumContinuationV1Concept.Concept, MomentumContinuationV1Concept.Run>();
            for (var concept : MomentumContinuationV1Concept.Concept.values()) {
                if (confirm && concept != selected) continue;
                concepts.put(concept, MomentumContinuationV1Concept.run(history, dates, config, eligible, concept));
            }
            studies.add(new StudyRun(history, List.copyOf(reference), List.copyOf(diagnostics), Map.copyOf(concepts)));
        }
        write(confirm, dates, evaluations, studies, selected);
    }

    static void write(boolean confirm, List<LocalDate> dates, int evaluations, List<StudyRun> studies,
                      MomentumContinuationV1Concept.Concept selected) throws Exception {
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
        report.add("RULES=" + MomentumContinuationV1Concept.RULES);
        report.add("REFERENCE_BASELINE_BREAKOUT=" + BreakoutV5Confirmation2023.metrics(reference,
                reference.size(), referenceMechanics));
        report.add("REFERENCE_BREADTH=" + TrendPullbackV1Research.breadth(reference));
        report.addAll(BreakoutV5Confirmation2023.concentration("REFERENCE", reference));
        if (!confirm) report.add("REFERENCE_DIAGNOSIS=" + diagnosis(studies));

        var passing = new ArrayList<Map.Entry<MomentumContinuationV1Concept.Concept, TrendPullbackV1Research.GateResult>>();
        boolean anySample = false;
        for (var concept : MomentumContinuationV1Concept.Concept.values()) {
            if (confirm && concept != selected) continue;
            var conceptRuns = studies.stream().map(run -> run.concepts().get(concept)).toList();
            var trades = conceptRuns.stream().flatMap(run -> run.trades().stream()).toList();
            int signals = conceptRuns.stream().mapToInt(run -> run.signals().size()).sum();
            var mechanics = BreakoutV4Development.mechanics(trades, mechanicsRuns, dates);
            var gate = TrendPullbackV1Research.gates(trades, referenceMetrics, mechanics, confirm);
            anySample |= gate.samplePass();
            report.add(concept + "=" + BreakoutV5Confirmation2023.metrics(trades, signals, mechanics));
            report.add(concept + "_FLOW=signals=" + signals
                    + " entry_rejected=" + conceptRuns.stream().mapToInt(run -> run.entryRejected()).sum()
                    + " fold_end_expired=" + conceptRuns.stream().mapToInt(run -> run.foldEndExpired()).sum());
            report.add(concept + "_BREADTH=" + TrendPullbackV1Research.breadth(trades));
            report.add(concept + "_GATES=" + gate.line(confirm));
            report.addAll(BreakoutV5Confirmation2023.concentration(concept.name(), trades));
            BreakoutV4Development.writeTrades(OUT.resolve((confirm ? "confirmation-" : "design-")
                    + concept.name().toLowerCase() + "-trades.csv"), trades);
            if (gate.samplePass() && gate.performancePass()) passing.add(Map.entry(concept, gate));
        }
        BreakoutV4Development.writeTrades(OUT.resolve(confirm ? "confirmation-reference-trades.csv"
                : "design-reference-trades.csv"), reference);

        String classification;
        if (!confirm) {
            var choice = passing.stream().sorted(Comparator
                    .<Map.Entry<MomentumContinuationV1Concept.Concept, TrendPullbackV1Research.GateResult>>comparingDouble(
                            entry -> entry.getValue().trimmedExpectancy()).reversed()
                    .thenComparing(entry -> entry.getKey() == MomentumContinuationV1Concept.Concept.FAST_FLAG_5X3 ? 0 : 1))
                    .map(Map.Entry::getKey).findFirst().orElse(null);
            classification = choice != null ? "SELECTED_FOR_INTERNAL_CONFIRMATION" : anySample ? "REJECTED" : "INCONCLUSIVE";
            report.add("SELECTED=" + (choice == null ? "NONE" : choice)); report.add("CLASSIFICATION=" + classification);
            var freeze = new LinkedHashMap<String, Object>();
            freeze.put("family", "MOMENTUM_CONTINUATION_V1"); freeze.put("selected", choice == null ? "NONE" : choice.name());
            freeze.put("rules", MomentumContinuationV1Concept.RULES); freeze.put("dataset", FrozenResearchDataset.VERSION);
            freeze.put("manifest_sha256", PIN); freeze.put("design_start", dates.getFirst().toString());
            freeze.put("design_end", dates.getLast().toString());
            freeze.put("confirmation_start", TrendPullbackV1Research.CONFIRM_START.toString());
            freeze.put("confirmation_end", TrendPullbackV1Research.CONFIRM_END.toString());
            freeze.put("source_lock_sha256", FrozenResearchDataset.sha256(OUT.resolve("pre-outcome-source-lock.txt")));
            freeze.put("classification", classification); freeze.put("frozen_before_confirmation", true);
            Files.writeString(OUT.resolve("candidate.freeze.json"), FrozenResearchDataset.mapper()
                    .writerWithDefaultPrettyPrinter().writeValueAsString(freeze) + "\n",
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        } else {
            var trades = studies.stream().flatMap(run -> run.concepts().get(selected).trades().stream()).toList();
            var mechanics = BreakoutV4Development.mechanics(trades, mechanicsRuns, dates);
            var gate = TrendPullbackV1Research.gates(trades, referenceMetrics, mechanics, true);
            classification = !gate.samplePass() ? "INCONCLUSIVE"
                    : gate.performancePass() ? "READY_FOR_NEW_FORWARD" : "REJECTED";
            report.add("CLASSIFICATION=" + classification);
        }
        report.add("LOCKS=INTERNAL_CONFIRMATION_" + (confirm ? "CONSUMED" : "CLOSED_UNLESS_SELECTED")
                + " NEW_FORWARD_NOT_OPENED NEW_HISTORICAL_HOLDOUT_NOT_OPENED PAPER_DB_NOT_ACCESSED PRODUCTION_BASELINE_UNCHANGED");
        Files.write(OUT.resolve(confirm ? "confirmation-report.txt" : "design-report.txt"), report,
                StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        report.forEach(System.out::println);
    }

    static String diagnosis(List<StudyRun> studies) {
        var rows = studies.stream().flatMap(run -> run.diagnostics().stream()).toList();
        return "completed=" + rows.size() + " winners=" + summarize(rows.stream()
                .filter(row -> row.identity().realizedR() > 0).toList()) + " losers=" + summarize(rows.stream()
                .filter(row -> row.identity().realizedR() < 0).toList());
    }
    static String summarize(List<DiagnosticTrade> rows) {
        return "n=" + rows.size() + ",breakout_atr=" + average(rows, r -> r.signal().breakoutDistanceAtr())
                + ",ema20_extension=" + average(rows, r -> r.signal().ema20ExtensionAtr())
                + ",rvol=" + average(rows, r -> r.signal().relativeVolume())
                + ",close_location=" + average(rows, r -> r.signal().closeLocation())
                + ",stop_atr=" + average(rows, r -> r.signal().stopDistanceAtr())
                + ",never_half_r=" + TrendPullbackV1Research.rate(rows.stream()
                .filter(row -> !row.outcome().achievedHalfR()).count(), rows.size());
    }
    interface Value { Double get(DiagnosticTrade row); }
    static Double average(List<DiagnosticTrade> rows, Value value) {
        return rows.stream().map(value::get).filter(java.util.Objects::nonNull).mapToDouble(Double::doubleValue)
                .average().stream().boxed().findFirst().orElse(null);
    }
    static BreakoutV4Concept.Run empty() { return new BreakoutV4Concept.Run(List.of(), 0, 0, 0, 0, List.of()); }
    static String sourceLock() throws Exception {
        var paths = List.of(Path.of("docs/experiments/momentum-continuation-v1/protocol.md"),
                Path.of("src/main/java/com/sree/swingengine/backtest/redesign/MomentumContinuationV1Concept.java"),
                Path.of("tools/MomentumContinuationV1Research.java"), Path.of("tools/TrendPullbackV1Research.java"),
                Path.of("tools/BreakoutV4Development.java"), Path.of("tools/BreakoutV5Confirmation2023.java"));
        var lock = new StringBuilder();
        for (var path : paths) lock.append(path).append('=').append(FrozenResearchDataset.sha256(path)).append('\n');
        return lock.toString();
    }
}
