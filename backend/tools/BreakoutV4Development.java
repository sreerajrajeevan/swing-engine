import com.sree.swingengine.analysis.AnalysisService;
import com.sree.swingengine.backtest.HistoricalContextBuilder;
import com.sree.swingengine.analysis.momentum.MomentumAnalyzer;
import com.sree.swingengine.analysis.overall.OverallScoreCalculator;
import com.sree.swingengine.analysis.planning.TradePlanner;
import com.sree.swingengine.analysis.risk.RiskAnalyzer;
import com.sree.swingengine.analysis.strategy.StrategyAnalyzer;
import com.sree.swingengine.analysis.trend.TrendAnalyzer;
import com.sree.swingengine.analysis.volume.VolumeAnalyzer;
import com.sree.swingengine.backtest.BacktestEngine;
import com.sree.swingengine.backtest.BacktestMetrics;
import com.sree.swingengine.backtest.BacktestResult;
import com.sree.swingengine.backtest.BacktestTrade;
import com.sree.swingengine.backtest.TradeSimulator;
import com.sree.swingengine.backtest.diagnostics.DiagnosticFeatureExtractor;
import com.sree.swingengine.backtest.diagnostics.DiagnosticTrade;
import com.sree.swingengine.backtest.redesign.BreakoutMechanicsAudit;
import com.sree.swingengine.backtest.redesign.BreakoutV4Concept;
import com.sree.swingengine.backtest.redesign.NewHistoricalV4Protocol;
import com.sree.swingengine.entity.DailyIndicator;
import com.sree.swingengine.entity.DailyPrice;
import com.sree.swingengine.entity.Stock;

import java.io.BufferedWriter;
import java.math.BigDecimal;
import java.math.MathContext;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** Development-only comparison of two predeclared structural/entry concepts. */
class BreakoutV4Development {
    private static final String HOLD = "STRUCTURAL_BASE_T1_CLOSE_ABOVE_RESISTANCE_T2_OPEN";
    private static final String CONTINUATION = "STRUCTURAL_BASE_T1_CLOSE_ABOVE_SIGNAL_HIGH_T2_OPEN";

    record StockRun(BacktestEngine.History history, List<BacktestTrade> baseline,
                    List<BreakoutMechanicsAudit.Audit> audits,
                    BreakoutV4Concept.Run hold, BreakoutV4Concept.Run continuation) {}

    record Mechanics(int completed, int stoppedWithinThree, int entryDayStops,
                     int neverHalfR, int ambiguousHalfRAndStop, int distinctSymbols) {}

    @SuppressWarnings({"unchecked", "rawtypes"})
    static <T> T map(ResultSet r, Class<T> type) throws Exception {
        T row = type.getConstructor().newInstance();
        for (var f : type.getDeclaredFields()) {
            if (f.getName().equals("stock")) continue;
            String column = f.getName().replaceAll("([a-z])([A-Z])", "$1_$2").toLowerCase();
            var annotation = f.getAnnotation(jakarta.persistence.Column.class);
            if (annotation != null && !annotation.name().isEmpty()) column = annotation.name();
            Object value;
            try { value = r.getObject(column); }
            catch (SQLException e) { column = f.getName().toLowerCase(Locale.ROOT); value = r.getObject(column); }
            if (value == null) continue;
            if (f.getType() == LocalDate.class) value = r.getObject(column, LocalDate.class);
            if (f.getType().isEnum()) value = Enum.valueOf((Class) f.getType(), value.toString());
            f.setAccessible(true);
            f.set(row, value);
        }
        return row;
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Only database properties path is accepted");
        var window = NewHistoricalV4Protocol.development();
        var properties = new Properties();
        try (var reader = Files.newBufferedReader(Path.of(args[0]))) { properties.load(reader); }
        var pipeline = new AnalysisService(null, null, new TrendAnalyzer(), new MomentumAnalyzer(),
                new VolumeAnalyzer(), new RiskAnalyzer(), new OverallScoreCalculator(),
                new StrategyAnalyzer(), new TradePlanner());
        var engine = new BacktestEngine(new HistoricalContextBuilder(), pipeline, new TradeSimulator(), null, null);
        var extractor = new DiagnosticFeatureExtractor();
        var runs = new ArrayList<StockRun>();
        String paperBefore;

        try (var db = DriverManager.getConnection(properties.getProperty("spring.datasource.url"),
                properties.getProperty("spring.datasource.username"), properties.getProperty("spring.datasource.password"))) {
            db.setReadOnly(true);
            db.setAutoCommit(false);
            db.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            paperBefore = paperFingerprint(db);
            try (var q = db.createStatement(); var stockRows = q.executeQuery("select * from stocks order by symbol")) {
                while (stockRows.next()) {
                    var stock = map(stockRows, Stock.class);
                    var prices = new ArrayList<DailyPrice>();
                    var indicators = new ArrayList<DailyIndicator>();
                    try (var p = db.prepareStatement("select * from daily_price where stock_id=? and trading_date<=? order by trading_date")) {
                        p.setLong(1, stock.getId()); p.setObject(2, window.end());
                        try (var r = p.executeQuery()) { while (r.next()) prices.add(map(r, DailyPrice.class)); }
                    }
                    try (var p = db.prepareStatement("select * from daily_indicator where stock_id=? and trading_date<=? order by trading_date")) {
                        p.setLong(1, stock.getId()); p.setObject(2, window.end());
                        try (var r = p.executeQuery()) { while (r.next()) indicators.add(map(r, DailyIndicator.class)); }
                    }
                    var history = new BacktestEngine.History(stock, prices, indicators);
                    NewHistoricalV4Protocol.requireBoundedHistory(window, history);
                    var baselineResult = engine.run(List.of(history), window.sessions(), window.config());
                    var baseline = baselineResult.trades().stream()
                            .filter(t -> t.plan().getSetup().name().equals("BREAKOUT")).toList();
                    var evaluations = baselineResult.evaluations().stream().collect(Collectors.toMap(
                            BacktestResult.Evaluation::date, e -> e));
                    var audits = new ArrayList<BreakoutMechanicsAudit.Audit>();
                    for (var trade : baseline) {
                        DiagnosticTrade diagnosed = trade.completed()
                                ? extractor.extract(trade, evaluations.get(trade.plan().getEvaluationDate()), history, window.sessions()) : null;
                        audits.add(BreakoutMechanicsAudit.extract(trade, history, window.sessions(), diagnosed));
                    }
                    var hold = BreakoutV4Concept.run(history, window.sessions(), window.config(), baseline, BreakoutV4Concept.Confirmation.HOLD);
                    var continuation = BreakoutV4Concept.run(history, window.sessions(), window.config(), baseline, BreakoutV4Concept.Confirmation.CONTINUATION);
                    runs.add(new StockRun(history, baseline, List.copyOf(audits), hold, continuation));
                }
            }
            db.rollback();
            String paperAfter = paperFingerprint(db);
            if (!paperBefore.equals(paperAfter)) throw new IllegalStateException("Paper fingerprint changed concurrently; investigate independently of research");
            db.rollback();
        }
        write(window, runs);
        Files.writeString(Path.of("build/reports/breakout-v4/development/paper-before.txt"), paperBefore);
    }

    static String paperFingerprint(Connection db) throws Exception {
        var out = new StringBuilder();
        for (var table : List.of("paper_journal", "paper_signal", "paper_trade")) {
            try (var q = db.createStatement(); var r = q.executeQuery(
                    "select count(*), md5(coalesce(string_agg(row_hash, ',' order by row_hash),'')) "
                    + "from (select md5(row_to_json(t)::text) row_hash from " + table + " t) x")) {
                r.next(); out.append(table).append("|").append(r.getLong(1)).append("|").append(r.getString(2)).append("\n");
            }
        }
        return out.toString();
    }

    static void write(NewHistoricalV4Protocol.Window window, List<StockRun> runs) throws Exception {
        var output = Path.of("build/reports/breakout-v4/development");
        Files.createDirectories(output);
        var baseline = runs.stream().flatMap(r -> r.baseline().stream()).toList();
        var hold = runs.stream().flatMap(r -> r.hold().trades().stream()).toList();
        var continuation = runs.stream().flatMap(r -> r.continuation().trades().stream()).toList();
        var audits = runs.stream().flatMap(r -> r.audits().stream()).toList();
        int structuralSignals = runs.stream().mapToInt(r -> r.hold().signals().size()).sum();
        int holdConfirmations = runs.stream().mapToInt(r -> r.hold().confirmations()).sum();
        int continuationConfirmations = runs.stream().mapToInt(r -> r.continuation().confirmations()).sum();
        var report = new ArrayList<String>();
        report.add("PHASE=NEW_DEVELOPMENT_ONLY");
        report.add("WINDOW=" + window.start() + ".." + window.end());
        report.add("SESSIONS=" + window.sessions().size());
        report.add("STOCKS=" + runs.size());
        report.add("BASELINE=" + metrics(baseline, baseline.size(), mechanics(baseline, runs, window.sessions())));
        report.add("CONCEPT_1=" + HOLD);
        report.add("CONCEPT_1_FLOW=structural_signals=" + structuralSignals + " structural_symbols=" + runs.stream().flatMap(r -> r.hold().signals().stream()).map(BreakoutV4Concept.Candidate::symbol).distinct().count() + " confirmations=" + holdConfirmations
                + " confirmation_rejected=" + runs.stream().mapToInt(r -> r.hold().confirmationRejected()).sum()
                + " entry_rejected=" + runs.stream().mapToInt(r -> r.hold().entryRejected()).sum()
                + " fold_end_expired=" + runs.stream().mapToInt(r -> r.hold().foldEndExpired()).sum());
        report.add("CONCEPT_1_RESULT=" + metrics(hold, structuralSignals, mechanics(hold, runs, window.sessions())));
        report.add("CONCEPT_2=" + CONTINUATION);
        report.add("CONCEPT_2_FLOW=structural_signals=" + structuralSignals + " confirmations=" + continuationConfirmations
                + " entry_rejected=" + runs.stream().mapToInt(r -> r.continuation().entryRejected()).sum()
                + " fold_end_expired=" + runs.stream().mapToInt(r -> r.continuation().foldEndExpired()).sum());
        report.add("CONCEPT_2_RESULT=" + metrics(continuation, structuralSignals, mechanics(continuation, runs, window.sessions())));
        report.add("MFE_NOTE=never_half_r_rate uses full-bar highs (definitely never, lower bound on failure); diagnosis half_r_not_confirmed_lower_mfe uses conservative MFE excluding ambiguous entry/exit highs (upper bound on failure), not the same statistic.");
        report.addAll(conditionComparisons(audits, runs));
        report.addAll(concentration("BASELINE", baseline));
        report.addAll(concentration("CONCEPT_1", hold));
        report.addAll(concentration("CONCEPT_2", continuation));
        report.add("LOCKS=NEW_FORWARD_NOT_QUERIED NEW_HISTORICAL_HOLDOUT_NOT_QUERIED OLD_FOLDS_NOT_QUERIED EXTERNAL_VALIDATION_NOT_QUERIED");
        Files.write(output.resolve("report.txt"), report);
        writeAudits(output.resolve("baseline-audits.csv"), audits);
        writeTrades(output.resolve("baseline-trades.csv"), baseline);
        writeTrades(output.resolve("hold-trades.csv"), hold);
        writeTrades(output.resolve("continuation-trades.csv"), continuation);
        report.forEach(System.out::println);
    }

    static String metrics(List<BacktestTrade> trades, int signals, Mechanics mechanics) {
        BacktestMetrics m = BacktestMetrics.calculate(trades);
        return "signals=" + signals + " fills=" + m.filledTrades() + " completed=" + m.completedTrades()
                + " distinct_signal_symbols=" + trades.stream().map(t -> t.plan().getSymbol()).distinct().count()
                + " distinct_completed_symbols=" + mechanics.distinctSymbols() + " wins=" + m.wins() + " losses=" + m.losses()
                + " win_rate=" + m.winRate() + " avg_win_r=" + m.averageWinningR() + " avg_loss_r=" + m.averageLosingR()
                + " expectancy_r=" + m.expectancyR() + " median_r=" + m.medianR() + " profit_factor=" + m.profitFactor()
                + " stop_rate=" + m.stopHitRate() + " target_rate=" + m.targetHitRate() + " timeout_rate=" + m.timeoutRate()
                + " avg_holding=" + m.averageHoldingSessions() + " stopped_within3_rate=" + rate(mechanics.stoppedWithinThree(), mechanics.completed())
                + " entry_day_stop_rate=" + rate(mechanics.entryDayStops(), mechanics.completed())
                + " never_half_r_rate=" + rate(mechanics.neverHalfR(), mechanics.completed())
                + " ambiguous_half_r_and_stop=" + mechanics.ambiguousHalfRAndStop();
    }

    static Mechanics mechanics(List<BacktestTrade> trades, List<StockRun> runs, List<LocalDate> sessions) {
        var histories = runs.stream().collect(Collectors.toMap(r -> r.history().stock().getSymbol(), StockRun::history));
        int completed = 0, stopped3 = 0, entryStops = 0, never = 0, ambiguous = 0;
        var symbols = new java.util.HashSet<String>();
        for (var trade : trades) {
            if (!trade.completed()) continue;
            completed++; symbols.add(trade.plan().getSymbol());
            if (trade.exitReason() == BacktestTrade.ExitReason.STOP && trade.holdingSessions() <= 3) stopped3++;
            if (trade.exitReason() == BacktestTrade.ExitReason.STOP && trade.holdingSessions() == 1) entryStops++;
            var history = histories.get(trade.plan().getSymbol());
            var byDate = history.prices().stream().filter(p -> p.getTradingDate() != null)
                    .collect(Collectors.toMap(DailyPrice::getTradingDate, p -> p, (a, b) -> a));
            BigDecimal half = trade.rawEntryPrice().add(trade.initialRiskPerShare().multiply(new BigDecimal("0.5")));
            var held = sessions.stream().filter(d -> !d.isBefore(trade.entryDate()) && !d.isAfter(trade.exitDate()))
                    .map(byDate::get).filter(java.util.Objects::nonNull).toList();
            if (held.stream().noneMatch(p -> p.getHigh().compareTo(half) >= 0)) never++;
            if (held.stream().anyMatch(p -> p.getHigh().compareTo(half) >= 0 && p.getLow().compareTo(trade.plan().getStopLoss()) <= 0)) ambiguous++;
        }
        return new Mechanics(completed, stopped3, entryStops, never, ambiguous, symbols.size());
    }

    static List<String> conditionComparisons(List<BreakoutMechanicsAudit.Audit> audits, List<StockRun> runs) {
        var structural = runs.stream().flatMap(r -> r.hold().signals().stream())
                .map(c -> c.symbol() + "@" + c.structure().signalDate()).collect(Collectors.toSet());
        var rows = audits.stream().filter(a -> a.trade().completed()).toList();
        var out = new ArrayList<String>();
        out.add(compare("STRUCTURAL_BASE", rows, a -> structural.contains(key(a))));
        out.add(compare("BASELINE_ENTRY_AT_OR_BELOW_RESISTANCE", rows, a -> a.outcome().entryBelowOrAtResistance()));
        out.add(compare("BASELINE_GAP_AND_FADE", rows, a -> a.outcome().gapAndFade()));
        out.add(compare("BASELINE_CLOSE_BELOW_RESISTANCE_FIRST3", rows, a -> a.outcome().closedBelowResistanceFirstThree()));
        return out;
    }

    interface AuditCondition { boolean test(BreakoutMechanicsAudit.Audit audit); }

    static String compare(String name, List<BreakoutMechanicsAudit.Audit> rows, AuditCondition condition) {
        var yes = rows.stream().filter(condition::test).toList();
        var no = rows.stream().filter(a -> !condition.test(a)).toList();
        return "DIAG_" + name + "=" + simple(yes) + " | WITHOUT=" + simple(no);
    }

    static String simple(List<BreakoutMechanicsAudit.Audit> audits) {
        var m = BacktestMetrics.calculate(audits.stream().map(BreakoutMechanicsAudit.Audit::trade).toList());
        long never = audits.stream().filter(a -> a.outcome().mfeR() != null && a.outcome().mfeR() < 0.5).count();
        return "n=" + m.completedTrades() + ",win_rate=" + m.winRate() + ",expectancy=" + m.expectancyR()
                + ",pf=" + m.profitFactor() + ",half_r_not_confirmed_lower_mfe=" + rate((int) never, m.completedTrades());
    }

    static List<String> concentration(String label, List<BacktestTrade> trades) {
        var net = new TreeMap<String, BigDecimal>();
        for (var t : trades) if (t.completed()) net.merge(t.plan().getSymbol(), t.realizedR(), BigDecimal::add);
        var ordered = net.entrySet().stream().sorted(Map.Entry.<String, BigDecimal>comparingByValue().reversed()
                .thenComparing(Map.Entry.comparingByKey())).toList();
        var top = ordered.stream().limit(3).map(e -> e.getKey() + ":" + e.getValue()).collect(Collectors.joining(","));
        var topTwo = ordered.stream().limit(2).map(Map.Entry::getKey).collect(Collectors.toSet());
        var remainder = BacktestMetrics.calculate(trades.stream().filter(t -> !topTwo.contains(t.plan().getSymbol())).toList());
        return List.of(label + "_TOP3=" + top, label + "_WITHOUT_TOP2_EXPECTANCY=" + remainder.expectancyR());
    }

    static String key(BreakoutMechanicsAudit.Audit audit) {
        return audit.trade().plan().getSymbol() + "@" + audit.trade().plan().getEvaluationDate();
    }

    static BigDecimal rate(int n, int d) {
        return d == 0 ? null : BigDecimal.valueOf(n).divide(BigDecimal.valueOf(d), MathContext.DECIMAL128);
    }

    static void writeAudits(Path path, List<BreakoutMechanicsAudit.Audit> rows) throws Exception {
        try (BufferedWriter w = Files.newBufferedWriter(path)) {
            w.write("symbol,signal_date,completed,realized_r,failure_type,resistance_touches,touch_episodes,base_duration,base_width_atr,breakout_atr,body_fraction,upper_wick_fraction,close_location,entry_extension_atr,entry_below_resistance,gap_and_fade,closed_below_first3,stopped_within3,mfe_r,mae_r\n");
            for (var a : rows) {
                var t = a.trade(); var s = a.signal(); var o = a.outcome();
                var values = Arrays.asList(t.plan().getSymbol(), t.plan().getEvaluationDate(), t.completed(), t.realizedR(),
                        o.failureType(), s.resistanceTouches(), s.resistanceTouchEpisodes(), s.baseDuration(), s.baseWidthAtr(),
                        s.breakoutDistanceAtr(), s.signalBodyFraction(), s.signalUpperWickFraction(), s.signalCloseLocation(),
                        s.entryExtensionAtr(), o.entryBelowOrAtResistance(), o.gapAndFade(), o.closedBelowResistanceFirstThree(),
                        o.stoppedWithinThree(), o.mfeR(), o.maeR());
                w.write(values.stream().map(BreakoutV4Development::csv).collect(Collectors.joining(",")));
                w.newLine();
            }
        }
    }

    static void writeTrades(Path path, List<BacktestTrade> trades) throws Exception {
        try (var w=Files.newBufferedWriter(path)) {
            w.write("symbol,signal_date,entry_date,exit_date,exit_reason,filled,completed,entry,stop,target,risk,realized_r,holding_sessions\n");
            for(var t:trades) {
                w.write(Arrays.asList(t.plan().getSymbol(),t.plan().getEvaluationDate(),t.entryDate(),t.exitDate(),t.exitReason(),
                        t.filled(),t.completed(),t.rawEntryPrice(),t.plan().getStopLoss(),t.plan().getTarget1(),t.initialRiskPerShare(),
                        t.realizedR(),t.holdingSessions()).stream().map(BreakoutV4Development::csv).collect(Collectors.joining(",")));
                w.newLine();
            }
        }
    }

    static String csv(Object value) {
        if (value == null) return "";
        String text = value.toString();
        return text.contains(",") || text.contains("\"") ? "\"" + text.replace("\"", "\"\"") + "\"" : text;
    }
}
