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
class BacktestingValidation {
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
    public static void main(String[] args) throws Exception {
        var start=LocalDate.parse(args[1]); var end=LocalDate.parse(args[2]);
        int limit=Integer.parseInt(args[3]);
        if(limit<1 || limit>100) throw new IllegalArgumentException("maxStocks must be 1..100 for this bounded runner");
        boolean enabled=switch(args[4]) { case "enabled" -> true; case "disabled" -> false;
            default -> throw new IllegalArgumentException("costMode must be enabled/disabled"); };
        var costs=new BacktestConfig.Costs(enabled,new BigDecimal(args[5]),new BigDecimal(args[6]),new BigDecimal(args[7]));
        var config=BacktestConfig.defaults(start,end,costs);
        var properties=new Properties();
        try(var r=Files.newBufferedReader(Path.of(args[0]))) { properties.load(r); }
        var connection=new Properties();
        connection.setProperty("user",properties.getProperty("spring.datasource.username"));
        connection.setProperty("password",properties.getProperty("spring.datasource.password"));
        connection.setProperty("connectTimeout","5");
        long begin=System.nanoTime();
        try(var db=DriverManager.getConnection(properties.getProperty("spring.datasource.url"),connection)) {
            db.setReadOnly(true); db.setAutoCommit(false);
            db.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            var histories=new ArrayList<BacktestEngine.History>();
            var calendar=NseTradingCalendar.loadDefault().tradingSessionsBetween(start,end);
            try(var q=db.prepareStatement("select * from stocks order by symbol limit ?")) {
                q.setInt(1,limit); q.setQueryTimeout(30);
                try(var r=q.executeQuery()) {
                    while(r.next()) {
                        var stock=map(r,Stock.class);
                        var prices=new ArrayList<DailyPrice>(); var indicators=new ArrayList<DailyIndicator>();
                        try(var s=db.prepareStatement("select * from daily_price where stock_id=? and trading_date<=? order by trading_date")) {
                            s.setLong(1,stock.getId()); s.setObject(2,end); s.setQueryTimeout(30);
                            try(var rows=s.executeQuery()) { while(rows.next()) prices.add(map(rows,DailyPrice.class)); }
                        }
                        try(var s=db.prepareStatement("select * from daily_indicator where stock_id=? and trading_date<=? order by trading_date")) {
                            s.setLong(1,stock.getId()); s.setObject(2,end); s.setQueryTimeout(30);
                            try(var rows=s.executeQuery()) { while(rows.next()) indicators.add(map(rows,DailyIndicator.class)); }
                        }
                        histories.add(new BacktestEngine.History(stock,prices,indicators));
                    }
                }
            }
            var pipeline=new AnalysisService(null,null,new TrendAnalyzer(),new MomentumAnalyzer(),new VolumeAnalyzer(),
                    new RiskAnalyzer(),new OverallScoreCalculator(),new StrategyAnalyzer(),new TradePlanner());
            var result=new BacktestEngine(new HistoricalContextBuilder(),pipeline,new TradeSimulator(),null,null)
                    .run(histories,calendar,config);
            System.out.println("CONFIG "+config);
            System.out.println("SAMPLE alphabetical stored universe; calendar=versioned official NSE equity sessions");
            System.out.println("SYMBOLS "+histories.stream().map(h -> h.stock().getSymbol()).toList());
            System.out.println("STOCKS "+result.stocks()+" SESSIONS "+calendar.size()+" EVALUATIONS "+result.evaluationDates());
            System.out.println("COMBINED "+result.combined());
            result.bySetup().forEach((s,m) -> System.out.println(s+" "+m));
            System.out.println("EXCLUSIONS "+result.exclusions());
            System.out.println("EXCLUSION_DETAILS "+result.evaluations().stream().filter(e -> !e.status().equals("SIGNAL"))
                    .collect(java.util.stream.Collectors.groupingBy(BacktestResult.Evaluation::reason,TreeMap::new,java.util.stream.Collectors.counting())));
            System.out.println("OUTCOMES "+result.trades().stream().collect(java.util.stream.Collectors.groupingBy(
                    BacktestTrade::exitReason,java.util.stream.Collectors.counting())));
            System.out.println("RUNTIME_MS "+(System.nanoTime()-begin)/1_000_000);
            db.rollback();
        }
    }
}
