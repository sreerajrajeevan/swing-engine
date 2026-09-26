import com.sree.swingengine.analysis.*;
import com.sree.swingengine.analysis.momentum.MomentumAnalyzer;
import com.sree.swingengine.analysis.overall.OverallScoreCalculator;
import com.sree.swingengine.analysis.planning.TradePlanner;
import com.sree.swingengine.analysis.risk.RiskAnalyzer;
import com.sree.swingengine.analysis.strategy.StrategyAnalyzer;
import com.sree.swingengine.analysis.trend.TrendAnalyzer;
import com.sree.swingengine.analysis.volume.VolumeAnalyzer;
import com.sree.swingengine.backtest.*;
import com.sree.swingengine.backtest.diagnostics.*;
import com.sree.swingengine.entity.*;

import java.io.BufferedWriter;
import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
import java.nio.file.*;
import java.sql.*;
import java.time.LocalDate;
import java.util.*;
import java.util.function.Function;

import com.sree.swingengine.backtest.validation.*;

/** Read-only, strictly VALIDATION-only experiment. No holdout switch. */
class ValidateFrozenCandidates {
    @SuppressWarnings({"unchecked","rawtypes"})
    static <T> T map(ResultSet r,Class<T> type)throws Exception{
        T row=type.getConstructor().newInstance();
        for(var f:type.getDeclaredFields()){
            if(f.getName().equals("stock"))continue;
            String column=f.getName().replaceAll("([a-z])([A-Z])","$1_$2").toLowerCase();
            var annotation=f.getAnnotation(jakarta.persistence.Column.class);
            if(annotation!=null&&!annotation.name().isEmpty())column=annotation.name();
            Object value;try{value=r.getObject(column);}catch(SQLException e){column=f.getName().toLowerCase(Locale.ROOT);value=r.getObject(column);}
            if(value==null)continue;if(f.getType()==LocalDate.class)value=r.getObject(column,LocalDate.class);
            if(f.getType().isEnum())value=Enum.valueOf((Class)f.getType(),value.toString());
            f.setAccessible(true);f.set(row,value);
        }return row;
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Only DB properties path accepted; dates/unlock cannot be supplied");
        var properties = new Properties();
        try (var r = Files.newBufferedReader(Path.of(args[0]))) { properties.load(r); }
        var pipeline = new AnalysisService(null,null,new TrendAnalyzer(),new MomentumAnalyzer(),new VolumeAnalyzer(),new RiskAnalyzer(),
                new OverallScoreCalculator(),new StrategyAnalyzer(),new TradePlanner());
        var engine = new BacktestEngine(new HistoricalContextBuilder(),pipeline,new TradeSimulator(),null,null);
        var all = new EnumMap<FrozenCandidate,List<BacktestTrade>>(FrozenCandidate.class);
        for (var c : FrozenCandidate.values()) all.put(c,new ArrayList<>());
        int stocks=0;
        try (var db=DriverManager.getConnection(properties.getProperty("spring.datasource.url"),properties.getProperty("spring.datasource.username"),properties.getProperty("spring.datasource.password"))) {
            db.setReadOnly(true); db.setAutoCommit(false); db.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            try (var q=db.createStatement();var rows=q.executeQuery("select * from stocks order by symbol")) {
                while(rows.next()) {
                    var stock=map(rows,Stock.class); stocks++;
                    var prices=new ArrayList<DailyPrice>();var indicators=new ArrayList<DailyIndicator>();
                    try(var p=db.prepareStatement("select * from daily_price where stock_id=? and trading_date<=? order by trading_date")) {
                        p.setLong(1,stock.getId());p.setObject(2,CandidateValidation.END);
                        try(var r=p.executeQuery()){while(r.next()) prices.add(map(r,DailyPrice.class));}
                    }
                    try(var p=db.prepareStatement("select * from daily_indicator where stock_id=? and trading_date<=? order by trading_date")) {
                        p.setLong(1,stock.getId());p.setObject(2,CandidateValidation.END);
                        try(var r=p.executeQuery()){while(r.next()) indicators.add(map(r,DailyIndicator.class));}
                    }
                    CandidateValidation.run(engine,new BacktestEngine.History(stock,prices,indicators)).forEach((c,t)->all.get(c).addAll(t));
                }
            }
            db.rollback();
        }
        var output=Path.of("build/reports/candidate-validation"); Files.createDirectories(output);
        try(var csv=Files.newBufferedWriter(output.resolve("metrics.csv"));var detail=Files.newBufferedWriter(output.resolve("concentration.txt"))) {
            csv.write("candidate,setup,signals,filled,completed,unfilled,expired,censored,wins,losses,breakeven,win_rate,avg_win_r,avg_loss_r,expectancy_r,median_r,profit_factor,stop_rate,target_rate,timeout_rate,avg_holding,symbols_signals,symbols_completed,completed_reduction_pct\n");
            for(var candidate:FrozenCandidate.values()) for(var setup:List.of("BREAKOUT","PULLBACK","COMBINED")) {
                var trades=group(all.get(candidate),setup);var m=BacktestMetrics.calculate(trades);
                var base=BacktestMetrics.calculate(group(all.get(FrozenCandidate.BASELINE_V1),setup));
                var fields=Arrays.asList(candidate,setup,m.signals(),m.filledTrades(),m.completedTrades(),m.unfilledEntries(),m.expiredEntries(),m.censoredOrInvalid(),
                        m.wins(),m.losses(),m.breakeven(),m.winRate(),m.averageWinningR(),m.averageLosingR(),m.expectancyR(),m.medianR(),m.profitFactor(),m.stopHitRate(),m.targetHitRate(),m.timeoutRate(),m.averageHoldingSessions(),
                        trades.stream().map(t->t.plan().getSymbol()).distinct().count(),trades.stream().filter(BacktestTrade::completed).map(t->t.plan().getSymbol()).distinct().count(),
                        base.completedTrades()==0?null:100d*(base.completedTrades()-m.completedTrades())/base.completedTrades());
                csv.write(fields.stream().map(x->x==null?"":x.toString()).collect(java.util.stream.Collectors.joining(",")));csv.newLine();
                detail.write(candidate+" "+setup+"\n");
                var bySymbol=new TreeMap<String,List<BacktestTrade>>();
                trades.stream().filter(BacktestTrade::completed).forEach(t->bySymbol.computeIfAbsent(t.plan().getSymbol(),k->new ArrayList<>()).add(t));
                var ranked=bySymbol.entrySet().stream().sorted(Comparator.<Map.Entry<String,List<BacktestTrade>>,BigDecimal>comparing(e->sum(e.getValue())).reversed().thenComparing(Map.Entry::getKey)).toList();
                for(var entry:ranked) detail.write("  "+entry.getKey()+" completed="+entry.getValue().size()+" netR="+sum(entry.getValue())+"\n");
                var topTwo=ranked.stream().limit(2).map(Map.Entry::getKey).toList();
                var withoutTopTwo=trades.stream().filter(t->!topTwo.contains(t.plan().getSymbol())).toList();
                detail.write("  WITHOUT_TOP_TWO_SYMBOLS "+BacktestMetrics.calculate(withoutTopTwo)+"\n");
            }
        }
        System.out.println("VALIDATION_ONLY "+CandidateValidation.START+".."+CandidateValidation.END+" sessions="+CandidateValidation.sessions().size()+" stocks="+stocks);
        System.out.println("METRICS "+output.resolve("metrics.csv"));
        System.out.println("HOLDOUT locked; no post-2026-06-24 prices/indicators queried or simulated");
    }
    static List<BacktestTrade> group(List<BacktestTrade> trades,String setup) {
        return trades.stream().filter(t->setup.equals("COMBINED")||t.plan().getSetup().name().equals(setup)).toList();
    }
    static BigDecimal sum(List<BacktestTrade> trades) {
        return trades.stream().map(BacktestTrade::realizedR).reduce(BigDecimal.ZERO,BigDecimal::add);
    }
}
