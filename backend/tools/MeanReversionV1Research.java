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
import com.sree.swingengine.backtest.redesign.BreakoutV4Concept;
import com.sree.swingengine.backtest.redesign.MeanReversionV1Concept;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Two-phase, snapshot-only MEAN_REVERSION_V1 research with family-selection-bias gates. */
public final class MeanReversionV1Research {
    static final Path ROOT = Path.of("research-data/NSE-RESEARCH-2023PREFIX-V1");
    static final Path OUT = Path.of("docs/experiments/mean-reversion-v1");
    static final String PIN = "d47f50a9844f3c65b117a7fd03d58007b6744fb6459813fb77408303ca9ec6c3";

    record StudyRun(BacktestEngine.History history, List<BacktestTrade> reference,
                    Map<MeanReversionV1Concept.Concept, MeanReversionV1Concept.Run> concepts) {}
    record Gates(int completed, int symbols, int months, double maxShare, double firstThree,
                 double trimmed, double withoutTop, boolean completedPass, boolean symbolsPass,
                 boolean monthsPass, boolean sharePass, boolean positivePass, boolean pfPass,
                 boolean referencePass, boolean firstThreePass, boolean trimmedPass,
                 boolean topPass, boolean samplePass, boolean performancePass) {
        String line(boolean confirm) {
            return "completed=" + completed + ">=" + (confirm ? 20 : 40) + ":" + completedPass
                    + " symbols=" + symbols + ">=" + (confirm ? 15 : 25) + ":" + symbolsPass
                    + " months=" + months + ">=" + (confirm ? 4 : 8) + ":" + monthsPass
                    + " max_share=" + maxShare + "<=" + (confirm ? .15 : .10) + ":" + sharePass
                    + " positive_expectancy:" + positivePass
                    + " pf_at_least_" + (confirm ? "1.15" : "1.25") + ":" + pfPass
                    + " reference_expectancy_gate:" + referencePass
                    + " first3_stop_at_most_0.35=" + firstThree + ":" + firstThreePass
                    + " expectancy_without_best" + (confirm ? 3 : 5) + "=" + trimmed + ":" + trimmedPass
                    + " expectancy_without_top2_symbols=" + withoutTop + ":" + topPass;
        }
    }
    private MeanReversionV1Research() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 1 || !Set.of("design", "confirm").contains(args[0]))
            throw new IllegalArgumentException("design|confirm only");
        boolean confirm = args[0].equals("confirm");
        BreakoutV5DevBConfirmation.verifyRuntimeSourcesWithKnownCalendarExtension();
        var histories = FrozenResearchDataset.loadDevelopment(ROOT, PIN, null);
        var all = TrendPullbackV1Research.sessions();
        var dates = confirm ? all.subList(204, 307) : all.subList(0, 204);
        var eligible = TrendPullbackV1Research.eligibility();
        Files.createDirectories(OUT); String sourceLock = sourceLock();
        Path lock = OUT.resolve("pre-outcome-source-lock.txt");
        if (confirm) {
            if (!Files.exists(lock) || !Files.readString(lock).equals(sourceLock))
                throw new IllegalStateException("Frozen candidate source/protocol drift");
        } else if (Files.exists(lock)) {
            if (!Files.readString(lock).equals(sourceLock)) throw new IllegalStateException("Pre-outcome source drift");
            if (Files.exists(OUT.resolve("design-report.txt"))) throw new IllegalStateException("DESIGN already executed");
        } else Files.writeString(lock, sourceLock, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);

        MeanReversionV1Concept.Concept selected = null;
        if (confirm) {
            var freeze = FrozenResearchDataset.mapper().readTree(OUT.resolve("candidate.freeze.json").toFile());
            if ("NONE".equals(freeze.path("selected").asText()))
                throw new IllegalStateException("No DESIGN-selected candidate; confirmation remains locked");
            selected = MeanReversionV1Concept.Concept.valueOf(freeze.path("selected").asText());
            Path claim = OUT.resolve("confirmation.claim.json");
            if (Files.exists(claim) || Files.exists(OUT.resolve("confirmation-report.txt")))
                throw new IllegalStateException("INTERNAL_CONFIRMATION already claimed");
            var data = new LinkedHashMap<String, Object>();
            data.put("dataset", FrozenResearchDataset.VERSION); data.put("manifest_sha256", PIN);
            data.put("selected", selected.name()); data.put("rules", MeanReversionV1Concept.RULES);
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
        var config = BacktestConfig.defaults(dates.getFirst(), dates.getLast(),
                new BacktestConfig.Costs(true, new BigDecimal("5"), new BigDecimal("5"), new BigDecimal("10")));
        var studies = new ArrayList<StudyRun>(); int evaluations = 0;
        for (var history : histories) {
            var reference = new ArrayList<BacktestTrade>();
            for (var date : dates) {
                if (!eligible.contains(history.stock().getSymbol() + "@" + date)) continue;
                evaluations++;
                var analysis = pipeline.analyze(contexts.build(history.stock(), history.prices(), history.indicators(),
                        date, config.minimumWarmup()), date, date);
                var plan = analysis.getTradePlan();
                if (plan.getSetup() == StrategyAnalysisResult.Setup.PULLBACK
                        && plan.getStatus() == TradePlan.Status.ACTIONABLE)
                    reference.add(simulator.simulate(plan, history.prices(), dates, config));
            }
            var concepts = new LinkedHashMap<MeanReversionV1Concept.Concept, MeanReversionV1Concept.Run>();
            for (var concept : MeanReversionV1Concept.Concept.values()) {
                if (confirm && concept != selected) continue;
                concepts.put(concept, MeanReversionV1Concept.run(history, dates, config, eligible, concept));
            }
            studies.add(new StudyRun(history, List.copyOf(reference), Map.copyOf(concepts)));
        }
        write(confirm, dates, evaluations, studies, selected);
    }

    static void write(boolean confirm, List<LocalDate> dates, int evaluations, List<StudyRun> studies,
                      MeanReversionV1Concept.Concept selected) throws Exception {
        var reference = studies.stream().flatMap(run -> run.reference().stream()).toList();
        var mechanicsRuns = studies.stream().map(run -> new BreakoutV4Development.StockRun(run.history(),
                run.reference(), List.of(), empty(), empty())).toList();
        var referenceMetrics = BacktestMetrics.calculate(reference);
        var referenceMechanics = BreakoutV4Development.mechanics(reference, mechanicsRuns, dates);
        var report = new ArrayList<String>();
        report.add("PHASE=" + (confirm ? "INTERNAL_CONFIRMATION" : "DESIGN"));
        report.add("FAMILY_SELECTION_BIAS=FOURTH_FAMILY_ON_SAME_DEVELOPMENT; TWO_CONCEPT_LIMIT; STRICTER_GATES; DESIGN_PASS_ONLY_EXPLORATORY");
        report.add("DATASET=" + FrozenResearchDataset.VERSION + " MANIFEST_SHA256=" + PIN);
        report.add("WINDOW=" + dates.getFirst() + ".." + dates.getLast() + " SESSIONS=" + dates.size()
                + " ELIGIBLE_EVALUATIONS=" + evaluations);
        report.add("RULES=" + MeanReversionV1Concept.RULES);
        report.add("REFERENCE_BASELINE_PULLBACK=" + BreakoutV5Confirmation2023.metrics(reference,
                reference.size(), referenceMechanics));
        report.add("REFERENCE_BREADTH=" + TrendPullbackV1Research.breadth(reference));
        report.addAll(BreakoutV5Confirmation2023.concentration("REFERENCE", reference));

        var passing = new ArrayList<Map.Entry<MeanReversionV1Concept.Concept, Gates>>(); boolean anySample = false;
        for (var concept : MeanReversionV1Concept.Concept.values()) {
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
                    .<Map.Entry<MeanReversionV1Concept.Concept, Gates>>comparingDouble(e -> e.getValue().trimmed())
                    .reversed().thenComparing(e -> e.getKey() == MeanReversionV1Concept.Concept.BOLLINGER_REENTRY_EXHAUSTION ? 0 : 1))
                    .map(Map.Entry::getKey).findFirst().orElse(null);
            classification = choice != null ? "SELECTED_FOR_INTERNAL_CONFIRMATION" : anySample ? "REJECTED" : "INCONCLUSIVE";
            report.add("SELECTED=" + (choice == null ? "NONE" : choice)); report.add("CLASSIFICATION=" + classification);
            var freeze = new LinkedHashMap<String, Object>();
            freeze.put("family", "MEAN_REVERSION_V1"); freeze.put("selected", choice == null ? "NONE" : choice.name());
            freeze.put("rules", MeanReversionV1Concept.RULES); freeze.put("dataset", FrozenResearchDataset.VERSION);
            freeze.put("manifest_sha256", PIN); freeze.put("design_start", dates.getFirst().toString());
            freeze.put("design_end", dates.getLast().toString());
            freeze.put("confirmation_start", TrendPullbackV1Research.CONFIRM_START.toString());
            freeze.put("confirmation_end", TrendPullbackV1Research.CONFIRM_END.toString());
            freeze.put("source_lock_sha256", FrozenResearchDataset.sha256(OUT.resolve("pre-outcome-source-lock.txt")));
            freeze.put("classification", classification); freeze.put("family_selection_bias_adjusted", true);
            freeze.put("frozen_before_confirmation", true);
            Files.writeString(OUT.resolve("candidate.freeze.json"), FrozenResearchDataset.mapper()
                    .writerWithDefaultPrettyPrinter().writeValueAsString(freeze) + "\n",
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        } else {
            var trades = studies.stream().flatMap(run -> run.concepts().get(selected).trades().stream()).toList();
            var mechanics = BreakoutV4Development.mechanics(trades, mechanicsRuns, dates);
            var gate = gates(trades, referenceMetrics, mechanics, true);
            classification = !gate.samplePass() ? "INCONCLUSIVE"
                    : gate.performancePass() ? "READY_FOR_NEW_FORWARD" : "REJECTED";
            report.add("CLASSIFICATION=" + classification);
        }
        report.add("LOCKS=INTERNAL_CONFIRMATION_" + (confirm ? "CONSUMED" : "CLOSED_UNLESS_SELECTED")
                + " NEW_FORWARD_NOT_OPENED NEW_HISTORICAL_HOLDOUT_NOT_OPENED PAPER_DB_NOT_ACCESSED PRODUCTION_BASELINE_UNCHANGED PREVIOUS_EXPERIMENTS_FROZEN");
        Files.write(OUT.resolve(confirm ? "confirmation-report.txt" : "design-report.txt"), report,
                StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        report.forEach(System.out::println);
    }

    static Gates gates(List<BacktestTrade> trades, BacktestMetrics reference,
                       BreakoutV4Development.Mechanics mechanics, boolean confirm) {
        var completed = trades.stream().filter(BacktestTrade::completed).toList();
        var counts = completed.stream().collect(Collectors.groupingBy(t -> t.plan().getSymbol(), Collectors.counting()));
        int months = (int) completed.stream().map(t -> YearMonth.from(t.entryDate())).distinct().count();
        double share = completed.isEmpty() ? 1 : counts.values().stream().mapToLong(Long::longValue)
                .max().orElse(0) / (double) completed.size();
        var metrics = BacktestMetrics.calculate(trades); int trimCount = confirm ? 3 : 5;
        double firstThree = mechanics.completed() == 0 ? Double.NaN
                : mechanics.stoppedWithinThree() / (double) mechanics.completed();
        double trimmed = BreakoutV5Confirmation2023.trimmed(trades, trimCount);
        double withoutTop = BreakoutV5Confirmation2023.withoutTopSymbols(trades, 2);
        boolean completedPass = completed.size() >= (confirm ? 20 : 40);
        boolean symbolsPass = counts.size() >= (confirm ? 15 : 25);
        boolean monthsPass = months >= (confirm ? 4 : 8);
        boolean sharePass = share <= (confirm ? .15 : .10);
        boolean positive = metrics.expectancyR() != null && metrics.expectancyR().signum() > 0;
        BigDecimal pfFloor = new BigDecimal(confirm ? "1.15" : "1.25");
        boolean pf = metrics.profitFactor() != null && metrics.profitFactor().compareTo(pfFloor) >= 0;
        BigDecimal advantage = new BigDecimal(confirm ? "0.05" : "0.15");
        boolean referencePass = metrics.expectancyR() != null && reference.expectancyR() != null
                && metrics.expectancyR().compareTo(reference.expectancyR().add(advantage)) >= 0;
        boolean firstThreePass = Double.isFinite(firstThree) && firstThree <= .35;
        boolean trimmedPass = Double.isFinite(trimmed) && trimmed > 0;
        boolean topPass = Double.isFinite(withoutTop) && withoutTop > 0;
        boolean sample = completedPass && symbolsPass && monthsPass && sharePass;
        boolean performance = positive && pf && referencePass && firstThreePass && trimmedPass && topPass;
        return new Gates(completed.size(), counts.size(), months, share, firstThree, trimmed, withoutTop,
                completedPass, symbolsPass, monthsPass, sharePass, positive, pf, referencePass,
                firstThreePass, trimmedPass, topPass, sample, performance);
    }

    static BreakoutV4Concept.Run empty() { return new BreakoutV4Concept.Run(List.of(), 0, 0, 0, 0, List.of()); }
    static String sourceLock() throws Exception {
        var paths = List.of(Path.of("docs/experiments/mean-reversion-v1/protocol.md"),
                Path.of("src/main/java/com/sree/swingengine/backtest/redesign/MeanReversionV1Concept.java"),
                Path.of("tools/MeanReversionV1Research.java"), Path.of("tools/TrendPullbackV1Research.java"),
                Path.of("tools/BreakoutV4Development.java"), Path.of("tools/BreakoutV5Confirmation2023.java"));
        var lock = new StringBuilder();
        for (var path : paths) lock.append(path).append('=').append(FrozenResearchDataset.sha256(path)).append('\n');
        return lock.toString();
    }
}
