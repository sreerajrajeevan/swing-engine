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
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;

/** One-use, snapshot-only confirmation of the frozen V5 CONTINUATION hypothesis. */
public final class BreakoutV5Confirmation2023 {
    static final String DATASET = "NSE-RESEARCH-2022PREFIX-V1";
    static final String DATASET_PIN = "70858ecbde60a1c876d446414dfb469c426976f0bb918b77f6d76dd304ffffe4";
    static final String HYPOTHESIS = "BREAKOUT-V5-CONTINUATION-SAMPLE-LIMITED-V1";
    static final String FREEZE_PIN = "9f38d4751f3caf1f0b2961cea51b42d4c34a5fe4973db0c3b9c30919b0c603d3";
    static final String IMPLEMENTATION_PIN = "78561a6f29b47540858cd42491d856311ccc45929d11051a1f20934e34337a1d";
    static final String PROTOCOL_PIN = "03bdd713caa84c92102e588d2c26f51597b2233560ac3926175d5d1a2b9f83a9";
    static final String RULES = "BASE_20D_TRAILING_5D_MIN_3ATR_MAX_2_SEPARATED_BASE_TOUCHES_025ATR_"
            + "T1_CONFIRM_CLOSE_ABOVE_SIGNAL_HIGH_T2_ACTUAL_OPEN_ABOVE_RESISTANCE_"
            + "STOP025_1TO3ATR_TARGET2R3R_OVERHEAD60_MIN15R_COST5_5_10_HOLD20";
    static final LocalDate START = LocalDate.of(2023, 1, 3);
    static final LocalDate END = LocalDate.of(2023, 12, 29);
    static final int EXPECTED_SESSIONS = 245;
    static final int MIN_COMPLETED = 40;
    static final int MIN_SYMBOLS = 20;
    static final int MIN_MONTHS = 6;
    static final double MAX_SYMBOL_SHARE = 0.15;
    static final BigDecimal MIN_PROFIT_FACTOR = new BigDecimal("1.10");
    static final BigDecimal MIN_EXPECTANCY_ADVANTAGE = new BigDecimal("0.10");

    static final Path ROOT = Path.of("research-data", DATASET);
    static final Path FREEZE = Path.of("docs/experiments/breakout-v5/continuation-sample-limited.freeze.json");
    static final Path PROTOCOL = Path.of("docs/experiments/breakout-v5/protocol.md");
    static final Path IMPLEMENTATION = Path.of("src/main/java/com/sree/swingengine/backtest/redesign/BreakoutV4Concept.java");
    static final Path OUT = Path.of("docs/experiments/breakout-v5/2023-confirmation");

    private BreakoutV5Confirmation2023() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 0) throw new IllegalArgumentException("No boundary, rule or gate override is permitted");
        requireFrozenInputs();
        List<LocalDate> sessions = sessions();
        Set<String> eligibility = eligibility();
        List<BacktestEngine.History> histories = loadHistories();

        Files.createDirectories(OUT);
        Path claim = OUT.resolve("claim.json");
        if (Files.exists(claim) || Files.exists(OUT.resolve("report.txt"))) {
            throw new IllegalStateException("The sealed 2023 confirmation partition has already been claimed");
        }
        writeClaim(claim);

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
            var baseline = new ArrayList<BacktestTrade>();
            String symbol = history.stock().getSymbol();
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
        var baselineMetrics = BacktestMetrics.calculate(baseline);
        var continuationMetrics = BacktestMetrics.calculate(continuation);
        var baselineMechanics = BreakoutV4Development.mechanics(baseline, runs, sessions);
        var continuationMechanics = BreakoutV4Development.mechanics(continuation, runs, sessions);
        var gates = gates(baselineMetrics, continuationMetrics, baselineMechanics, continuationMechanics,
                continuation);
        String classification = classify(gates.sampleAndBreadthPass(), gates.performancePass());

        var report = new ArrayList<String>();
        report.add("RUN=ONE_TIME_2023_CONFIRMATION");
        report.add("DATASET=" + DATASET + " MANIFEST_SHA256=" + DATASET_PIN);
        report.add("HYPOTHESIS=" + HYPOTHESIS + " FREEZE_SHA256=" + FREEZE_PIN);
        report.add("RULES=" + RULES);
        report.add("WINDOW=" + START + ".." + END + " SESSIONS=" + sessions.size()
                + " ELIGIBLE_EVALUATIONS=" + evaluations);
        report.add("BASELINE=" + metrics(baseline, baseline.size(), baselineMechanics));
        report.add("CONTINUATION=" + metrics(continuation, continuationSignals, continuationMechanics));
        report.add("CONTINUATION_FLOW=structural_signals=" + continuationSignals
                + " confirmations=" + continuationRuns.stream().mapToInt(run -> run.confirmations()).sum()
                + " confirmation_rejected=" + continuationRuns.stream().mapToInt(run -> run.confirmationRejected()).sum()
                + " entry_rejected=" + continuationRuns.stream().mapToInt(run -> run.entryRejected()).sum()
                + " fold_end_expired=" + continuationRuns.stream().mapToInt(run -> run.foldEndExpired()).sum());
        report.add("TRADE_REDUCTION=signals=" + reduction(continuationSignals, baseline.size())
                + " fills=" + reduction(continuationMetrics.filledTrades(), baselineMetrics.filledTrades())
                + " completed=" + reduction(continuationMetrics.completedTrades(), baselineMetrics.completedTrades()));
        report.add("GATES=" + gates.line());
        report.addAll(concentration("BASELINE", baseline));
        report.addAll(concentration("CONTINUATION", continuation));
        report.add("CLASSIFICATION=" + classification);
        report.add("LOCKS=DEV_B_NOT_OPENED NEW_FORWARD_NOT_OPENED NEW_HISTORICAL_HOLDOUT_NOT_OPENED PAPER_DB_NOT_ACCESSED PRODUCTION_BASELINE_UNCHANGED");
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

    static String classify(boolean sampleAndBreadthPass, boolean performancePass) {
        if (!sampleAndBreadthPass) return "INCONCLUSIVE";
        return performancePass ? "PASSES_2023_CONFIRMATION" : "REJECTED";
    }

    static Gates gates(BacktestMetrics baseline, BacktestMetrics continuation,
                       BreakoutV4Development.Mechanics baselineMechanics,
                       BreakoutV4Development.Mechanics continuationMechanics,
                       List<BacktestTrade> trades) {
        var completed = trades.stream().filter(BacktestTrade::completed).toList();
        var symbolCounts = completed.stream().collect(Collectors.groupingBy(
                trade -> trade.plan().getSymbol(), Collectors.counting()));
        int months = (int) completed.stream().map(trade -> YearMonth.from(trade.entryDate())).distinct().count();
        double maxShare = completed.isEmpty() ? 1.0 : symbolCounts.values().stream().mapToLong(Long::longValue)
                .max().orElse(0L) / (double) completed.size();
        boolean completedPass = completed.size() >= MIN_COMPLETED;
        boolean symbolsPass = symbolCounts.size() >= MIN_SYMBOLS;
        boolean monthsPass = months >= MIN_MONTHS;
        boolean sharePass = maxShare <= MAX_SYMBOL_SHARE;
        boolean positiveExpectancy = positive(continuation.expectancyR());
        boolean profitFactor = continuation.profitFactor() != null
                && continuation.profitFactor().compareTo(MIN_PROFIT_FACTOR) >= 0;
        boolean advantage = continuation.expectancyR() != null && baseline.expectancyR() != null
                && continuation.expectancyR().compareTo(baseline.expectancyR().add(MIN_EXPECTANCY_ADVANTAGE)) >= 0;
        BigDecimal baselineFirstThree = rate(baselineMechanics.stoppedWithinThree(), baselineMechanics.completed());
        BigDecimal continuationFirstThree = rate(continuationMechanics.stoppedWithinThree(), continuationMechanics.completed());
        boolean firstThree = baselineFirstThree != null && continuationFirstThree != null
                && continuationFirstThree.compareTo(baselineFirstThree) <= 0;
        double trimmed = trimmed(trades, 5);
        double withoutTopTwo = withoutTopSymbols(trades, 2);
        boolean trimmedPass = Double.isFinite(trimmed) && trimmed > 0;
        boolean topSymbolsPass = Double.isFinite(withoutTopTwo) && withoutTopTwo > 0;
        boolean samplePass = completedPass && symbolsPass && monthsPass && sharePass;
        boolean performancePass = positiveExpectancy && profitFactor && advantage && firstThree
                && trimmedPass && topSymbolsPass;
        return new Gates(completed.size(), symbolCounts.size(), months, maxShare, baselineFirstThree,
                continuationFirstThree, trimmed, withoutTopTwo, completedPass, symbolsPass, monthsPass,
                sharePass, positiveExpectancy, profitFactor, advantage, firstThree, trimmedPass,
                topSymbolsPass, samplePass, performancePass);
    }

    record Gates(int completed, int symbols, int months, double maxSymbolShare,
                 BigDecimal baselineFirstThree, BigDecimal continuationFirstThree,
                 double trimmedBestFiveExpectancy, double withoutTopTwoSymbolsExpectancy,
                 boolean completedPass, boolean symbolsPass, boolean monthsPass, boolean sharePass,
                 boolean positiveExpectancyPass, boolean profitFactorPass, boolean advantagePass,
                 boolean firstThreePass, boolean trimmedPass, boolean topSymbolsPass,
                 boolean sampleAndBreadthPass, boolean performancePass) {
        String line() {
            return "completed=" + completed + ">=" + MIN_COMPLETED + ":" + completedPass
                    + " symbols=" + symbols + ">=" + MIN_SYMBOLS + ":" + symbolsPass
                    + " months=" + months + ">=" + MIN_MONTHS + ":" + monthsPass
                    + " max_symbol_share=" + maxSymbolShare + "<=" + MAX_SYMBOL_SHARE + ":" + sharePass
                    + " positive_expectancy:" + positiveExpectancyPass
                    + " pf_at_least_1.10:" + profitFactorPass
                    + " expectancy_at_least_baseline_plus_0.10R:" + advantagePass
                    + " first3_stop_no_worse baseline=" + baselineFirstThree
                    + " continuation=" + continuationFirstThree + ":" + firstThreePass
                    + " expectancy_without_best5=" + trimmedBestFiveExpectancy + ":" + trimmedPass
                    + " expectancy_without_top2_symbols=" + withoutTopTwoSymbolsExpectancy + ":" + topSymbolsPass;
        }
    }

    static String metrics(List<BacktestTrade> trades, int signals, BreakoutV4Development.Mechanics mechanics) {
        return BreakoutV4Development.metrics(trades, signals, mechanics)
                + " censored_or_invalid=" + BacktestMetrics.calculate(trades).censoredOrInvalid()
                + " mean_r=" + BacktestMetrics.calculate(trades).expectancyR();
    }

    static List<String> concentration(String label, List<BacktestTrade> trades) {
        var completed = trades.stream().filter(BacktestTrade::completed).toList();
        var netBySymbol = new TreeMap<String, BigDecimal>();
        for (var trade : completed) netBySymbol.merge(trade.plan().getSymbol(), trade.realizedR(), BigDecimal::add);
        var orderedSymbols = netBySymbol.entrySet().stream()
                .sorted(Map.Entry.<String, BigDecimal>comparingByValue().reversed()
                        .thenComparing(Map.Entry.comparingByKey())).toList();
        String topThree = orderedSymbols.stream().limit(3)
                .map(entry -> entry.getKey() + ":" + entry.getValue()).collect(Collectors.joining(","));
        var topTwo = orderedSymbols.stream().limit(2).map(Map.Entry::getKey).toList();
        BigDecimal net = completed.stream().map(BacktestTrade::realizedR).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal bestFive = completed.stream().sorted(Comparator.comparing(BacktestTrade::realizedR).reversed())
                .limit(5).map(BacktestTrade::realizedR).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal share = net.signum() == 0 ? null : bestFive.divide(net, MathContext.DECIMAL128);
        return List.of(label + "_TOP3_SYMBOL_CONTRIBUTIONS=" + topThree,
                label + "_TOP2_SYMBOLS=" + String.join(",", topTwo),
                label + "_NET_R=" + net + " BEST5_R=" + bestFive + " BEST5_SHARE_OF_NET=" + share,
                label + "_WITHOUT_BEST5_EXPECTANCY=" + trimmed(trades, 5),
                label + "_WITHOUT_TOP2_SYMBOLS_EXPECTANCY=" + withoutTopSymbols(trades, 2));
    }

    static double trimmed(List<BacktestTrade> trades, int count) {
        return trades.stream().filter(BacktestTrade::completed)
                .sorted(Comparator.comparing(BacktestTrade::realizedR).reversed()).skip(count)
                .mapToDouble(trade -> trade.realizedR().doubleValue()).average().orElse(Double.NaN);
    }

    static double withoutTopSymbols(List<BacktestTrade> trades, int count) {
        var sums = new HashMap<String, Double>();
        trades.stream().filter(BacktestTrade::completed).forEach(trade ->
                sums.merge(trade.plan().getSymbol(), trade.realizedR().doubleValue(), Double::sum));
        var top = sums.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue().reversed()
                        .thenComparing(Map.Entry.comparingByKey())).limit(count).map(Map.Entry::getKey)
                .collect(Collectors.toSet());
        return trades.stream().filter(BacktestTrade::completed)
                .filter(trade -> !top.contains(trade.plan().getSymbol()))
                .mapToDouble(trade -> trade.realizedR().doubleValue()).average().orElse(Double.NaN);
    }

    static BigDecimal reduction(int candidate, int baseline) {
        return baseline == 0 ? null : BigDecimal.ONE.subtract(BigDecimal.valueOf(candidate)
                .divide(BigDecimal.valueOf(baseline), MathContext.DECIMAL128));
    }

    static boolean positive(BigDecimal value) { return value != null && value.signum() > 0; }

    static BigDecimal rate(int numerator, int denominator) {
        return denominator == 0 ? null : BigDecimal.valueOf(numerator)
                .divide(BigDecimal.valueOf(denominator), MathContext.DECIMAL128);
    }

    static void requireFrozenInputs() throws Exception {
        verifySnapshot(ROOT, DATASET_PIN);
        requireHash(FREEZE, FREEZE_PIN, "hypothesis freeze");
        requireHash(IMPLEMENTATION, IMPLEMENTATION_PIN, "CONTINUATION implementation");
        requireHash(PROTOCOL, PROTOCOL_PIN, "V5 protocol");
        JsonNode freeze = FrozenResearchDataset.mapper().readTree(FREEZE.toFile());
        if (!HYPOTHESIS.equals(freeze.path("hypothesis_id").asText())
                || !"CONTINUATION".equals(freeze.path("confirmation").asText())
                || !RULES.equals(freeze.path("rules").asText())
                || !freeze.path("frozen_before_2023_strategy_outcomes").asBoolean()) {
            throw new IllegalStateException("Frozen hypothesis identity/rules drift");
        }
    }

    static void verifySnapshot(Path root, String pin) throws Exception {
        requireHash(root.resolve("manifest.json"), pin, "dataset manifest");
        JsonNode manifest = FrozenResearchDataset.mapper().readTree(root.resolve("manifest.json").toFile());
        if (!DATASET.equals(manifest.path("dataset_id").asText())
                || !START.toString().equals(manifest.path("confirmation_start").asText())
                || !END.toString().equals(manifest.path("confirmation_end").asText())
                || manifest.path("confirmation_sessions").asInt() != EXPECTED_SESSIONS) {
            throw new IllegalStateException("Dataset identity/boundary drift");
        }
        for (var iterator = manifest.path("snapshot_files").fields(); iterator.hasNext();) {
            var entry = iterator.next();
            requireHash(inside(root, entry.getKey()), entry.getValue().asText(), "snapshot payload " + entry.getKey());
        }
        for (var iterator = manifest.path("runtime_sources").fields(); iterator.hasNext();) {
            var entry = iterator.next();
            requireHash(inside(Path.of("."), entry.getKey()), entry.getValue().asText(), "runtime source " + entry.getKey());
        }
    }

    static Path inside(Path root, String child) throws Exception {
        Path base = root.toRealPath();
        Path path = base.resolve(child).normalize();
        if (!path.startsWith(base) || !path.toRealPath().startsWith(base)) {
            throw new IllegalStateException("Snapshot path escape");
        }
        return path;
    }

    static void requireHash(Path path, String expected, String label) throws Exception {
        if (!Files.isRegularFile(path) || !FrozenResearchDataset.sha256(path).equals(expected)) {
            throw new IllegalStateException(label + " hash mismatch");
        }
    }

    static List<LocalDate> sessions() throws Exception {
        Path calendar = ROOT.resolve("sources/src/main/resources/market-data/nse-equity-sessions-2022-2026.csv");
        try (var lines = Files.lines(calendar)) {
            var result = lines.skip(1).map(line -> LocalDate.parse(line.split(",")[0]))
                    .filter(date -> !date.isBefore(START) && !date.isAfter(END)).toList();
            if (result.size() != EXPECTED_SESSIONS || !result.getFirst().equals(START)
                    || !result.getLast().equals(END) || new TreeSet<>(result).size() != result.size()) {
                throw new IllegalStateException("Confirmation calendar drift");
            }
            return result;
        }
    }

    static Set<String> eligibility() throws Exception {
        var result = new HashSet<String>();
        Path file = ROOT.resolve("confirmation-eligibility.csv.gz");
        try (var reader = new BufferedReader(new InputStreamReader(
                new GZIPInputStream(Files.newInputStream(file)), StandardCharsets.UTF_8))) {
            if (!"symbol,date,official_2022,warm,risk_available,gap_free,eligible".equals(reader.readLine())) {
                throw new IllegalStateException("Eligibility schema drift");
            }
            String line;
            while ((line = reader.readLine()) != null) {
                String[] values = line.split(",", -1);
                LocalDate date = LocalDate.parse(values[1]);
                if (!date.isBefore(START) && !date.isAfter(END) && "true".equals(values[6])) {
                    result.add(values[0] + "@" + values[1]);
                }
            }
        }
        if (result.size() != 59101) throw new IllegalStateException("Eligible evaluation count drift");
        return Set.copyOf(result);
    }

    static List<BacktestEngine.History> loadHistories() throws Exception {
        var result = new ArrayList<BacktestEngine.History>();
        var symbols = new HashSet<String>();
        var mapper = FrozenResearchDataset.mapper();
        try (var reader = new BufferedReader(new InputStreamReader(new GZIPInputStream(
                Files.newInputStream(ROOT.resolve("confirmation-history.jsonl.gz"))), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                var row = mapper.readValue(line, FrozenResearchDataset.HistoryRow.class);
                if (row.stock() == null || row.stock().getSymbol() == null || row.prices() == null
                        || row.indicators() == null || !symbols.add(row.stock().getSymbol())) {
                    throw new IllegalStateException("Incomplete/duplicate snapshot history");
                }
                var priceDates = new TreeSet<LocalDate>();
                for (var price : row.prices()) {
                    if (price.getTradingDate() == null || price.getTradingDate().isAfter(END)
                            || !priceDates.add(price.getTradingDate())) throw new IllegalStateException("Invalid price history");
                }
                var indicatorDates = new TreeSet<LocalDate>();
                for (var indicator : row.indicators()) {
                    if (indicator.getTradingDate() == null || indicator.getTradingDate().isAfter(END)
                            || !indicatorDates.add(indicator.getTradingDate())) throw new IllegalStateException("Invalid indicator history");
                }
                if (!priceDates.equals(indicatorDates)) throw new IllegalStateException("Unaligned frozen history");
                result.add(new BacktestEngine.History(row.stock(), List.copyOf(row.prices()),
                        List.copyOf(row.indicators())));
            }
        }
        if (result.size() != 501) throw new IllegalStateException("Frozen universe count drift");
        return List.copyOf(result);
    }

    static void writeClaim(Path claim) throws Exception {
        var data = new LinkedHashMap<String, Object>();
        data.put("dataset", DATASET);
        data.put("dataset_manifest_sha256", DATASET_PIN);
        data.put("hypothesis", HYPOTHESIS);
        data.put("hypothesis_freeze_sha256", FREEZE_PIN);
        data.put("implementation_sha256", IMPLEMENTATION_PIN);
        data.put("protocol_sha256", PROTOCOL_PIN);
        data.put("start", START.toString());
        data.put("end", END.toString());
        data.put("sessions", EXPECTED_SESSIONS);
        data.put("rules", RULES);
        data.put("original_gates", Map.of(
                "minimum_completed", MIN_COMPLETED,
                "minimum_symbols", MIN_SYMBOLS,
                "minimum_entry_months", MIN_MONTHS,
                "maximum_symbol_share", MAX_SYMBOL_SHARE,
                "minimum_profit_factor", MIN_PROFIT_FACTOR.toPlainString(),
                "minimum_expectancy_advantage_r", MIN_EXPECTANCY_ADVANTAGE.toPlainString(),
                "positive_expectancy", true,
                "first_three_session_stop_rate_no_worse_than_baseline", true,
                "positive_after_removing_best_five_trades", true,
                "positive_after_removing_top_two_contributing_symbols", true));
        data.put("status", "CLAIMED_BEFORE_OUTCOME_CALCULATION");
        Files.writeString(claim, FrozenResearchDataset.mapper().writerWithDefaultPrettyPrinter()
                        .writeValueAsString(data) + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
    }
}
