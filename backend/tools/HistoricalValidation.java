import com.sree.swingengine.analysis.*;
import com.sree.swingengine.analysis.trend.TrendAnalyzer;
import com.sree.swingengine.analysis.momentum.MomentumAnalyzer;
import com.sree.swingengine.analysis.volume.VolumeAnalyzer;
import com.sree.swingengine.analysis.risk.RiskAnalyzer;
import com.sree.swingengine.analysis.overall.OverallScoreCalculator;
import com.sree.swingengine.analysis.strategy.StrategyAnalyzer;
import com.sree.swingengine.analysis.planning.TradePlanner;
import com.sree.swingengine.backtest.*;
import com.sree.swingengine.entity.*;
import com.sree.swingengine.market.calendar.NseTradingCalendar;
import java.math.BigDecimal;
import java.sql.*;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;

/** Bounded read-only stored-data replay. Never starts Spring or refreshes prices. */
class HistoricalValidation {
    @SuppressWarnings({"unchecked", "rawtypes"})
    static <T> T map(ResultSet r, Class<T> type) throws Exception {
        T row = type.getConstructor().newInstance();
        for (var f : type.getDeclaredFields()) {
            String column = f.getName().replaceAll("([a-z])([A-Z])", "$1_$2").toLowerCase();
            if (f.getName().equals("stock")) continue;
            var annotation = f.getAnnotation(jakarta.persistence.Column.class);
            if (annotation != null && !annotation.name().isEmpty()) column = annotation.name();
            Object value;
            try { value = r.getObject(column); }
            catch (SQLException e) {
                // Hibernate's naming of a terminal capital (stochasticK) can be stochastick.
                column = f.getName().toLowerCase(java.util.Locale.ROOT);
                try { value = r.getObject(column); }
                catch (SQLException absent) { throw new IllegalStateException("Unmapped persisted field: " + f.getName(), absent); }
            }
            if (value == null) continue;
            if (f.getType() == LocalDate.class) value = r.getObject(column, LocalDate.class);
            if (f.getType().isEnum()) value = Enum.valueOf((Class)f.getType(), value.toString());
            f.setAccessible(true); f.set(row, value);
        }
        return row;
    }
    static final LocalDate START=LocalDate.parse("2025-07-01"), END=LocalDate.parse("2026-09-18");
    static final BacktestConfig.Costs COSTS=new BacktestConfig.Costs(true,new BigDecimal("5"),new BigDecimal("5"),new BigDecimal("10"));
    static class Summary {
        List<BacktestTrade> trades=new ArrayList<>();Map<String,Long> exclusions=new TreeMap<>(),reasons=new TreeMap<>(),riskAge=new TreeMap<>(),riskSymbols=new TreeMap<>();
        int evaluations=0;
        void add(BacktestResult r,BacktestEngine.History h) {
            evaluations+=r.evaluationDates();trades.addAll(r.trades());r.exclusions().forEach((k,v)->exclusions.merge(k,v,Long::sum));
            for(var e:r.evaluations()) {
                if(!e.status().equals("SIGNAL"))reasons.merge(e.reason(),1L,Long::sum);
                if(e.status().equals("RISK_UNAVAILABLE")) {
                    riskSymbols.merge(e.symbol(),1L,Long::sum);
                    if(e.reason().startsWith("Unverified price discontinuity on ")) {
                        var event=LocalDate.parse(e.reason().substring("Unverified price discontinuity on ".length(),"Unverified price discontinuity on ".length()+10));
                        long age=h.prices().stream().filter(p->p.getTradingDate().isAfter(event)&&!p.getTradingDate().isAfter(e.date())).count();
                        riskAge.merge(age>20?"event_more_than_20_symbol_sessions_old":"event_within_20_symbol_sessions",1L,Long::sum);
                    } else riskAge.merge("other",1L,Long::sum);
                }
            }
        }
        void report(String name) {
            System.out.println(name+" EVALUATIONS "+evaluations+" EXCLUSIONS "+exclusions);
            System.out.println(name+" COMBINED "+BacktestMetrics.calculate(trades));
            for(var setup:List.of("BREAKOUT","PULLBACK"))System.out.println(name+" "+setup+" "+BacktestMetrics.calculate(trades.stream().filter(t->t.plan().getSetup().name().equals(setup)).toList()));
            System.out.println(name+" REASONS "+reasons);System.out.println(name+" RISK_AGE "+riskAge);System.out.println(name+" RISK_SYMBOLS "+riskSymbols);
        }
    }
    public static void main(String[] args) throws Exception {
        var props=new Properties();try(var r=Files.newBufferedReader(Path.of(args[0]))){props.load(r);}
        var config=BacktestConfig.defaults(START,END,COSTS);
        var controlConfig=BacktestConfig.defaults(LocalDate.parse("2026-06-01"),LocalDate.parse("2026-08-31"),COSTS);
        var pipeline=new AnalysisService(null,null,new TrendAnalyzer(),new MomentumAnalyzer(),new VolumeAnalyzer(),new RiskAnalyzer(),new OverallScoreCalculator(),new StrategyAnalyzer(),new TradePlanner());
        var engine=new BacktestEngine(new HistoricalContextBuilder(),pipeline,new TradeSimulator(),null,null);
        var main=new Summary();var control=new Summary();var symbols=new ArrayList<String>();
        long begin=System.nanoTime();
        try(var db=DriverManager.getConnection(props.getProperty("spring.datasource.url"),props.getProperty("spring.datasource.username"),props.getProperty("spring.datasource.password"))) {
            db.setReadOnly(true);db.setAutoCommit(false);db.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            var calendar=NseTradingCalendar.loadDefault().tradingSessionsBetween(START,END);
            System.out.println("PREDECLARED_CONFIG "+config+" SESSIONS "+calendar.size());
            try(var q=db.createStatement();var stocks=q.executeQuery("select * from stocks order by symbol")) {
                while(stocks.next()) {
                    var stock=map(stocks,Stock.class);symbols.add(stock.getSymbol());var p=new ArrayList<DailyPrice>();var i=new ArrayList<DailyIndicator>();
                    try(var a=db.prepareStatement("select * from daily_price where stock_id=? and trading_date<=? order by trading_date")){
                        a.setLong(1,stock.getId());a.setObject(2,END);try(var r=a.executeQuery()){while(r.next())p.add(map(r,DailyPrice.class));}}
                    try(var a=db.prepareStatement("select * from daily_indicator where stock_id=? and trading_date<=? order by trading_date")){
                        a.setLong(1,stock.getId());a.setObject(2,END);try(var r=a.executeQuery()){while(r.next())i.add(map(r,DailyIndicator.class));}}
                    var h=new BacktestEngine.History(stock,p,i);main.add(engine.run(List.of(h),calendar,config),h);
                    if(symbols.size()<=20)control.add(engine.run(List.of(h),calendar,controlConfig),h);
                }
            }
            db.rollback();
        }
        System.out.println("UNIVERSE "+symbols.size()+" "+symbols);main.report("MAIN");control.report("CONTROL");
        for(var start=START;!start.isAfter(END);start=start.plusMonths(3)) {
            final var lo=start;final var hi=start.plusMonths(3);
            var slice=main.trades.stream().filter(t->!t.plan().getEvaluationDate().isBefore(lo)&&t.plan().getEvaluationDate().isBefore(hi)).toList();
            System.out.println("PERIOD "+lo+" COMBINED "+BacktestMetrics.calculate(slice));
            for(var setup:List.of("BREAKOUT","PULLBACK"))System.out.println("PERIOD "+lo+" "+setup+" "+BacktestMetrics.calculate(slice.stream().filter(t->t.plan().getSetup().name().equals(setup)).toList()));
        }
        System.out.println("DISTINCT_SYMBOLS signals="+main.trades.stream().map(t->t.plan().getSymbol()).distinct().count()+" fills="+main.trades.stream().filter(BacktestTrade::filled).map(t->t.plan().getSymbol()).distinct().count()+" completed="+main.trades.stream().filter(BacktestTrade::completed).map(t->t.plan().getSymbol()).distinct().count());
        var contributions=new TreeMap<String,BigDecimal>();var tradeCounts=new TreeMap<String,Integer>();
        for(var t:main.trades)if(t.completed()){contributions.merge(t.plan().getSymbol(),t.realizedR(),BigDecimal::add);tradeCounts.merge(t.plan().getSymbol(),1,Integer::sum);}
        System.out.println("CONTRIBUTIONS "+contributions);System.out.println("COMPLETED_COUNTS "+tradeCounts);
        var reportDir=Path.of("build/reports/historical-validation");Files.createDirectories(reportDir);
        try(var out=Files.newBufferedWriter(reportDir.resolve("validation-trades.csv"))){
            out.write("symbol,setup,signal,entry,exit,outcome,holding,net_r\n");
            for(var t:main.trades)out.write(t.plan().getSymbol()+","+t.plan().getSetup()+","+t.plan().getEvaluationDate()+","+t.entryDate()+","+t.exitDate()+","+t.exitReason()+","+t.holdingSessions()+","+t.realizedR()+"\n");
        }
        System.out.println("RUNTIME_MS "+(System.nanoTime()-begin)/1_000_000);
    }
}
